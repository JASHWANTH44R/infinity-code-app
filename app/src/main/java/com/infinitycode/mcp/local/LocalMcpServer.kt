package com.infinitycode.mcp.local

import android.content.Context
import com.infinitycode.automation.AutomationToolCallResult
import com.infinitycode.automation.AutomationToolSchema
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * One MCP tool server served at a distinct loopback path (`/browser`, `/terminal`, …).
 * Implementations are synchronous from the transport's point of view; [execute] may suspend.
 */
interface LocalMcpToolset {
    val path: String
    val serverName: String
    val instructions: String? get() = null
    fun tools(): List<AutomationToolSchema>
    suspend fun execute(toolName: String, arguments: JSONObject): AutomationToolCallResult
}

/** Small JSON-schema helpers shared by the tool sets. */
object McpSchemas {
    fun objectSchema(
        properties: Map<String, JSONObject>,
        required: List<String> = emptyList(),
    ): JSONObject = JSONObject().apply {
        put("type", "object")
        val props = JSONObject()
        properties.forEach { (key, value) -> props.put(key, value) }
        put("properties", props)
        if (required.isNotEmpty()) put("required", JSONArray(required))
    }

    fun string(description: String, enum: List<String>? = null): JSONObject = JSONObject().apply {
        put("type", "string")
        put("description", description)
        if (!enum.isNullOrEmpty()) {
            put("enum", JSONArray(enum))
        }
    }

    fun integer(description: String, minimum: Int? = null, maximum: Int? = null): JSONObject =
        JSONObject().apply {
            put("type", "integer")
            put("description", description)
            minimum?.let { put("minimum", it) }
            maximum?.let { put("maximum", it) }
        }

    fun boolean(description: String): JSONObject = JSONObject().put("type", "boolean").put("description", description)
}

fun mcpOk(text: String): AutomationToolCallResult = AutomationToolCallResult(isError = false, contentText = text)

fun mcpFail(text: String): AutomationToolCallResult = AutomationToolCallResult(isError = true, contentText = text)

fun mcpJson(json: JSONObject): AutomationToolCallResult = mcpOk(json.toString(2))

/**
 * Loopback-only (`127.0.0.1`) HTTP JSON-RPC 2.0 MCP server for the app's own tool sets.
 *
 * Security invariants (same class as the automation server):
 * - Binds strictly to `127.0.0.1`.
 * - Requires the persistent [LocalMcpAuth] key, accepted as `X-Device-Id` or a Bearer token.
 * - Bounded request body and per-socket read timeout.
 * - Started and stopped only inside [com.infinitycode.service.LinuxEnvironmentService].
 */
