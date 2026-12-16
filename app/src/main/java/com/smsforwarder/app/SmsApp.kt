package com.smsforwarder.app

import android.app.Application
import android.util.Log
import androidx.work.Configuration

class SmsApp : Application(), Configuration.Provider {

    // 按需初始化 WorkManager：常规直发成功时不触碰 SQLite 与调度线程池，降低唤醒开销
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setMinimumLoggingLevel(Log.ERROR)
            .build()
}
