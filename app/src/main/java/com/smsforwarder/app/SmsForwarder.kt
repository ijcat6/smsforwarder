package com.smsforwarder.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.SocketTimeoutException
import java.net.URL
import java.nio.charset.StandardCharsets

object SmsForwarder {
    const val FAST_CONNECT_TIMEOUT_MS = 3000
    const val FAST_READ_TIMEOUT_MS = 5000
    const val WORKER_CONNECT_TIMEOUT_MS = 10000
    const val WORKER_READ_TIMEOUT_MS = 15000

    private const val MAX_ERROR_READ_BYTES = 512
    private const val MAX_LOG_PREVIEW_CHARS = 200
    private const val ONLINE_RETRY_DELAY_SEC = 15L

    data class SendResult(
        val success: Boolean,
        val retryable: Boolean,
        val detail: String,
        val possiblyDelivered: Boolean = false
    )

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
        if (raw.isBlank()) return emptyList()
        return raw.split('\n', '\r', ',', '，', ';', '；')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }

    fun evaluateFilter(config: ForwardConfig, sender: String, body: String): FilterResult {
        if (config.filterMode == ConfigManager.FILTER_OFF) return FilterResult(true)
        val keywords = config.parsedKeywords
        if (keywords.isEmpty()) return FilterResult(true)

        val matched = keywords.firstOrNull { kw ->
            sender.contains(kw, ignoreCase = true) || body.contains(kw, ignoreCase = true)
        }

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

    fun previewOf(body: String): String = body.replace("\n", " ").trim().take(MAX_LOG_PREVIEW_CHARS)

    fun truncateUtf8(text: String, maxBytes: Int): String {
        if (maxBytes <= 0) return ""
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        if (bytes.size <= maxBytes) return text
        var end = maxBytes
        while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) {
            end--
        }
        return String(bytes, 0, end, StandardCharsets.UTF_8)
    }

    fun dispatch(context: Context, config: ForwardConfig, title: String, body: String) {
        if (!isGotifyReady(config)) return
        val appCtx = context.applicationContext
        val preview = previewOf(body)

        if (!isNetworkAvailable(appCtx)) {
            ForwardWorker.enqueueRetry(appCtx, title, body, initialDelaySec = 0L)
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
            result.possiblyDelivered -> {
                // 请求已发出仅回包超时，不再盲目重发避免 Gotify 收到重复消息
                ConfigManager.appendLog(appCtx, "$title -> 可能已送达(${result.detail})\n$preview")
            }
            result.retryable -> {
                ForwardWorker.enqueueRetry(appCtx, title, body, initialDelaySec = ONLINE_RETRY_DELAY_SEC)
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

        val endpoint = buildGotifyEndpoint(baseUrl)
        val bodyBytes = JSONObject()
            .put("title", title)
            .put("message", body)
            .put("priority", 5)
            .toString()
            .toByteArray(StandardCharsets.UTF_8)

        var conn: HttpURLConnection? = null
        var requestSent = false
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

            conn.outputStream.use {
                it.write(bodyBytes)
                it.flush()
            }
            requestSent = true

            val code = conn.responseCode
            if (code in 200..299) {
                drainQuietly(conn.inputStream)
                SendResult(success = true, retryable = false, detail = "HTTP $code")
            } else {
                val err = readStreamLimited(conn.errorStream, MAX_ERROR_READ_BYTES)
                    .replace("\n", " ")
                    .trim()
                    .take(100)
                // 504 网关超时也可能是上游已处理完毕，避免重复推送
                val retryable = code == 408 || code == 429 || (code in 500..599 && code != 504)
                val maybeSent = code == 504
                SendResult(
                    success = false,
                    retryable = retryable,
                    detail = "HTTP $code $err".trim(),
                    possiblyDelivered = maybeSent
                )
            }
        } catch (_: MalformedURLException) {
            SendResult(success = false, retryable = false, detail = "服务器 URL 格式无效")
        } catch (e: SocketTimeoutException) {
            if (requestSent) {
                SendResult(
                    success = false,
                    retryable = false,
                    detail = "等待回包超时",
                    possiblyDelivered = true
                )
            } else {
                SendResult(
                    success = false,
                    retryable = true,
                    detail = "连接超时(${e.message ?: "connect"})"
                )
            }
        } catch (e: IOException) {
            if (requestSent) {
                SendResult(
                    success = false,
                    retryable = false,
                    detail = "回包中断(${e.message ?: e.javaClass.simpleName})",
                    possiblyDelivered = true
                )
            } else {
                SendResult(
                    success = false,
                    retryable = true,
                    detail = e.message ?: e.javaClass.simpleName
                )
            }
        } catch (e: Exception) {
            SendResult(success = false, retryable = false, detail = e.message ?: e.javaClass.simpleName)
        } finally {
            conn?.disconnect()
        }
    }

    private fun buildGotifyEndpoint(baseUrl: String): String {
        val cleaned = baseUrl.trimEnd('/')
        return if (cleaned.endsWith("/message", ignoreCase = true)) cleaned else "$cleaned/message"
    }

    private fun drainQuietly(stream: InputStream?) {
        if (stream == null) return
        runCatching {
            stream.use { input ->
                val buf = ByteArray(256)
                input.read(buf)
            }
        }
    }

    private fun readStreamLimited(stream: InputStream?, maxBytes: Int): String {
        if (stream == null) return ""
        return runCatching {
            stream.use { input ->
                val buf = ByteArray(maxBytes)
                var total = 0
                while (total < maxBytes) {
                    val read = input.read(buf, total, maxBytes - total)
                    if (read <= 0) break
                    total += read
                }
                String(buf, 0, total, StandardCharsets.UTF_8)
            }
        }.getOrDefault("")
    }
}