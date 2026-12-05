package com.smsforwarder.app

import android.content.Context
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ForwardConfig(
    val sim1Name: String = ConfigManager.DEFAULT_SIM1_NAME,
    val sim2Name: String = ConfigManager.DEFAULT_SIM2_NAME,
    val titleTemplate: String = ConfigManager.DEFAULT_TITLE_TEMPLATE,
    val gotifyEnabled: Boolean,
    val gotifyUrl: String,
    val gotifyToken: String,
    val ntfyEnabled: Boolean,
    val ntfyUrl: String,
    val ntfyToken: String,
    val feishuEnabled: Boolean,
    val feishuUrl: String,
    val feishuSecret: String
)

object ConfigManager {
    const val DEFAULT_SIM1_NAME = "卡1"
    const val DEFAULT_SIM2_NAME = "卡2"
    const val DEFAULT_TITLE_TEMPLATE = "[{sim}] 短信: {sender}"

    private const val PREFS_NAME = "sms_forwarder_prefs"
    private const val KEY_LOGS = "recent_logs"
    private const val MAX_LOGS = 20

    fun load(context: Context): ForwardConfig {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return ForwardConfig(
            sim1Name = sp.getString("sim1_name", DEFAULT_SIM1_NAME).orEmpty().trim(),
            sim2Name = sp.getString("sim2_name", DEFAULT_SIM2_NAME).orEmpty().trim(),
            titleTemplate = sp.getString("title_template", DEFAULT_TITLE_TEMPLATE).orEmpty().trim(),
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
    }

    fun save(context: Context, config: ForwardConfig) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString("sim1_name", config.sim1Name.trim())
            .putString("sim2_name", config.sim2Name.trim())
            .putString("title_template", config.titleTemplate.trim())
            .putBoolean("gotify_enabled", config.gotifyEnabled)
            .putString("gotify_url", config.gotifyUrl.trim())
            .putString("gotify_token", config.gotifyToken.trim())
            .putBoolean("ntfy_enabled", config.ntfyEnabled)
            .putString("ntfy_url", config.ntfyUrl.trim())
            .putString("ntfy_token", config.ntfyToken.trim())
            .putBoolean("feishu_enabled", config.feishuEnabled)
            .putString("feishu_url", config.feishuUrl.trim())
            .putString("feishu_secret", config.feishuSecret.trim())
            .apply()
    }

    @Synchronized
    fun appendLog(context: Context, message: String) {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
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

    fun getLogs(context: Context): String {
        val list = getLogList(context)
        return if (list.isEmpty()) "暂无转发记录" else list.joinToString("\n\n")
    }

    fun getLogList(context: Context): List<String> {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val arr = try {
            JSONArray(sp.getString(KEY_LOGS, "[]"))
        } catch (_: Exception) {
            return emptyList()
        }
        return (0 until arr.length()).map { arr.getString(it) }
    }

    @Synchronized
    fun clearLogs(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().remove(KEY_LOGS).apply()
    }
}