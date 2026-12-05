package com.smsforwarder.app

import android.content.Context
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ForwardConfig(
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
    private const val PREFS_NAME = "sms_forwarder_prefs"
    private const val KEY_LOGS = "recent_logs"
    private const val MAX_LOGS = 20

    fun load(context: Context): ForwardConfig {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return ForwardConfig(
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
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val arr = try {
            JSONArray(sp.getString(KEY_LOGS, "[]"))
        } catch (_: Exception) {
            return "暂无转发记录"
        }
        if (arr.length() == 0) return "暂无转发记录"
        return (0 until arr.length()).joinToString("\n\n") { arr.getString(it) }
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