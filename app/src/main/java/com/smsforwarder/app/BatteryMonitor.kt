package com.smsforwarder.app

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.Locale
import java.util.concurrent.TimeUnit

data class BatterySnapshot(
    val level: Int,
    val isCharging: Boolean,
    val statusText: String,
    val temperatureC: Float
)

object BatteryMonitor {
    private const val UNIQUE_PERIODIC_WORK = "battery_monitor_periodic"
    private const val UNIQUE_CHARGING_WORK = "battery_monitor_charging_poll"
    private const val HYSTERESIS_PERCENT = 3

    fun readSnapshot(context: Context): BatterySnapshot? {
        val intent = context.applicationContext.registerReceiver(
            null,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        ) ?: return null
        return parseIntent(intent)
    }

    fun parseIntent(intent: Intent): BatterySnapshot {
        val rawLevel = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val level = if (rawLevel >= 0) ((rawLevel * 100f) / scale).toInt().coerceIn(0, 100) else 0

        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val isCharging = plugged > 0 ||
            status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val statusText = when {
            status == BatteryManager.BATTERY_STATUS_FULL -> "已充满"
            plugged == BatteryManager.BATTERY_PLUGGED_AC -> "交流电充电中"
            plugged == BatteryManager.BATTERY_PLUGGED_USB -> "USB 充电中"
            plugged == BatteryManager.BATTERY_PLUGGED_WIRELESS -> "无线充电中"
            status == BatteryManager.BATTERY_STATUS_CHARGING -> "充电中"
            else -> "放电中"
        }

        val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
        return BatterySnapshot(
            level = level,
            isCharging = isCharging,
            statusText = statusText,
            temperatureC = tempTenths / 10f
        )
    }

    @Synchronized
    fun checkAndNotify(context: Context) {
        val appCtx = context.applicationContext
        val config = ConfigManager.load(appCtx)
        if (!config.batteryEnabled) return
        if (SmsForwarder.enabledChannels(config).isEmpty()) return

        val snap = readSnapshot(appCtx) ?: return
        var state = ConfigManager.loadBatteryState(appCtx)
        val device = config.deviceName.ifBlank { ConfigManager.defaultDeviceName() }
        val tempText = String.format(Locale.US, "%.1f°C", snap.temperatureC)

        if (snap.isCharging) {
            // 插电后立即清除低电量已通知标记
            if (state.lowNotified) {
                state = state.copy(lowNotified = false)
            }
            if (config.batteryHighEnabled && snap.level >= config.batteryHighThreshold && !state.highNotified) {
                state = state.copy(highNotified = true)
                ConfigManager.saveBatteryState(appCtx, state)

                val title = "[$device] 充电已达 ${snap.level}%"
                val body = "当前电量：${snap.level}%（设定阈值 ≥ ${config.batteryHighThreshold}%）\n" +
                    "电池状态：${snap.statusText}\n电池温度：$tempText"
                SmsForwarder.dispatchAll(appCtx, config, title, body)
                return
            } else if (snap.level <= config.batteryHighThreshold - HYSTERESIS_PERCENT && state.highNotified) {
                state = state.copy(highNotified = false)
            }
        } else {
            // 拔电后立即清除充电已通知标记
            if (state.highNotified) {
                state = state.copy(highNotified = false)
            }
            if (config.batteryLowEnabled && snap.level <= config.batteryLowThreshold && !state.lowNotified) {
                state = state.copy(lowNotified = true)
                ConfigManager.saveBatteryState(appCtx, state)

                val title = "[$device] 低电量提醒 ${snap.level}%"
                val body = "当前电量：${snap.level}%（设定阈值 ≤ ${config.batteryLowThreshold}%）\n" +
                    "电池状态：${snap.statusText}\n电池温度：$tempText"
                SmsForwarder.dispatchAll(appCtx, config, title, body)
                return
            } else if (snap.level >= config.batteryLowThreshold + HYSTERESIS_PERCENT && state.lowNotified) {
                state = state.copy(lowNotified = false)
            }
        }

        ConfigManager.saveBatteryState(appCtx, state)
    }

    /**
     * 同步后台调度策略：关闭监测时彻底取消所有任务，开启时注册 15 分钟低功耗周期任务
     */
    fun syncSchedule(context: Context) {
        val appCtx = context.applicationContext
        val config = ConfigManager.load(appCtx)
        val wm = WorkManager.getInstance(appCtx)

        val anyRuleEnabled = config.batteryEnabled &&
            (config.batteryHighEnabled || config.batteryLowEnabled)

        if (!anyRuleEnabled) {
            wm.cancelUniqueWork(UNIQUE_PERIODIC_WORK)
            wm.cancelUniqueWork(UNIQUE_CHARGING_WORK)
            return
        }

        val periodic = PeriodicWorkRequestBuilder<BatteryCheckWorker>(15, TimeUnit.MINUTES)
            .build()
        wm.enqueueUniquePeriodicWork(
            UNIQUE_PERIODIC_WORK,
            ExistingPeriodicWorkPolicy.KEEP,
            periodic
        )

        scheduleChargingPollIfNeeded(appCtx)
    }

    /**
     * 仅在“连接充电器 + 开启充电提醒 + 尚未触发通知”时，启用 3 分钟一次的精准检查
     */
    fun scheduleChargingPollIfNeeded(context: Context) {
        val appCtx = context.applicationContext
        val config = ConfigManager.load(appCtx)
        val wm = WorkManager.getInstance(appCtx)

        if (!config.batteryEnabled || !config.batteryHighEnabled) {
            wm.cancelUniqueWork(UNIQUE_CHARGING_WORK)
            return
        }

        val snap = readSnapshot(appCtx)
        val state = ConfigManager.loadBatteryState(appCtx)
        if (snap != null && snap.isCharging && !state.highNotified) {
            val poll = OneTimeWorkRequestBuilder<BatteryCheckWorker>()
                .setInitialDelay(3, TimeUnit.MINUTES)
                .build()
            wm.enqueueUniqueWork(UNIQUE_CHARGING_WORK, ExistingWorkPolicy.REPLACE, poll)
        } else {
            wm.cancelUniqueWork(UNIQUE_CHARGING_WORK)
        }
    }
}