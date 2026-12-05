package com.smsforwarder.app

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters

class BatteryCheckWorker(
    context: Context,
    params: WorkerParameters
) : Worker(context, params) {

    override fun doWork(): Result {
        BatteryMonitor.checkAndNotify(applicationContext)
        BatteryMonitor.scheduleChargingPollIfNeeded(applicationContext)
        return Result.success()
    }
}