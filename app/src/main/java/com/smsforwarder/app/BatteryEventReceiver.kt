package com.smsforwarder.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.util.concurrent.Executors

class BatteryEventReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val appCtx = context.applicationContext

        val pendingResult = goAsync()
        executor.execute {
            try {
                when (action) {
                    Intent.ACTION_BOOT_COMPLETED -> {
                        BatteryMonitor.syncSchedule(appCtx)
                        BatteryMonitor.checkAndNotify(appCtx)
                    }
                    Intent.ACTION_POWER_CONNECTED,
                    Intent.ACTION_POWER_DISCONNECTED,
                    Intent.ACTION_BATTERY_LOW -> {
                        BatteryMonitor.checkAndNotify(appCtx)
                        BatteryMonitor.scheduleChargingPollIfNeeded(appCtx)
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private val executor = Executors.newSingleThreadExecutor()
    }
}