package com.infinitycode.engine

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSource
import org.json.JSONArray
import org.json.JSONObject

/** Base64-encoded image attached to a direct chat turn. */
data class DirectChatImage(
    val mimeType: String,
    val base64: String,
)

data class DirectChatMessage(
    val role: String,
    val content: String,
    val images: List<DirectChatImage> = emptyList(),
)

sealed class DirectChatEvent {
    data class TextDelta(val delta: String) : DirectChatEvent()
    data class ReasoningDelta(val delta: String) : DirectChatEvent()
    data class Completed(val inputTokens: Long? = null, val outputTokens: Long? = null) : DirectChatEvent()
    data class Failed(val message: String, val httpCode: Int? = null) : DirectChatEvent()
}

sealed class DirectChatEndpoint {
    abstract val modelId: String

    data class Included(
        override val modelId: String,
        val baseUrl: String,
        val accessToken: String,
        val publishableKey: String,
    ) : DirectChatEndpoint()

    data class OpenAiCompatible(
        override val modelId: String,
        val chatCompletionsUrl: String,
        val apiKey: String,
    ) : DirectChatEndpoint()

    data class Anthropic(
        override val modelId: String,
        val messagesUrl: String,
        val apiKey: String,
        val anthropicVersion: String = "2023-06-01",
        val maxTokens: Int = 4096,
    ) : DirectChatEndpoint()
}

