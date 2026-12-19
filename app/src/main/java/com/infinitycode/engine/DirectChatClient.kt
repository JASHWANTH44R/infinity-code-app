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
import org.json.JSONArray
import org.json.JSONObject

data class DirectChatMessage(val role: String, val content: String)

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
}

/**
 * Direct OpenAI-compatible chat client used on 32-bit ARM devices where OpenCode's ARM64-only
 * local agent cannot run. Supports admin-provided Infinity Models (via Supabase chat-proxy) and
 * OpenAI-compatible BYOK endpoints.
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
                            val source = body.source()
                            if (contentType.contains("text/event-stream", ignoreCase = true)) {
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
                                        trySendBlocking(DirectChatEvent.Completed(inputTokens, outputTokens))
                                        completed = true
                                        break
                                    }
                                    val obj = runCatching { JSONObject(payload) }.getOrNull() ?: continue
                                    if (obj.has("error")) {
                                        trySendBlocking(DirectChatEvent.Failed(extractErrorMessage(obj.toString()) ?: "AI stream error.", res.code))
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
                                        trySendBlocking(DirectChatEvent.ReasoningDelta(reasoning))
                                    }
                                    val content = delta.optString("content", "")
                                    if (content.isNotEmpty()) {
                                        trySendBlocking(DirectChatEvent.TextDelta(content))
                                    }
                                }
                                if (!completed && !failed) {
                                    trySendBlocking(DirectChatEvent.Completed(inputTokens, outputTokens))
                                }
                            } else {
                                val raw = body.string()
                                val obj = runCatching { JSONObject(raw) }.getOrNull()
                                if (obj == null || obj.has("error")) {
                                    trySendBlocking(DirectChatEvent.Failed(extractErrorMessage(raw) ?: "Malformed AI response.", res.code))
                                } else {
                                    val usage = obj.optJSONObject("usage")
                                    val input = usage?.optLong("prompt_tokens")?.takeIf { it > 0L }
                                    val output = usage?.optLong("completion_tokens")?.takeIf { it > 0L }
                                    val choice = obj.optJSONArray("choices")?.optJSONObject(0)
                                    val message = choice?.optJSONObject("message")
                                    val reasoning = message?.optString("reasoning_content", "").orEmpty()
                                    if (reasoning.isNotEmpty()) {
                                        trySendBlocking(DirectChatEvent.ReasoningDelta(reasoning))
                                    }
                                    val content = message?.optString("content", "").orEmpty()
                                    if (content.isNotEmpty()) {
                                        trySendBlocking(DirectChatEvent.TextDelta(content))
                                    }
                                    trySendBlocking(DirectChatEvent.Completed(input, output))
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

    private fun buildRequest(endpoint: DirectChatEndpoint, messages: List<DirectChatMessage>): Request {
        val messageArray = JSONArray()
        for (message in messages) {
            messageArray.put(
                JSONObject()
                    .put("role", message.role)
                    .put("content", message.content),
            )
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
        }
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
