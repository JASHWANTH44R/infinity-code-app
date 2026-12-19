package com.infinitycode.included

import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject

sealed interface RealtimeEvent {
    data object Joined : RealtimeEvent
    data class JoinError(val message: String) : RealtimeEvent
    data class PostgresChange(
        val type: String,
        val record: IncludedModel?,
        val oldId: String?,
        val table: String = "adminModels",
        val recordJson: JSONObject? = null,
        val oldJson: JSONObject? = null,
    ) : RealtimeEvent
    data class Disconnected(val reason: String) : RealtimeEvent
    data object Other : RealtimeEvent
}

/** Pure Phoenix/Realtime protocol helpers (also used by unit tests). */
object RealtimeProtocol {
    const val TOPIC = "realtime:public:adminModels"

    fun topicFor(table: String): String = "realtime:public:$table"

    fun socketUrl(baseUrl: String, publishableKey: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        val wsBase = when {
            trimmed.startsWith("https://", ignoreCase = true) ->
                "wss://" + trimmed.substring("https://".length)
            trimmed.startsWith("http://", ignoreCase = true) ->
                "ws://" + trimmed.substring("http://".length)
            trimmed.startsWith("wss://", ignoreCase = true) || trimmed.startsWith("ws://", ignoreCase = true) ->
                trimmed
            else -> "wss://$trimmed"
        }
        val encodedKey = URLEncoder.encode(publishableKey.trim(), "UTF-8")
        return "$wsBase/realtime/v1/websocket?apikey=$encodedKey&vsn=1.0.0"
    }

    fun joinMessage(accessToken: String, ref: String, table: String = "adminModels"): String {
        val payload = JSONObject()
            .put(
                "config",
                JSONObject()
                    .put("broadcast", JSONObject().put("ack", false).put("self", false))
                    .put("presence", JSONObject().put("key", ""))
                    .put(
                        "postgres_changes",
                        org.json.JSONArray().put(
                            JSONObject()
                                .put("event", "*")
                                .put("schema", "public")
                                .put("table", table),
                        ),
                    ),
            )
            .put("access_token", accessToken)
        return JSONObject()
            .put("topic", topicFor(table))
            .put("event", "phx_join")
            .put("payload", payload)
            .put("ref", ref)
            .toString()
    }

    fun accessTokenMessage(accessToken: String, ref: String, table: String = "adminModels"): String =
        JSONObject()
            .put("topic", topicFor(table))
            .put("event", "access_token")
            .put("payload", JSONObject().put("access_token", accessToken))
            .put("ref", ref)
            .toString()

    fun heartbeatMessage(ref: String): String =
        JSONObject()
            .put("topic", "phoenix")
            .put("event", "heartbeat")
            .put("payload", JSONObject())
            .put("ref", ref)
            .toString()

    fun parseMessage(raw: String): RealtimeEvent {
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return RealtimeEvent.Other
        val event = root.optString("event", "")
        val payload = root.optJSONObject("payload") ?: JSONObject()
        return when (event) {
            "phx_reply" -> {
                val status = payload.optString("status", "")
                val response = payload.optJSONObject("response")
                if (status == "ok") {
                    RealtimeEvent.Joined
                } else {
                    val reason = response?.optString("reason", "").orEmpty()
                        .ifBlank { response?.optString("message", "").orEmpty() }
                        .ifBlank { "Realtime join failed (${status.ifBlank { "error" }})" }
                    RealtimeEvent.JoinError(reason)
                }
            }
            "postgres_changes" -> {
                val data = payload.optJSONObject("data") ?: payload
                val type = data.optString("type", "").ifBlank { data.optString("eventType", "") }
                val recordObj = data.optJSONObject("record") ?: data.optJSONObject("new")
                val oldObj = data.optJSONObject("old_record") ?: data.optJSONObject("old")
                val table = data.optString("table", "").trim().ifBlank {
                    root.optString("topic", "").substringAfterLast(':').ifBlank { "adminModels" }
                }
                val record = if (table == "adminModels") {
                    IncludedModels.parseAdminModelRecord(recordObj)
                } else {
                    null
                }
                val oldId = oldObj?.optString("id", "")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: oldObj?.optString("modelId", "")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: record?.id
                if (type.isBlank()) RealtimeEvent.Other
                else RealtimeEvent.PostgresChange(
                    type = type,
                    record = record,
                    oldId = oldId,
                    table = table,
                    recordJson = recordObj,
                    oldJson = oldObj,
                )
            }
            "phx_error", "phx_close" -> {
                val reason = payload.optJSONObject("response")?.optString("reason", "").orEmpty()
                    .ifBlank { "Realtime connection closed" }
                RealtimeEvent.Disconnected(reason)
            }
            else -> RealtimeEvent.Other
        }
    }
}

class SupabaseRealtimeClient(
    private val socketUrl: String,
    private val onEvent: (RealtimeEvent) -> Unit,
    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build(),
    private val heartbeatIntervalMs: Long = 20_000L,
    private val table: String = "adminModels",
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refCounter = AtomicInteger(0)
    private var socket: WebSocket? = null
    private var heartbeatJob: Job? = null
    @Volatile private var closedByCaller = false

    fun connect(accessToken: String) {
        closeInternal()
        closedByCaller = false
        refCounter.set(0)
        val request = Request.Builder().url(socketUrl).build()
        val notified = AtomicBoolean(false)
        fun emitDisconnected(reason: String) {
            if (!closedByCaller && notified.compareAndSet(false, true)) {
                emit(RealtimeEvent.Disconnected(reason))
            }
        }

        val webSocket = okHttpClient.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send(RealtimeProtocol.joinMessage(accessToken, nextRef(), table))
                    heartbeatJob?.cancel()
                    heartbeatJob = scope.launch {
                        while (isActive) {
                            delay(heartbeatIntervalMs)
                            webSocket.send(RealtimeProtocol.heartbeatMessage(nextRef()))
                        }
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    emit(RealtimeProtocol.parseMessage(text))
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(code, reason)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    heartbeatJob?.cancel()
                    emitDisconnected(reason.ifBlank { "Realtime connection closed (code $code)" })
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    heartbeatJob?.cancel()
                    emitDisconnected(t.message ?: "Realtime connection failed")
                }
            },
        )
        socket = webSocket
    }

    fun updateAccessToken(accessToken: String) {
        val current = socket ?: return
        current.send(RealtimeProtocol.accessTokenMessage(accessToken, nextRef(), table))
    }

    fun close() {
        closedByCaller = true
        closeInternal()
    }

    fun shutdown() {
        close()
        scope.cancel()
    }

    private fun closeInternal() {
        heartbeatJob?.cancel()
        heartbeatJob = null
        val current = socket
        socket = null
        if (current != null) {
            runCatching { current.close(1000, "client closing") }
        }
    }

    private fun nextRef(): String = refCounter.incrementAndGet().toString()

    private fun emit(event: RealtimeEvent) {
        runCatching { onEvent(event) }
    }
}
