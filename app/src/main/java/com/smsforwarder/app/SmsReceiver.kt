package com.smsforwarder.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

class SmsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (messages.isNullOrEmpty()) return

        val grouped = LinkedHashMap<String, StringBuilder>(2)
        for (sms in messages) {
            val sender = sms.displayOriginatingAddress?.takeIf { it.isNotBlank() } ?: "未知号码"
            grouped.getOrPut(sender) { StringBuilder() }.append(sms.messageBody.orEmpty())
        }

        val slot = resolveSimSlot(intent)
        val appCtx = context.applicationContext
        val config = ConfigManager.load(appCtx)
        if (!SmsForwarder.isGotifyReady(config)) return

        val pendingResult = goAsync()
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(SmsForwarder.FAST_TOTAL_BUDGET_MS)

        try {
            executor.execute {
                try {
                    for ((sender, bodyBuilder) in grouped) {
                        val body = bodyBuilder.toString()
                        val title = SmsForwarder.formatTitle(config, slot, sender)
                        val filter = SmsForwarder.evaluateFilter(config, sender, body)
                        if (!filter.allow) {
                            ConfigManager.appendLog(
                                appCtx,
                                "已过滤(${filter.reason}) $title\n${SmsForwarder.previewOf(body)}",
                                sync = true
                            )
                            continue
                        }

                        val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime())
                        if (remainingMs < SmsForwarder.MIN_FAST_BUDGET_MS) {
                            ForwardWorker.enqueueRetry(appCtx, title, body)
                            ConfigManager.appendLog(
                                appCtx,
                                "$title -> 转后台补发\n${SmsForwarder.previewOf(body)}",
                                sync = true
                            )
                        } else {
                            SmsForwarder.dispatch(
                                context = appCtx,
                                config = config,
                                title = title,
                                body = body,
                                maxBudgetMs = remainingMs
                            )
                        }
                    }
                } catch (t: Throwable) {
                    ConfigManager.appendLog(
                        appCtx,
                        "转发异常: ${t.message ?: t.javaClass.simpleName}",
                        sync = true
                    )
                } finally {
                    pendingResult.finish()
                }
            }
        } catch (_: Throwable) {
            pendingResult.finish()
        }
    }

    private fun resolveSimSlot(intent: Intent): Int {
        for (key in SLOT_KEYS) {
            val value = intent.getIntExtra(key, -1)
            if (value >= 0) return value
        }
        return -1
    }

    companion object {
        private val SLOT_KEYS = arrayOf(
            "android.telephony.extra.SLOT_INDEX",
            "slot",
            "phone",
            "phone_id",
            "simSlot",
            "simId",
            "com.android.phone.extra.slot"
        )

        private val threadFactory = ThreadFactory { runnable ->
            Thread(runnable, "sms-forward-io")
        }

        private val executor = ThreadPoolExecutor(
            1,
            1,
            15L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(),
            threadFactory
        ).apply {
            allowCoreThreadTimeOut(true)
        }
    }
}
