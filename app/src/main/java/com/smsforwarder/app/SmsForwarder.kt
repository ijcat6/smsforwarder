package com.smsforwarder.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.URL
import java.nio.charset.StandardCharsets

object SmsForwarder {
    const val FAST_CONNECT_TIMEOUT_MS = 3500
    const val FAST_READ_TIMEOUT_MS = 4000
    const val WORKER_CONNECT_TIMEOUT_MS = 10000
    const val WORKER_READ_TIMEOUT_MS = 10000

    data class SendResult(val success: Boolean, val retryable: Boolean, val detail: String)
    data class FilterResult(val allow: Boolean, val reason: String = "")

    fun isGotifyReady(config: ForwardConfig): Boolean {
        return config.gotifyEnabled &&
            config.gotifyUrl.isNotBlank() &&
            config.gotifyToken.isNotBlank()
    }

    fun isNetworkAvailable(context: Context): Boolean {
        val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)
            ?: return true
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun parseKeywords(raw: String): List<String> {
        return raw.split('\n', '\r', ',', '，', ';', '；')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    fun evaluateFilter(config: ForwardConfig, sender: String, body: String): FilterResult {
        if (config.filterMode == ConfigManager.FILTER_OFF) return FilterResult(true)
        val keywords = parseKeywords(config.filterKeywords)
        if (keywords.isEmpty()) return FilterResult(true)

        val target = "$sender\n$body"
        val matched = keywords.firstOrNull { target.contains(it, ignoreCase = true) }

        return when (config.filterMode) {
            ConfigManager.FILTER_INCLUDE -> {
                if (matched != null) {
                    FilterResult(true, "命中白名单:$matched")
                } else {
                    FilterResult(false, "未命中白名单")
                }
            }
            ConfigManager.FILTER_EXCLUDE -> {
                if (matched != null) {
                    FilterResult(false, "命中黑名单:$matched")
                } else {
                    FilterResult(true)
                }
            }
            else -> FilterResult(true)
        }
    }

    fun formatTitle(config: ForwardConfig, slot: Int, sender: String): String {
        return formatTitle(config.sim1Name, config.sim2Name, config.titleTemplate, slot, sender)
    }

    fun formatTitle(
        sim1Name: String,
        sim2Name: String,
        titleTemplate: String,
        slot: Int,
        sender: String
    ): String {
        val simName = when (slot) {
            0 -> sim1Name.trim().ifBlank { ConfigManager.DEFAULT_SIM1_NAME }
            1 -> sim2Name.trim().ifBlank { ConfigManager.DEFAULT_SIM2_NAME }
            in 2..Int.MAX_VALUE -> "卡${slot + 1}"
            else -> "未知卡"
        }
        val slotNum = if (slot >= 0) (slot + 1).toString() else "?"
        val template = titleTemplate.trim().ifBlank { ConfigManager.DEFAULT_TITLE_TEMPLATE }
        return template
            .replace("{sim}", simName)
            .replace("{slot}", slotNum)
            .replace("{sender}", sender)
    }

    /**
     * 广播快路径分发：离线直接入队补发，在线尝试极速直发，仅对可恢复错误调度 WorkManager
     */
    fun dispatch(context: Context, config: ForwardConfig, title: String, body: String) {
        if (!isGotifyReady(config)) return
        val appCtx = context.applicationContext
        val preview = body.replace("\n", " ").take(48)

        if (!isNetworkAvailable(appCtx)) {
            ForwardWorker.enqueueRetry(appCtx, title, body)
            ConfigManager.appendLog(appCtx, "$title -> 离线，已入队补发\n$preview")
            return
        }

        val result = sendGotify(
            config = config,
            title = title,
            body = body,
            connectTimeoutMs = FAST_CONNECT_TIMEOUT_MS,
            readTimeoutMs = FAST_READ_TIMEOUT_MS
        )

        when {
            result.success -> {
                ConfigManager.appendLog(appCtx, "$title -> OK\n$preview")
            }
            result.retryable -> {
                ForwardWorker.enqueueRetry(appCtx, title, body)
                ConfigManager.appendLog(appCtx, "$title -> 重试中(${result.detail})\n$preview")
            }
            else -> {
                ConfigManager.appendLog(appCtx, "$title -> 失败(${result.detail})\n$preview")
            }
        }
    }

    fun sendGotify(
        config: ForwardConfig,
        title: String,
        body: String,
        connectTimeoutMs: Int = WORKER_CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = WORKER_READ_TIMEOUT_MS
    ): SendResult {
        val baseUrl = config.gotifyUrl.trim()
        val token = config.gotifyToken.trim()
        if (baseUrl.isBlank() || token.isBlank()) {
            return SendResult(success = false, retryable = false, detail = "未配置服务器地址或 Token")
        }
        if (!baseUrl.startsWith("http://", ignoreCase = true) &&
            !baseUrl.startsWith("https://", ignoreCase = true)
        ) {
            return SendResult(success = false, retryable = false, detail = "地址需以 http:// 或 https:// 开头")
        }

        val endpoint = "${baseUrl.trimEnd('/')}/message"
        val bodyBytes = JSONObject()
            .put("title", title)
            .put("message", body)
            .put("priority", 5)
            .toString()
            .toByteArray(StandardCharsets.UTF_8)

        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                useCaches = false
                doOutput = true
                setFixedLengthStreamingMode(bodyBytes.size)
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("X-Gotify-Key", token)
                setRequestProperty("Connection", "close")
            }

            conn.outputStream.use { it.write(bodyBytes) }
            val code = conn.responseCode

            if (code in 200..299) {
                runCatching { conn.inputStream?.use { stream -> stream.skip(Long.MAX_VALUE) } }
                SendResult(success = true, retryable = false, detail = "HTTP $code")
            } else {
                val err = runCatching {
                    conn.errorStream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }
                }.getOrNull()?.take(100).orEmpty()
                val retryable = code == 408 || code == 429 || code >= 500
                SendResult(success = false, retryable = retryable, detail = "HTTP $code $err".trim())
            }
        } catch (_: MalformedURLException) {
            SendResult(success = false, retryable = false, detail = "服务器 URL 格式无效")
        } catch (e: IOException) {
            SendResult(success = false, retryable = true, detail = e.message ?: e.javaClass.simpleName)
        } catch (e: Exception) {
            SendResult(success = false, retryable = false, detail = e.message ?: e.javaClass.simpleName)
        } finally {
            conn?.disconnect()
        }
    }
}