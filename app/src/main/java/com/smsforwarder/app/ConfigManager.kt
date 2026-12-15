package com.smsforwarder.app

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

data class ForwardConfig(
    val sim1Name: String = ConfigManager.DEFAULT_SIM1_NAME,
    val sim2Name: String = ConfigManager.DEFAULT_SIM2_NAME,
    val titleTemplate: String = ConfigManager.DEFAULT_TITLE_TEMPLATE,
    val filterMode: String = ConfigManager.FILTER_OFF,
    val filterKeywords: String = "",
    val gotifyEnabled: Boolean = false,
    val gotifyUrl: String = "",
    val gotifyToken: String = ""
) {
    val parsedKeywords: List<String> = SmsForwarder.parseKeywords(filterKeywords)
}

data class TestDraft(
    val slot: Int,
    val sender: String,
    val body: String
)

object ConfigManager {
    const val DEFAULT_SIM1_NAME = "卡1"
    const val DEFAULT_SIM2_NAME = "卡2"
    const val DEFAULT_TITLE_TEMPLATE = "[{sim}] 短信: {sender}"
    const val DEFAULT_TEST_SENDER = "10086"
    const val DEFAULT_TEST_BODY = "Gotify 连通性与自定义标题测试正常。"

    const val FILTER_OFF = "off"
    const val FILTER_INCLUDE = "include"
    const val FILTER_EXCLUDE = "exclude"

    private const val CONFIG_SCHEMA = "sms_forwarder_config"
    private const val CONFIG_SCHEMA_VERSION = 1

    private const val PREFS_NAME = "sms_forwarder_prefs"
    private const val KEY_LOGS = "recent_logs"
    private const val MAX_LOGS = 20

    private val logTimeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")

    @Volatile
    private var cachedConfig: ForwardConfig? = null

    @Volatile
    private var cachedLogs: List<String>? = null

    fun isLogKey(key: String?): Boolean = key == KEY_LOGS

