package com.smsforwarder.app

import android.content.Context
import android.os.Build
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ForwardConfig(
    val sim1Name: String = ConfigManager.DEFAULT_SIM1_NAME,
    val sim2Name: String = ConfigManager.DEFAULT_SIM2_NAME,
    val titleTemplate: String = ConfigManager.DEFAULT_TITLE_TEMPLATE,
    val deviceName: String = ConfigManager.defaultDeviceName(),
    val batteryEnabled: Boolean = false,
    val batteryHighEnabled: Boolean = true,
    val batteryHighThreshold: Int = 80,
    val batteryLowEnabled: Boolean = true,
    val batteryLowThreshold: Int = 20,
    val gotifyEnabled: Boolean = false,
    val gotifyUrl: String = "",
    val gotifyToken: String = "",
    val ntfyEnabled: Boolean = false,
    val ntfyUrl: String = "",
    val ntfyToken: String = "",
    val feishuEnabled: Boolean = false,
    val feishuUrl: String = "",
    val feishuSecret: String = ""
)

data class BatteryNotifyState(
    val highNotified: Boolean,
    val lowNotified: Boolean
)

object ConfigManager {
    const val DEFAULT_SIM1_NAME = "卡1"
    const val DEFAULT_SIM2_NAME = "卡2"
    const val DEFAULT_TITLE_TEMPLATE = "[{sim}] 短信: {sender}"

    private const val PREFS_NAME = "sms_forwarder_prefs"
    private const val KEY_LOGS = "recent_logs"
    private const val MAX_LOGS = 20

    @Volatile
    private var cachedConfig: ForwardConfig? = null

    fun defaultDeviceName(): String = Build.MODEL.orEmpty().ifBlank { "本机" }

    fun load(context: Context): ForwardConfig {
        cachedConfig?.let { return it }
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cfg = ForwardConfig(
            sim1Name = sp.getString("sim1_name", DEFAULT_SIM1_NAME).orEmpty().trim(),
            sim2Name = sp.getString("sim2_name", DEFAULT_SIM2_NAME).orEmpty().trim(),
            titleTemplate = sp.getString("title_template", DEFAULT_TITLE_TEMPLATE).orEmpty().trim(),
            deviceName = sp.getString("device_name", defaultDeviceName()).orEmpty().trim(),
            batteryEnabled = sp.getBoolean("battery_enabled", false),
            batteryHighEnabled = sp.getBoolean("battery_high_enabled", true),
            batteryHighThreshold = sp.getInt("battery_high_threshold", 80).coerceIn(50, 100),
            batteryLowEnabled = sp.getBoolean("battery_low_enabled", true),
            batteryLowThreshold = sp.getInt("battery_low_threshold", 20).coerceIn(5, 50),
            gotifyEnabled = sp.getBoolean("gotify_enabled", false),
            gotifyUrl = sp.getString("gotify_url", "").orEmpty().trim(),
            gotifyToken = sp.getString("gotify_token", "").orEmpty().trim(),
            ntfyEnabled = sp.getBoolean("ntfy_enabled", false),
            ntfyUrl = sp.getString("ntfy_url", "").orEmpty().trim(),
            ntfyToken = sp.getString("ntfy_token", "").orEmpty().trim(),
            feishuEnabled = sp.getBoolean("feishu_enabled", false),
            feishuUrl = sp.getString("feishu_url", "").orEmpty().trim(),
            feishuSecret = sp.getString("feishu_secret", "").orEmpty().trim()
        )
        cachedConfig = cfg
        return cfg
    }

    @Synchronized
    fun save(context: Context, config: ForwardConfig) {
        val normalized = config.copy(
            sim1Name = config.sim1Name.trim(),
            sim2Name = config.sim2Name.trim(),
            titleTemplate = config.titleTemplate.trim(),
            deviceName = config.deviceName.trim(),
            batteryHighThreshold = config.batteryHighThreshold.coerceIn(50, 100),
            batteryLowThreshold = config.batteryLowThreshold.coerceIn(5, 50),
            gotifyUrl = config.gotifyUrl.trim(),
            gotifyToken = config.gotifyToken.trim(),
            ntfyUrl = config.ntfyUrl.trim(),
            ntfyToken = config.ntfyToken.trim(),
            feishuUrl = config.feishuUrl.trim(),
            feishuSecret = config.feishuSecret.trim()
        )
        cachedConfig = normalized
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString("sim1_name", normalized.sim1Name)
            .putString("sim2_name", normalized.sim2Name)
            .putString("title_template", normalized.titleTemplate)
            .putString("device_name", normalized.deviceName)
            .putBoolean("battery_enabled", normalized.batteryEnabled)
            .putBoolean("battery_high_enabled", normalized.batteryHighEnabled)
            .putInt("battery_high_threshold", normalized.batteryHighThreshold)
            .putBoolean("battery_low_enabled", normalized.batteryLowEnabled)
            .putInt("battery_low_threshold", normalized.batteryLowThreshold)
            .putBoolean("gotify_enabled", normalized.gotifyEnabled)
            .putString("gotify_url", normalized.gotifyUrl)
            .putString("gotify_token", normalized.gotifyToken)
            .putBoolean("ntfy_enabled", normalized.ntfyEnabled)
            .putString("ntfy_url", normalized.ntfyUrl)
            .putString("ntfy_token", normalized.ntfyToken)
            .putBoolean("feishu_enabled", normalized.feishuEnabled)
            .putString("feishu_url", normalized.feishuUrl)
            .putString("feishu_secret", normalized.feishuSecret)
            .apply()
    }

    @Synchronized
    fun loadBatteryState(context: Context): BatteryNotifyState {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return BatteryNotifyState(
            highNotified = sp.getBoolean("battery_high_notified", false),
            lowNotified = sp.getBoolean("battery_low_notified", false)
        )
    }

    @Synchronized
    fun saveBatteryState(context: Context, state: BatteryNotifyState) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("battery_high_notified", state.highNotified)
            .putBoolean("battery_low_notified", state.lowNotified)
            .apply()
    }

    @Synchronized
    fun appendLog(context: Context, message: String) {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val arr = try {
            JSONArray(sp.getString(KEY_LOGS, "[]"))
        } catch (_: Exception) {
            JSONArray()
        }
        val time = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        val updated = JSONArray()
        updated.put("[$time] $message")
        for (i in 0 until minOf(arr.length(), MAX_LOGS - 1)) {
            updated.put(arr.getString(i))
        }
        sp.edit().putString(KEY_LOGS, updated.toString()).apply()
    }

    fun getLogList(context: Context): List<String> {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val arr = try {
            JSONArray(sp.getString(KEY_LOGS, "[]"))
        } catch (_: Exception) {
            return emptyList()
        }
        return (0 until arr.length()).map { arr.getString(it) }
    }

    @Synchronized
    fun clearLogs(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().remove(KEY_LOGS).apply()
    }
}