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
import java.util.concurrent.TimeUnit

object SmsForwarder {
    const val FAST_TOTAL_BUDGET_MS = 7500L
    const val MIN_FAST_BUDGET_MS = 2500L
    const val FAST_CONNECT_TIMEOUT_MS = 3000
    const val FAST_READ_TIMEOUT_MS = 4500
    const val WORKER_CONNECT_TIMEOUT_MS = 10000
    const val WORKER_READ_TIMEOUT_MS = 15000

    private const val MAX_ERROR_READ_BYTES = 512
    private const val MAX_LOG_PREVIEW_CHARS = 200
    private const val ONLINE_RETRY_DELAY_SEC = 15L

    data class SendResult(
        val success: Boolean,
        val retryable: Boolean,
        val detail: String,
        val possiblyDelivered: Boolean = false,
        val elapsedMs: Long = 0L
    )

    data class FilterResult(val allow: Boolean, val reason: String = "")

    fun isValidGotifyUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return false
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return false
        }
        return runCatching {
            val url = URL(trimmed)
            !url.host.isNullOrBlank()
        }.getOrDefault(false)
    }

    fun isGotifyReady(config: ForwardConfig): Boolean {
        return config.gotifyEnabled &&
            isValidGotifyUrl(config.gotifyUrl) &&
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

    /**
     * 广播快路径：按剩余预算动态切分连接与读超时，严防突破 10s ANR 上限
     */
    fun dispatch(
        context: Context,
        config: ForwardConfig,
        title: String,
        body: String,
        maxBudgetMs: Long = FAST_TOTAL_BUDGET_MS
    ) {
        if (!isGotifyReady(config)) return
        val appCtx = context.applicationContext
        val preview = previewOf(body)

        if (!isNetworkAvailable(appCtx)) {
            ForwardWorker.enqueueRetry(appCtx, title, body, initialDelaySec = 0L)
            ConfigManager.appendLog(appCtx, "$title -> 离线，已入队补发\n$preview", sync = true)
            return
        }

        val budget = maxBudgetMs.coerceIn(MIN_FAST_BUDGET_MS, FAST_TOTAL_BUDGET_MS)
        val connectTimeout = ((budget * 2L) / 5L).toInt().coerceIn(1000, FAST_CONNECT_TIMEOUT_MS)
        val readTimeout = (budget - connectTimeout).toInt().coerceIn(1500, FAST_READ_TIMEOUT_MS)

        val result = sendGotify(
            config = config,
            title = title,
            body = body,
            connectTimeoutMs = connectTimeout,
            readTimeoutMs = readTimeout
        )

        when {
            result.success -> {
                ConfigManager.appendLog(
                    appCtx,
                    "$title -> OK (${result.elapsedMs}ms)\n$preview",
                    sync = true
                )
            }
            result.possiblyDelivered -> {
                ConfigManager.appendLog(
                    appCtx,
                    "$title -> 可能已送达(${result.detail}, ${result.elapsedMs}ms)\n$preview",
                    sync = true
                )
            }
            result.retryable -> {
                ForwardWorker.enqueueRetry(appCtx, title, body, initialDelaySec = ONLINE_RETRY_DELAY_SEC)
                ConfigManager.appendLog(
                    appCtx,
                    "$title -> 重试中(${result.detail}, ${result.elapsedMs}ms)\n$preview",
                    sync = true
                )
            }
            else -> {
                ConfigManager.appendLog(
                    appCtx,
                    "$title -> 失败(${result.detail}, ${result.elapsedMs}ms)\n$preview",
                    sync = true
                )
            }
        }
    }

    fun sendGotify(
        config: ForwardConfig,
        title: String,
        body: String,
        connectTimeoutMs: Int = WORKER_CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = WORKER_READ_TIMEOUT_MS,
        onConnectionCreated: ((HttpURLConnection?) -> Unit)? = null
    ): SendResult {
        val baseUrl = config.gotifyUrl.trim()
        val token = config.gotifyToken.trim()
        if (baseUrl.isBlank() || token.isBlank()) {
            return SendResult(success = false, retryable = false, detail = "未配置服务器地址或 Token")
        }
        if (!isValidGotifyUrl(baseUrl)) {
            return SendResult(success = false, retryable = false, detail = "服务器地址需为有效的 http:// 或 https:// URL")
        }

        val endpoint = buildGotifyEndpoint(baseUrl)
        val bodyBytes = JSONObject()
            .put("title", title)
            .put("message", body)
            .put("priority", 5)
            .toString()
            .toByteArray(StandardCharsets.UTF_8)

        val startNs = System.nanoTime()
        fun elapsedMs(): Long = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs).coerceAtLeast(1L)

        var conn: HttpURLConnection? = null
        var requestSent = false
        return try {
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                instanceFollowRedirects = false
                useCaches = false
                doOutput = true
                setFixedLengthStreamingMode(bodyBytes.size)
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("X-Gotify-Key", token)
                setRequestProperty("Connection", "close")
            }
            onConnectionCreated?.invoke(conn)

            conn.outputStream.use {
                it.write(bodyBytes)
                it.flush()
            }
            requestSent = true

            val code = conn.responseCode
            val cost = elapsedMs()
            when {
                code in 200..299 -> {
                    drainQuietly(conn.inputStream)
                    SendResult(success = true, retryable = false, detail = "HTTP $code", elapsedMs = cost)
                }
                code in 300..399 -> {
                    SendResult(
                        success = false,
                        retryable = false,
                        detail = "HTTP $code 重定向，请检查是否应使用 https://",
                        elapsedMs = cost
                    )
                }
                else -> {
                    val err = readStreamLimited(conn.errorStream, MAX_ERROR_READ_BYTES)
                        .replace("\n", " ")
                        .trim()
                        .take(100)
                    val maybeSent = code == 504
                    val retryable = code == 408 || code == 429 || (code in 500..599 && code != 504)
                    SendResult(
                        success = false,
                        retryable = retryable,
                        detail = "HTTP $code $err".trim(),
                        possiblyDelivered = maybeSent,
                        elapsedMs = cost
                    )
                }
            }
        } catch (_: MalformedURLException) {
            SendResult(success = false, retryable = false, detail = "服务器 URL 格式无效", elapsedMs = elapsedMs())
        } catch (e: SocketTimeoutException) {
            val cost = elapsedMs()
            if (requestSent) {
                SendResult(
                    success = false,
                    retryable = false,
                    detail = "等待回包超时",
                    possiblyDelivered = true,
                    elapsedMs = cost
                )
            } else {
                SendResult(
                    success = false,
                    retryable = true,
                    detail = "连接超时(${e.message ?: "connect"})",
                    elapsedMs = cost
                )
            }
        } catch (e: IOException) {
            // 连接重置/流中断等非超时 IO 异常（含本地代理断连）统一保留重试，防止静默漏转
            SendResult(
                success = false,
                retryable = true,
                detail = e.message ?: e.javaClass.simpleName,
                elapsedMs = elapsedMs()
            )
        } catch (e: Exception) {
            SendResult(
                success = false,
                retryable = false,
                detail = e.message ?: e.javaClass.simpleName,
                elapsedMs = elapsedMs()
            )
        } finally {
            onConnectionCreated?.invoke(null)
            runCatching { conn?.disconnect() }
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