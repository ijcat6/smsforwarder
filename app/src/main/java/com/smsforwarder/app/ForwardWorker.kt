package com.smsforwarder.app

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.net.HttpURLConnection
import java.util.concurrent.TimeUnit

class ForwardWorker(
    context: Context,
    params: WorkerParameters
) : Worker(context, params) {

    @Volatile
    private var activeConnection: HttpURLConnection? = null

    override fun doWork(): Result {
        if (isStopped) return Result.retry()

        val title = inputData.getString(KEY_TITLE) ?: return Result.failure()
        val body = inputData.getString(KEY_BODY) ?: return Result.failure()

        val config = ConfigManager.load(applicationContext)
        if (!SmsForwarder.isGotifyReady(config)) {
            return Result.failure()
        }

        val outcome = SmsForwarder.sendGotify(
            config = config,
            title = title,
            body = body,
            connectTimeoutMs = SmsForwarder.WORKER_CONNECT_TIMEOUT_MS,
            readTimeoutMs = SmsForwarder.WORKER_READ_TIMEOUT_MS,
            onConnectionCreated = { conn -> activeConnection = conn }
        )

        // 优先结算已成功或可能已送达的结果，避免 Worker 恰好在回包瞬间被中止引发重复推送
        return when {
            outcome.success -> {
                ConfigManager.appendLog(
                    applicationContext,
                    "补发成功 $title (${outcome.elapsedMs}ms)",
                    sync = true
                )
                Result.success()
            }
            outcome.possiblyDelivered -> {
                ConfigManager.appendLog(
                    applicationContext,
                    "补发终止 $title -> 可能已送达(${outcome.detail}, ${outcome.elapsedMs}ms)",
                    sync = true
                )
                Result.success()
            }
            isStopped -> Result.retry()
            outcome.retryable && runAttemptCount < MAX_RETRY_ATTEMPTS -> {
                val attempt = runAttemptCount + 1
                ConfigManager.appendLog(
                    applicationContext,
                    "补发重试($attempt/$MAX_RETRY_ATTEMPTS) $title (${outcome.detail}, ${outcome.elapsedMs}ms)",
                    sync = true
                )
                Result.retry()
            }
            else -> {
                ConfigManager.appendLog(
                    applicationContext,
                    "补发失败 $title (${outcome.detail}, ${outcome.elapsedMs}ms)",
                    sync = true
                )
                Result.failure()
            }
        }
    }

    override fun onStopped() {
        super.onStopped()
        val conn = activeConnection
        activeConnection = null
        if (conn != null) {
            Thread({ runCatching { conn.disconnect() } }, "sms-worker-abort").start()
        }
    }

    companion object {
        private const val KEY_TITLE = "title"
        private const val KEY_BODY = "body"
        private const val MAX_RETRY_ATTEMPTS = 9
        private const val MAX_TITLE_BYTES = 1024
        private const val MAX_BODY_BYTES = 7168

        fun enqueueRetry(
            context: Context,
            title: String,
            body: String,
            initialDelaySec: Long = 0L
        ) {
            val safeTitle = SmsForwarder.truncateUtf8(title, MAX_TITLE_BYTES)
            val safeBody = SmsForwarder.truncateUtf8(body, MAX_BODY_BYTES)

            val data = Data.Builder()
                .putString(KEY_TITLE, safeTitle)
                .putString(KEY_BODY, safeBody)
                .build()

            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val builder = OneTimeWorkRequestBuilder<ForwardWorker>()
                .setInputData(data)
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)

            if (initialDelaySec > 0L) {
                builder.setInitialDelay(initialDelaySec, TimeUnit.SECONDS)
            }

            WorkManager.getInstance(context.applicationContext).enqueue(builder.build())
        }
    }
}
