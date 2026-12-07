package com.smsforwarder.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import java.util.concurrent.Executors

class SmsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (messages.isNullOrEmpty()) return

        val grouped = LinkedHashMap<String, StringBuilder>()
        for (sms in messages) {
            val sender = sms.displayOriginatingAddress ?: "未知号码"
            grouped.getOrPut(sender) { StringBuilder() }.append(sms.messageBody.orEmpty())
        }

        val slot = resolveSimSlot(intent)
        val appCtx = context.applicationContext
        val config = ConfigManager.load(appCtx)
        if (SmsForwarder.enabledChannels(config).isEmpty()) return

        val pendingResult = goAsync()
        executor.execute {
            try {
                for ((sender, bodyBuilder) in grouped) {
                    val body = bodyBuilder.toString()
                    val title = SmsForwarder.formatTitle(config, slot, sender)
                    val filter = SmsForwarder.evaluateFilter(config, sender, body)
                    if (!filter.allow) {
                        val preview = body.replace("\n", " ").take(48)
                        ConfigManager.appendLog(appCtx, "已过滤(${filter.reason}) $title\n$preview")
                        continue
                    }
                    SmsForwarder.dispatchAll(appCtx, config, title, body)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun resolveSimSlot(intent: Intent): Int {
        val slotKeys = arrayOf(
            "android.telephony.extra.SLOT_INDEX",
            "slot",
            "phone",
            "simSlot",
            "simId"
        )
        for (key in slotKeys) {
            val value = intent.getIntExtra(key, -1)
            if (value >= 0) return value
        }
        return -1
    }

    companion object {
        private val executor = Executors.newSingleThreadExecutor()
    }
}