class LocalMcpHttpServer(
    toolsets: List<LocalMcpToolset>,
    private val authKeyProvider: () -> String,
    private val preferredPort: Int = LocalMcpRuntime.DEFAULT_PORT,
) {
    companion object {
        private const val PROTOCOL_VERSION = "2024-11-05"
        private const val MAX_REQUEST_BODY_BYTES = 1024 * 1024
        private const val MAX_HEADER_BYTES = 16 * 1024
    }

    private val toolsetsByPath: Map<String, LocalMcpToolset> =
        toolsets.associateBy { it.path.trim().removeSuffix("/").ifBlank { "/" } }

    private var serverSocket: ServerSocket? = null
    private var acceptScope: CoroutineScope? = null
    private var acceptJob: Job? = null

    @Volatile
    var boundPort: Int = -1
        private set

    val isRunning: Boolean
        get() = serverSocket?.isClosed == false && boundPort > 0

    @Synchronized
    fun start(): Int {
        if (isRunning) return boundPort
        val loopback = InetAddress.getByName("127.0.0.1")
        // Fixed port: preset configs store this URL, so an ephemeral fallback would break them.
        val sock = ServerSocket(preferredPort, 16, loopback)
        serverSocket = sock
        boundPort = sock.localPort

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        acceptScope = scope
        acceptJob = scope.launch {
            while (isActive && !sock.isClosed) {
                val client = try {
                    sock.accept()
                } catch (_: SocketException) {
                    break
                } catch (_: IOException) {
                    continue
                }
                scope.launch { handleClient(client) }
            }
        }
        return boundPort
    }

    @Synchronized
    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        acceptScope?.cancel()
        acceptScope = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        boundPort = -1
    }

    private suspend fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 60_000
            val input = BufferedInputStream(s.getInputStream())
            val headerBytes = readUntilHeaderEnd(input) ?: return
            val lines = headerBytes.toString(Charsets.UTF_8).split("\r\n")
            val requestLine = lines.firstOrNull().orEmpty().trim()
            val parts = requestLine.split(' ')
            if (parts.size < 2) {
                writeHttpResponse(s, 400, "Bad Request", """{"error":"Malformed request"}""")
                return
            }
            val method = parts[0].uppercase(Locale.US)
            val path = parts[1].substringBefore('?')

            val headers = LinkedHashMap<String, String>()
            for (line in lines.drop(1)) {
                val idx = line.indexOf(':')
                if (idx > 0) {
                    headers[line.substring(0, idx).trim().lowercase(Locale.US)] =
                        line.substring(idx + 1).trim()
                }
            }

            val expected = authKeyProvider()
            val providedDeviceKey = headers["x-device-id"].orEmpty()
            val providedBearer = headers["authorization"].orEmpty().removePrefix("Bearer ").trim()
            val authorized = constantTimeEquals(expected, providedDeviceKey) ||
                constantTimeEquals(expected, providedBearer)
            if (!authorized) {
                writeHttpResponse(s, 401, "Unauthorized", """{"error":"Unauthorized local MCP key"}""")
                return
            }

            val toolset = toolsetsByPath[path.trim().removeSuffix("/").ifBlank { "/" }]
            if (toolset == null) {
                writeHttpResponse(s, 404, "Not Found", """{"error":"Unknown MCP tool set"}""")
                return
            }
            if (method != "POST") {
                writeHttpResponse(s, 405, "Method Not Allowed", """{"error":"POST required"}""")
                return
            }

            val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
            if (contentLength < 0 || contentLength > MAX_REQUEST_BODY_BYTES) {
                writeHttpResponse(s, 413, "Payload Too Large", """{"error":"Request too large"}""")
                return
            }
            val bodyBytes = ByteArray(contentLength)
            var readTotal = 0
            while (readTotal < contentLength) {
                val n = input.read(bodyBytes, readTotal, contentLength - readTotal)
                if (n <= 0) break
                readTotal += n
            }
            val response = handleJsonRpc(toolset, bodyBytes.decodeToString(0, readTotal))
            writeHttpResponse(s, 200, "OK", response.toString())
        }
    }

    internal suspend fun handleJsonRpc(toolset: LocalMcpToolset, rawBody: String): JSONObject {
        val req = runCatching { JSONObject(rawBody) }.getOrNull()
            ?: return jsonRpcError(JSONObject.NULL, -32700, "Invalid JSON payload")
        val id: Any = if (req.has("id") && !req.isNull("id")) req.get("id") else JSONObject.NULL
        val method = req.optString("method", "").trim()
        val params = req.optJSONObject("params") ?: JSONObject()

        return when (method) {
            "initialize" -> {
                val result = JSONObject().apply {
                    put("protocolVersion", PROTOCOL_VERSION)
                    put("capabilities", JSONObject().put("tools", JSONObject()))
                    put(
                        "serverInfo",
                        JSONObject().put("name", toolset.serverName).put("version", "1.0.0"),
                    )
                    toolset.instructions?.let { put("instructions", it) }
                }
                jsonRpcResult(id, result)
            }

            "notifications/initialized", "ping" -> jsonRpcResult(id, JSONObject())

            "tools/list" -> {
                val arr = JSONArray()
                toolset.tools().forEach { arr.put(it.toMcpToolJson()) }
                jsonRpcResult(id, JSONObject().put("tools", arr))
            }

            "tools/call" -> {
                val toolName = params.optString("name", "").trim()
                val args = params.optJSONObject("arguments") ?: JSONObject()
                if (toolName.isEmpty()) {
                    jsonRpcError(id, -32602, "Missing tool name")
                } else {
                    val call = runCatching { toolset.execute(toolName, args) }
                        .getOrElse { mcpFail(it.message ?: it.javaClass.simpleName) }
                    val content = JSONArray().put(
                        JSONObject().put("type", "text").put("text", call.contentText),
                    )
                    jsonRpcResult(
                        id,
                        JSONObject().put("content", content).put("isError", call.isError),
                    )
                }
            }

            else -> jsonRpcError(id, -32601, "Method not found: $method")
        }
    }

    private fun jsonRpcResult(id: Any, result: JSONObject): JSONObject = JSONObject().apply {
        put("jsonrpc", "2.0")
        put("id", id)
        put("result", result)
    }

    private fun jsonRpcError(id: Any, code: Int, message: String): JSONObject = JSONObject().apply {
        put("jsonrpc", "2.0")
        put("id", id)
        put("error", JSONObject().put("code", code).put("message", message))
    }

    private fun readUntilHeaderEnd(input: BufferedInputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        var matched = 0
        while (out.size() < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b == -1) return null
            out.write(b)
            matched = when {
                matched == 0 && b == '\r'.code -> 1
                matched == 1 && b == '\n'.code -> 2
                matched == 2 && b == '\r'.code -> 3
                matched == 3 && b == '\n'.code -> 4
                b == '\r'.code -> 1
                else -> 0
            }
            if (matched == 4) return out.toByteArray()
        }
        return null
    }

    private fun writeHttpResponse(socket: Socket, code: Int, reason: String, jsonBody: String) {
        val bodyBytes = jsonBody.toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 $code $reason\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${bodyBytes.size}\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }
        val out = socket.getOutputStream()
        out.write(headers.toByteArray(Charsets.US_ASCII))
        out.write(bodyBytes)
        out.flush()
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.isBlank() || b.isBlank()) return false
        return MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
    }
}

/** Process-wide lifecycle for the local tool servers; owned by the foreground service. */
object LocalMcpRuntime {
    const val DEFAULT_PORT = 4098

    @Volatile
    private var server: LocalMcpHttpServer? = null

    @Volatile
    var boundPort: Int = -1
        private set

    /** Fixed port presets are written with; use [boundPort] once the server has started. */
    val port: Int get() = if (boundPort > 0) boundPort else DEFAULT_PORT

    fun deviceKey(context: Context): String = LocalMcpAuth.deviceKey(context)

    @Synchronized
    fun start(context: Context) {
        if (server != null) return
        val app = context.applicationContext
        val keyProvider = { LocalMcpAuth.deviceKey(app) }
        val started = LocalMcpHttpServer(
            toolsets = LocalMcpToolsets.create(app),
            authKeyProvider = keyProvider,
        ).also { it.start() }
        server = started
        boundPort = started.boundPort
    }

    @Synchronized
    fun stop() {
        runCatching { server?.stop() }
        server = null
        boundPort = -1
    }
}