/**
 * Direct chat client used on 32-bit ARM devices where OpenCode's ARM64-only local agent cannot
 * run. Supports admin-provided Infinity Models (via Supabase chat-proxy), OpenAI-compatible BYOK
 * endpoints, and Anthropic-compatible Messages API endpoints.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class DirectChatClient(
    private val httpClient: OkHttpClient = defaultHttpClient(),
) {
    fun stream(endpoint: DirectChatEndpoint, messages: List<DirectChatMessage>): Flow<DirectChatEvent> =
        callbackFlow {
            val request = try {
                buildRequest(endpoint, messages)
            } catch (t: Throwable) {
                trySendBlocking(DirectChatEvent.Failed(t.message ?: "Could not build the chat request."))
                close()
                return@callbackFlow
            }
            val call = httpClient.newCall(request)
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (call.isCanceled()) {
                        close()
                        return
                    }
                    trySendBlocking(DirectChatEvent.Failed(e.message ?: "Network error while contacting the AI provider."))
                    close()
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { res ->
                        try {
                            val body = res.body ?: run {
                                trySendBlocking(DirectChatEvent.Failed("The AI provider returned an empty response.", res.code))
                                close()
                                return
                            }
                            if (!res.isSuccessful) {
                                val raw = body.string()
                                trySendBlocking(
                                    DirectChatEvent.Failed(
                                        message = extractErrorMessage(raw) ?: "AI request failed (HTTP ${res.code}).",
                                        httpCode = res.code,
                                    ),
                                )
                                close()
                                return
                            }
                            val contentType = res.header("Content-Type").orEmpty()
                            val isSse = contentType.contains("text/event-stream", ignoreCase = true)
                            val isAnthropic = endpoint is DirectChatEndpoint.Anthropic
                            val emit: (DirectChatEvent) -> Unit = { event -> trySendBlocking(event) }
                            if (isSse) {
                                val source = body.source()
                                if (isAnthropic) {
                                    streamAnthropicSse(source, res.code, emit)
                                } else {
                                    streamOpenAiSse(source, res.code, emit)
                                }
                            } else {
                                val raw = body.string()
                                if (isAnthropic) {
                                    parseAnthropicJson(raw, res.code, emit)
                                } else {
                                    parseOpenAiJson(raw, res.code, emit)
                                }
                            }
                        } catch (t: Throwable) {
                            if (!call.isCanceled()) {
                                trySendBlocking(DirectChatEvent.Failed(t.message ?: "Failed reading the AI response.", res.code))
                            }
                        } finally {
                            close()
                        }
                    }
                }
            })
            awaitClose { call.cancel() }
        }.buffer(kotlinx.coroutines.channels.Channel.UNLIMITED)

    private fun streamOpenAiSse(
        source: BufferedSource,
        httpCode: Int,
        emit: (DirectChatEvent) -> Unit,
    ) {
        var completed = false
        var failed = false
        var inputTokens: Long? = null
        var outputTokens: Long? = null
        while (!source.exhausted()) {
            val line = source.readUtf8Line() ?: break
            if (!line.startsWith("data:")) continue
            val payload = line.removePrefix("data:").trim()
            if (payload.isEmpty()) continue
            if (payload == "[DONE]") {
                emit(DirectChatEvent.Completed(inputTokens, outputTokens))
                completed = true
                break
            }
            val obj = runCatching { JSONObject(payload) }.getOrNull() ?: continue
            if (obj.has("error")) {
                emit(DirectChatEvent.Failed(extractErrorMessage(obj.toString()) ?: "AI stream error.", httpCode))
                failed = true
                break
            }
            val usage = obj.optJSONObject("usage")
            if (usage != null) {
                usage.optLong("prompt_tokens").takeIf { it > 0L }?.let { inputTokens = it }
                usage.optLong("completion_tokens").takeIf { it > 0L }?.let { outputTokens = it }
            }
            val choices = obj.optJSONArray("choices") ?: continue
            val choice = choices.optJSONObject(0) ?: continue
            val delta = choice.optJSONObject("delta") ?: choice.optJSONObject("message") ?: continue
            val reasoning = delta.optString("reasoning_content", "").ifBlank {
                delta.optString("reasoning", "")
            }
            if (reasoning.isNotEmpty()) {
                emit(DirectChatEvent.ReasoningDelta(reasoning))
            }
            val content = delta.optString("content", "")
            if (content.isNotEmpty()) {
                emit(DirectChatEvent.TextDelta(content))
            }
        }
        if (!completed && !failed) {
            emit(DirectChatEvent.Completed(inputTokens, outputTokens))
        }
    }

    private fun parseOpenAiJson(
        raw: String,
        httpCode: Int,
        emit: (DirectChatEvent) -> Unit,
    ) {
        val obj = runCatching { JSONObject(raw) }.getOrNull()
        if (obj == null || obj.has("error")) {
            emit(DirectChatEvent.Failed(extractErrorMessage(raw) ?: "Malformed AI response.", httpCode))
            return
        }
        val usage = obj.optJSONObject("usage")
        val input = usage?.optLong("prompt_tokens")?.takeIf { it > 0L }
        val output = usage?.optLong("completion_tokens")?.takeIf { it > 0L }
        val choice = obj.optJSONArray("choices")?.optJSONObject(0)
        val message = choice?.optJSONObject("message")
        val reasoning = message?.optString("reasoning_content", "").orEmpty()
        if (reasoning.isNotEmpty()) {
            emit(DirectChatEvent.ReasoningDelta(reasoning))
        }
        val content = message?.optString("content", "").orEmpty()
        if (content.isNotEmpty()) {
            emit(DirectChatEvent.TextDelta(content))
        }
        emit(DirectChatEvent.Completed(input, output))
    }

    private fun streamAnthropicSse(
        source: BufferedSource,
        httpCode: Int,
        emit: (DirectChatEvent) -> Unit,
    ) {
        var completed = false
        var failed = false
        var inputTokens: Long? = null
        var outputTokens: Long? = null
        while (!source.exhausted()) {
            val line = source.readUtf8Line() ?: break
            if (!line.startsWith("data:")) continue
            val payload = line.removePrefix("data:").trim()
            if (payload.isEmpty()) continue
            val obj = runCatching { JSONObject(payload) }.getOrNull() ?: continue
            when (obj.optString("type")) {
                "message_start" -> {
                    val usage = obj.optJSONObject("message")?.optJSONObject("usage")
                    usage?.optLong("input_tokens")?.takeIf { it > 0L }?.let { inputTokens = it }
                }
                "content_block_start" -> {
                    val block = obj.optJSONObject("content_block") ?: continue
                    when (block.optString("type")) {
                        "text" -> block.optString("text", "").takeIf { it.isNotEmpty() }
                            ?.let { emit(DirectChatEvent.TextDelta(it)) }
                        "thinking" -> block.optString("thinking", "").takeIf { it.isNotEmpty() }
                            ?.let { emit(DirectChatEvent.ReasoningDelta(it)) }
                    }
                }
                "content_block_delta" -> {
                    val delta = obj.optJSONObject("delta") ?: continue
                    when (delta.optString("type")) {
                        "text_delta" -> delta.optString("text", "").takeIf { it.isNotEmpty() }
                            ?.let { emit(DirectChatEvent.TextDelta(it)) }
                        "thinking_delta" -> delta.optString("thinking", "").takeIf { it.isNotEmpty() }
                            ?.let { emit(DirectChatEvent.ReasoningDelta(it)) }
                    }
                }
                "message_delta" -> {
                    val usage = obj.optJSONObject("usage")
                    usage?.optLong("output_tokens")?.takeIf { it > 0L }?.let { outputTokens = it }
                    usage?.optLong("input_tokens")?.takeIf { it > 0L }?.let { inputTokens = it }
                }
                "message_stop" -> {
                    emit(DirectChatEvent.Completed(inputTokens, outputTokens))
                    completed = true
                    break
                }
                "error" -> {
                    emit(DirectChatEvent.Failed(extractErrorMessage(payload) ?: "AI stream error.", httpCode))
                    failed = true
                    break
                }
            }
        }
        if (!completed && !failed) {
            emit(DirectChatEvent.Completed(inputTokens, outputTokens))
        }
    }

    private fun parseAnthropicJson(
        raw: String,
        httpCode: Int,
        emit: (DirectChatEvent) -> Unit,
    ) {
        val obj = runCatching { JSONObject(raw) }.getOrNull()
        if (obj == null || obj.optString("type") == "error" || obj.has("error")) {
            emit(DirectChatEvent.Failed(extractErrorMessage(raw) ?: "Malformed AI response.", httpCode))
            return
        }
        val content = obj.optJSONArray("content")
        if (content != null) {
            for (i in 0 until content.length()) {
                val block = content.optJSONObject(i) ?: continue
                when (block.optString("type")) {
                    "text" -> block.optString("text", "").takeIf { it.isNotEmpty() }
                        ?.let { emit(DirectChatEvent.TextDelta(it)) }
                    "thinking" -> block.optString("thinking", "").takeIf { it.isNotEmpty() }
                        ?.let { emit(DirectChatEvent.ReasoningDelta(it)) }
                }
            }
        }
        val usage = obj.optJSONObject("usage")
        val input = usage?.optLong("input_tokens")?.takeIf { it > 0L }
        val output = usage?.optLong("output_tokens")?.takeIf { it > 0L }
        emit(DirectChatEvent.Completed(input, output))
    }

    private fun buildRequest(endpoint: DirectChatEndpoint, messages: List<DirectChatMessage>): Request =
        when (endpoint) {
            is DirectChatEndpoint.Anthropic -> buildAnthropicRequest(endpoint, messages)
            is DirectChatEndpoint.Included, is DirectChatEndpoint.OpenAiCompatible ->
                buildOpenAiRequest(endpoint, messages)
        }

    private fun buildOpenAiRequest(endpoint: DirectChatEndpoint, messages: List<DirectChatMessage>): Request {
        val messageArray = JSONArray()
        for (message in messages) {
            val obj = JSONObject().put("role", message.role)
            if (message.images.isEmpty()) {
                obj.put("content", message.content)
            } else {
                val parts = JSONArray()
                if (message.content.isNotBlank()) {
                    parts.put(JSONObject().put("type", "text").put("text", message.content))
                }
                for (image in message.images) {
                    parts.put(
                        JSONObject()
                            .put("type", "image_url")
                            .put(
                                "image_url",
                                JSONObject().put("url", dataUrl(image)),
                            ),
                    )
                }
                obj.put("content", parts)
            }
            messageArray.put(obj)
        }
        val body = JSONObject()
            .put("model", endpoint.modelId)
            .put("messages", messageArray)
            .put("stream", true)
            .put("stream_options", JSONObject().put("include_usage", true))
            .toString()
        return when (endpoint) {
            is DirectChatEndpoint.Included -> Request.Builder()
                .url("${endpoint.baseUrl.trimEnd('/')}/chat/completions")
                .header("Accept", "text/event-stream, application/json")
                .header("Content-Type", "application/json")
                .header("apikey", endpoint.publishableKey)
                .header("Authorization", "Bearer ${endpoint.accessToken}")
                .post(body.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            is DirectChatEndpoint.OpenAiCompatible -> Request.Builder()
                .url(endpoint.chatCompletionsUrl)
                .header("Accept", "text/event-stream, application/json")
                .header("Content-Type", "application/json")
                .apply {
                    if (endpoint.apiKey.isNotBlank()) header("Authorization", "Bearer ${endpoint.apiKey}")
                }
                .post(body.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            is DirectChatEndpoint.Anthropic -> error("Handled by buildAnthropicRequest")
        }
    }

    private fun buildAnthropicRequest(endpoint: DirectChatEndpoint.Anthropic, messages: List<DirectChatMessage>): Request {
        val systemText = messages
            .filter { it.role == "system" }
            .map { it.content.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n\n")
        val merged = mutableListOf<Pair<String, JSONArray>>()
        for (message in messages) {
            if (message.role == "system") continue
            val role = if (message.role == "assistant") "assistant" else "user"
            val blocks = JSONArray()
            if (message.content.isNotBlank()) {
                blocks.put(JSONObject().put("type", "text").put("text", message.content))
            }
            for (image in message.images) {
                blocks.put(
                    JSONObject()
                        .put("type", "image")
                        .put(
                            "source",
                            JSONObject()
                                .put("type", "base64")
                                .put("media_type", anthropicImageMime(image.mimeType))
                                .put("data", rawBase64(image)),
                        ),
                )
            }
            if (blocks.length() == 0) continue
            val last = merged.lastOrNull()
            if (last != null && last.first == role) {
                for (i in 0 until blocks.length()) last.second.put(blocks.get(i))
            } else {
                merged.add(role to blocks)
            }
        }
        val messageArray = JSONArray()
        for ((role, blocks) in merged) {
            messageArray.put(JSONObject().put("role", role).put("content", blocks))
        }
        val body = JSONObject()
            .put("model", endpoint.modelId)
            .put("max_tokens", endpoint.maxTokens)
            .put("stream", true)
            .put("messages", messageArray)
        if (systemText.isNotEmpty()) body.put("system", systemText)
        return Request.Builder()
            .url(endpoint.messagesUrl)
            .header("Accept", "text/event-stream, application/json")
            .header("Content-Type", "application/json")
            .header("x-api-key", endpoint.apiKey)
            .header("anthropic-version", endpoint.anthropicVersion)
            .post(body.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
    }

    private fun dataUrl(image: DirectChatImage): String {
        if (image.base64.startsWith("data:", ignoreCase = true)) return image.base64
        val mime = image.mimeType.trim().ifBlank { "image/jpeg" }
        return "data:$mime;base64,${image.base64}"
    }

    private fun rawBase64(image: DirectChatImage): String {
        val value = image.base64.trim()
        if (!value.startsWith("data:", ignoreCase = true)) return value
        return value.substringAfter(",", "")
    }

    private fun anthropicImageMime(mimeType: String): String =
        when (val clean = mimeType.trim().lowercase()) {
            "image/jpeg", "image/jpg", "image/png", "image/gif", "image/webp" ->
                if (clean == "image/jpg") "image/jpeg" else clean
            else -> "image/jpeg"
        }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultHttpClient(): OkHttpClient =
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .build()

        fun extractErrorMessage(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            return runCatching {
                val obj = JSONObject(raw)
                val error = obj.opt("error")
                when (error) {
                    is JSONObject -> error.optString("message", "").trim().takeIf { it.isNotEmpty() }
                    is String -> error.trim().takeIf { it.isNotEmpty() }
                    else -> obj.optString("message", "").trim().takeIf { it.isNotEmpty() }
                }
            }.getOrNull()
        }
    }
}