    fun registerPrefsListener(
        context: Context,
        listener: SharedPreferences.OnSharedPreferenceChangeListener
    ) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterPrefsListener(
        context: Context,
        listener: SharedPreferences.OnSharedPreferenceChangeListener
    ) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .unregisterOnSharedPreferenceChangeListener(listener)
    }

    fun load(context: Context): ForwardConfig {
        cachedConfig?.let { return it }
        synchronized(this) {
            cachedConfig?.let { return it }
            val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val cfg = ForwardConfig(
                sim1Name = sp.getString("sim1_name", DEFAULT_SIM1_NAME).orEmpty().trim(),
                sim2Name = sp.getString("sim2_name", DEFAULT_SIM2_NAME).orEmpty().trim(),
                titleTemplate = sp.getString("title_template", DEFAULT_TITLE_TEMPLATE).orEmpty().trim(),
                filterMode = normalizeFilterMode(sp.getString("filter_mode", FILTER_OFF)),
                filterKeywords = sp.getString("filter_keywords", "").orEmpty().trim(),
                gotifyEnabled = sp.getBoolean("gotify_enabled", false),
                gotifyUrl = sp.getString("gotify_url", "").orEmpty().trim(),
                gotifyToken = sp.getString("gotify_token", "").orEmpty().trim()
            )
            cachedConfig = cfg
            return cfg
        }
    }

    @Synchronized
    fun save(context: Context, config: ForwardConfig) {
        val normalized = ForwardConfig(
            sim1Name = config.sim1Name.trim(),
            sim2Name = config.sim2Name.trim(),
            titleTemplate = config.titleTemplate.trim(),
            filterMode = normalizeFilterMode(config.filterMode),
            filterKeywords = config.filterKeywords.trim(),
            gotifyEnabled = config.gotifyEnabled,
            gotifyUrl = config.gotifyUrl.trim(),
            gotifyToken = config.gotifyToken.trim()
        )
        cachedConfig = normalized
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString("sim1_name", normalized.sim1Name)
            .putString("sim2_name", normalized.sim2Name)
            .putString("title_template", normalized.titleTemplate)
            .putString("filter_mode", normalized.filterMode)
            .putString("filter_keywords", normalized.filterKeywords)
            .putBoolean("gotify_enabled", normalized.gotifyEnabled)
            .putString("gotify_url", normalized.gotifyUrl)
            .putString("gotify_token", normalized.gotifyToken)
            .remove("ntfy_enabled")
            .remove("ntfy_url")
            .remove("ntfy_token")
            .remove("feishu_enabled")
            .remove("feishu_url")
            .remove("feishu_secret")
            .apply()
    }

    fun exportToJson(config: ForwardConfig): String {
        return JSONObject()
            .put("schema", CONFIG_SCHEMA)
            .put("version", CONFIG_SCHEMA_VERSION)
            .put("gotifyEnabled", config.gotifyEnabled)
            .put("gotifyUrl", config.gotifyUrl.trim())
            .put("gotifyToken", config.gotifyToken.trim())
            .put("sim1Name", config.sim1Name.trim())
            .put("sim2Name", config.sim2Name.trim())
            .put("titleTemplate", config.titleTemplate.trim())
            .put("filterMode", normalizeFilterMode(config.filterMode))
            .put("filterKeywords", config.filterKeywords.trim())
            .toString(2)
    }

    fun importFromJson(raw: String): Result<ForwardConfig> {
        val trimmed = raw.trim().removePrefix("\uFEFF")
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("导入内容为空"))
        }
        return try {
            val obj = JSONObject(trimmed)
            val schema = optCleanString(obj, "schema", "")
            val hasRecognizedKey = schema == CONFIG_SCHEMA ||
                obj.has("gotifyUrl") ||
                obj.has("gotifyToken") ||
                obj.has("titleTemplate") ||
                obj.has("filterMode")
            if (!hasRecognizedKey) {
                return Result.failure(IllegalArgumentException("未识别为短信转发配置 JSON"))
            }

            val cfg = ForwardConfig(
                sim1Name = optCleanString(obj, "sim1Name", DEFAULT_SIM1_NAME),
                sim2Name = optCleanString(obj, "sim2Name", DEFAULT_SIM2_NAME),
                titleTemplate = optCleanString(obj, "titleTemplate", DEFAULT_TITLE_TEMPLATE),
                filterMode = normalizeFilterMode(optCleanString(obj, "filterMode", FILTER_OFF)),
                filterKeywords = optCleanString(obj, "filterKeywords", ""),
                gotifyEnabled = obj.optBoolean("gotifyEnabled", false),
                gotifyUrl = optCleanString(obj, "gotifyUrl", ""),
                gotifyToken = optCleanString(obj, "gotifyToken", "")
            )
            Result.success(cfg)
        } catch (_: Exception) {
            Result.failure(IllegalArgumentException("JSON 格式无效，请检查内容是否完整"))
        }
    }

    fun loadTestDraft(context: Context): TestDraft {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val slot = sp.getInt("test_slot", 0).coerceIn(0, 1)
        val sender = sp.getString("test_sender", DEFAULT_TEST_SENDER).orEmpty()
            .ifBlank { DEFAULT_TEST_SENDER }
        val body = sp.getString("test_body", DEFAULT_TEST_BODY).orEmpty()
            .ifBlank { DEFAULT_TEST_BODY }
        return TestDraft(slot, sender, body)
    }

    fun saveTestDraft(context: Context, draft: TestDraft) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putInt("test_slot", draft.slot.coerceIn(0, 1))
            .putString("test_sender", draft.sender.trim())
            .putString("test_body", draft.body)
            .apply()
    }

    /**
     * 后台线程调用时传 sync = true，确保广播/Worker 结束前日志同步落盘不丢失
     */
    @Synchronized
    fun appendLog(context: Context, message: String, sync: Boolean = false) {
        val current = getLogList(context)
        val time = LocalDateTime.now().format(logTimeFormatter)
        val updated = ArrayList<String>(minOf(current.size + 1, MAX_LOGS)).apply {
            add("[$time] $message")
            for (i in 0 until minOf(current.size, MAX_LOGS - 1)) {
                add(current[i])
            }
        }
        cachedLogs = updated
        val arr = JSONArray()
        updated.forEach { arr.put(it) }
        val editor = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LOGS, arr.toString())
        if (sync) {
            editor.commit()
        } else {
            editor.apply()
        }
    }

    fun getLogList(context: Context): List<String> {
        cachedLogs?.let { return it }
        synchronized(this) {
            cachedLogs?.let { return it }
            val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val list = try {
                val arr = JSONArray(sp.getString(KEY_LOGS, "[]"))
                List(arr.length()) { arr.getString(it) }
            } catch (_: Exception) {
                emptyList()
            }
            cachedLogs = list
            return list
        }
    }

    @Synchronized
    fun clearLogs(context: Context) {
        cachedLogs = emptyList()
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().remove(KEY_LOGS).apply()
    }

    private fun normalizeFilterMode(raw: String?): String = when (raw) {
        FILTER_INCLUDE, FILTER_EXCLUDE -> raw
        else -> FILTER_OFF
    }

    private fun optCleanString(obj: JSONObject, key: String, fallback: String): String {
        if (!obj.has(key) || obj.isNull(key)) return fallback
        return obj.optString(key, fallback).trim()
    }
}