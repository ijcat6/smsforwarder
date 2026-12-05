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
import java.util.concurrent.TimeUnit

class ForwardWorker(
    context: Context,
    params: WorkerParameters
) : Worker(context, params) {

    override fun doWork(): Result {
        val channel = inputData.getString(KEY_CHANNEL) ?: return Result.failure()
        val title = inputData.getString(KEY_TITLE) ?: return Result.failure()
        val body = inputData.getString(KEY_BODY) ?: return Result.failure()

        val config = ConfigManager.load(applicationContext)
        val outcome = SmsForwarder.sendToChannel(config, channel, title, body)
        return if (outcome.success) {
            ConfigManager.appendLog(applicationContext, "补发成功 [$channel] $title")
            Result.success()
        } else if (runAttemptCount < 5) {
            Result.retry()
        } else {
            ConfigManager.appendLog(applicationContext, "补发放弃 [$channel] $title (${outcome.detail})")
            Result.failure()
        }
    }

    companion object {
        private const val KEY_CHANNEL = "channel"
        private const val KEY_TITLE = "title"
        private const val KEY_BODY = "body"

        fun enqueueRetry(context: Context, channel: String, title: String, body: String) {
            val data = Data.Builder()
                .putString(KEY_CHANNEL, channel)
                .putString(KEY_TITLE, title)
                .putString(KEY_BODY, body)
                .build()

            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = OneTimeWorkRequestBuilder<ForwardWorker>()
                .setInputData(data)
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueue(request)
        }
    }
}