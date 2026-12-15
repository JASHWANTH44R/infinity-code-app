package com.infinitycode.automation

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
 * Loopback-only (`127.0.0.1`) HTTP JSON-RPC 2.0 MCP server for `infinity_automation_mcp`.
 *
 * Security invariants:
 * - Binds strictly to `127.0.0.1` (never `0.0.0.0` or LAN interfaces).
 * - Requires per-process random `Authorization: Bearer <token>` validated with constant-time compare.
 * - Bounded request body (max 256 KB) and per-socket read timeout.
 * - Started and stopped strictly inside [com.infinitycode.service.LinuxEnvironmentService]
 *   (no standalone background daemon).
 */
class AutomationMcpHttpServer(
    private val executor: AutomationToolExecutor,
    private val authTokenProvider: () -> String = { AutomationRuntimeBridge.loopbackBearerToken },
    private val preferredPort: Int = AutomationMcpCatalog.DEFAULT_LOOPBACK_PORT,
) {
    companion object {
        private const val PROTOCOL_VERSION = "2024-11-05"
        private const val MAX_REQUEST_BODY_BYTES = 256 * 1024
        private const val MAX_HEADER_BYTES = 16 * 1024
    }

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
        val sock = try {
            ServerSocket(preferredPort, 16, loopback)
        } catch (_: IOException) {
            // Fallback to ephemeral loopback port if preferred port is occupied
            ServerSocket(0, 16, loopback)
        }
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
                scope.launch {
                    handleClient(client)
                }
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
            s.soTimeout = 70_000 // Allow up to 60s user confirmation dialog + overhead
            val input = BufferedInputStream(s.getInputStream())
            val headerBytes = readUntilHeaderEnd(input) ?: return
            val headerText = headerBytes.toString(Charsets.UTF_8)
            val lines = headerText.split("\r\n")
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
                    headers[line.substring(0, idx).trim().lowercase(Locale.US)] = line.substring(idx + 1).trim()
                }
            }

            // Constant-time Bearer token check
            val expectedAuth = "Bearer ${authTokenProvider()}"
            val actualAuth = headers["authorization"].orEmpty()
            if (!constantTimeEquals(expectedAuth, actualAuth)) {
                writeHttpResponse(s, 401, "Unauthorized", """{"error":"Unauthorized loopback MCP token"}""")
                return
            }

            if (path != AutomationMcpCatalog.ENDPOINT_PATH) {
                writeHttpResponse(s, 404, "Not Found", """{"error":"Not found"}""")
                return
            }
            if (method != "POST") {
                writeHttpResponse(s, 405, "Method Not Allowed", """{"error":"POST required"}""")
                return
            }

            val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
            if (contentLength < 0 || contentLength > MAX_REQUEST_BODY_BYTES) {
                writeHttpResponse(s, 413, "Payload Too Large", """{"error":"Request exceeds 256KB limit"}""")
                return
            }
            val bodyBytes = ByteArray(contentLength)
            var readTotal = 0
            while (readTotal < contentLength) {
                val n = input.read(bodyBytes, readTotal, contentLength - readTotal)
                if (n <= 0) break
                readTotal += n
            }
            val bodyText = bodyBytes.decodeToString(0, readTotal)
            val responseJson = handleJsonRpcRequest(bodyText)
            writeHttpResponse(s, 200, "OK", responseJson.toString())
        }
    }

    internal suspend fun handleJsonRpcRequest(rawBody: String): JSONObject {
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
                        JSONObject()
                            .put("name", AutomationMcpCatalog.BUILTIN_SERVER_NAME)
                            .put("version", "1.0.0"),
                    )
                }
                jsonRpcResult(id, result)
            }

            "notifications/initialized", "ping" -> {
                jsonRpcResult(id, JSONObject())
            }

            "tools/list" -> {
                val arr = JSONArray()
                // Device automation tools + read-only static analysis tools share this one local
                // loopback MCP server (analysis tools bypass Accessibility gating in the executor).
                (AutomationMcpCatalog.tools + com.infinitycode.analysis.AnalysisToolCatalog.tools).forEach {
                    arr.put(it.toMcpToolJson())
                }
                jsonRpcResult(id, JSONObject().put("tools", arr))
            }

            "tools/call" -> {
                val toolName = params.optString("name", "").trim()
                val args = params.optJSONObject("arguments") ?: JSONObject()
                if (toolName.isEmpty()) {
                    return jsonRpcError(id, -32602, "Missing tool name")
                }
                val callResult = executor.executeTool(toolName, args)
                val contentArr = JSONArray().apply {
                    put(
                        JSONObject()
                            .put("type", "text")
                            .put("text", callResult.contentText)
                    )
                }
                val result = JSONObject().apply {
                    put("content", contentArr)
                    put("isError", callResult.isError)
                }
                jsonRpcResult(id, result)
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
        val aBytes = a.toByteArray(Charsets.UTF_8)
        val bBytes = b.toByteArray(Charsets.UTF_8)
        return aBytes.isNotEmpty() && MessageDigest.isEqual(aBytes, bBytes)
    }
}
