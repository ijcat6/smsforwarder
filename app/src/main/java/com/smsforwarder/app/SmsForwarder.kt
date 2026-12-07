package com.smsforwarder.app

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object SmsForwarder {
    const val CHANNEL_GOTIFY = "gotify"
    const val CHANNEL_NTFY = "ntfy"
    const val CHANNEL_FEISHU = "feishu"

    data class ChannelOutcome(val channel: String, val success: Boolean, val detail: String)
    data class FilterResult(val allow: Boolean, val reason: String = "")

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

    fun dispatchAll(
        context: Context,
        config: ForwardConfig,
        title: String,
        body: String
    ): List<ChannelOutcome> {
        val channels = enabledChannels(config)
        if (channels.isEmpty()) return emptyList()

        val appCtx = context.applicationContext
        val outcomes = mutableListOf<ChannelOutcome>()
        val statuses = mutableListOf<String>()

        for (ch in channels) {
            val outcome = sendToChannel(config, ch, title, body)
            outcomes.add(outcome)
            if (outcome.success) {
                statuses.add("$ch:OK")
            } else {
                statuses.add("$ch:重试中")
                ForwardWorker.enqueueRetry(appCtx, ch, title, body)
            }
        }

        val preview = body.replace("\n", " ").take(48)
        ConfigManager.appendLog(appCtx, "$title -> ${statuses.joinToString(", ")}\n$preview")
        return outcomes
    }

    fun sendToChannel(
        config: ForwardConfig,
        channel: String,
        title: String,
        body: String
    ): ChannelOutcome {
        return try {
            when (channel) {
                CHANNEL_GOTIFY -> sendGotify(config.gotifyUrl, config.gotifyToken, title, body)
                CHANNEL_NTFY -> sendNtfy(config.ntfyUrl, config.ntfyToken, title, body)
                CHANNEL_FEISHU -> sendFeishu(config.feishuUrl, config.feishuSecret, title, body)
                else -> ChannelOutcome(channel, false, "未知通道")
            }
        } catch (e: Exception) {
            ChannelOutcome(channel, false, e.message ?: e.javaClass.simpleName)
        }
    }

    fun enabledChannels(config: ForwardConfig): List<String> {
        val list = mutableListOf<String>()
        if (config.gotifyEnabled && config.gotifyUrl.isNotBlank() && config.gotifyToken.isNotBlank()) {
            list.add(CHANNEL_GOTIFY)
        }
        if (config.ntfyEnabled && config.ntfyUrl.isNotBlank()) {
            list.add(CHANNEL_NTFY)
        }
        if (config.feishuEnabled && config.feishuUrl.isNotBlank()) {
            list.add(CHANNEL_FEISHU)
        }
        return list
    }

    private fun sendGotify(baseUrl: String, token: String, title: String, body: String): ChannelOutcome {
        val endpoint = "${baseUrl.trimEnd('/')}/message"
        val json = JSONObject()
            .put("title", title)
            .put("message", body)
            .put("priority", 5)
            .toString()

        val headers = mapOf(
            "Content-Type" to "application/json; charset=utf-8",
            "X-Gotify-Key" to token
        )
        return postHttp(CHANNEL_GOTIFY, endpoint, headers, json)
    }

    private fun sendNtfy(topicUrl: String, token: String, title: String, body: String): ChannelOutcome {
        val encodedTitle = "=?UTF-8?B?" +
            Base64.encodeToString(title.toByteArray(StandardCharsets.UTF_8), Base64.NO_WRAP) + "?="

        val headers = mutableMapOf(
            "Content-Type" to "text/plain; charset=utf-8",
            "Title" to encodedTitle,
            "Tags" to "envelope"
        )
        if (token.isNotBlank()) {
            headers["Authorization"] = "Bearer $token"
        }
        return postHttp(CHANNEL_NTFY, topicUrl, headers, body)
    }

    private fun sendFeishu(webhookUrl: String, secret: String, title: String, body: String): ChannelOutcome {
        val payload = JSONObject()
            .put("msg_type", "text")
            .put("content", JSONObject().put("text", "$title\n$body"))

        if (secret.isNotBlank()) {
            val timestamp = (System.currentTimeMillis() / 1000L).toString()
            val stringToSign = "$timestamp\n$secret"
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(stringToSign.toByteArray(StandardCharsets.UTF_8), "HmacSHA256"))
            val sign = Base64.encodeToString(mac.doFinal(ByteArray(0)), Base64.NO_WRAP)
            payload.put("timestamp", timestamp)
            payload.put("sign", sign)
        }

        val headers = mapOf("Content-Type" to "application/json; charset=utf-8")
        return postHttp(CHANNEL_FEISHU, webhookUrl, headers, payload.toString())
    }

    private fun postHttp(
        channel: String,
        urlStr: String,
        headers: Map<String, String>,
        payload: String
    ): ChannelOutcome {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 8000
            readTimeout = 8000
            doOutput = true
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        return try {
            OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use { it.write(payload) }
            val code = conn.responseCode
            if (code in 200..299) {
                ChannelOutcome(channel, true, "HTTP $code")
            } else {
                val err = conn.errorStream?.bufferedReader()?.readText()?.take(120).orEmpty()
                ChannelOutcome(channel, false, "HTTP $code $err".trim())
            }
        } finally {
            conn.disconnect()
        }
    }
}