package com.infinitycode.engine

import com.infinitycode.automation.AutomationMcpCatalog
import com.infinitycode.automation.AutomationRuntimeBridge
import com.infinitycode.data.db.McpPermissionPolicy
import com.infinitycode.data.db.McpServerEntity
import com.infinitycode.data.db.McpTransport
import com.infinitycode.security.LogRedactor
import com.infinitycode.security.SecretStore
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

data class McpToolInfo(
    val name: String,
    val description: String,
)

data class McpTestResult(
    val success: Boolean,
    val status: String,
    val tools: List<McpToolInfo> = emptyList(),
    val logs: List<String> = emptyList(),
    val error: String? = null,
    val timedOut: Boolean = false,
)

/**
 * Pure & real MCP (Model Context Protocol) engine supporting stdio and HTTP transports.
 *
 * Security & trust boundaries:
 * - Never executes an untrusted stdio command without explicit user consent ([McpServerEntity.userConsented]).
 * - Environment secrets are encrypted with Android Keystore via [SecretStore] and redacted from all logs.
 * - All MCP tool outputs and descriptions are treated strictly as UNTRUSTED DATA (plain text only,
 *   never executed or interpreted as instructions or HTML).
 * - Enforces per-server and per-tool permission policies (`ASK`, `ALLOW`, `DENY`).
 */
class McpEngine(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build(),
) {

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private const val PROTOCOL_VERSION = "2024-11-05"

        fun parseArgsJson(argsJson: String): List<String> = runCatching {
            val arr = JSONArray(argsJson)
            List(arr.length()) { arr.optString(it, "") }.filter { it.isNotEmpty() }
        }.getOrDefault(emptyList())

        fun encodeArgsJson(args: List<String>): String {
            val arr = JSONArray()
            args.map { it.trim() }.filter { it.isNotEmpty() }.forEach { arr.put(it) }
            return arr.toString()
        }

        fun parseToolPermissions(json: String): Map<String, McpPermissionPolicy> = runCatching {
            val obj = JSONObject(json)
            val map = mutableMapOf<String, McpPermissionPolicy>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = McpPermissionPolicy.fromId(obj.optString(k))
            }
            map
        }.getOrDefault(emptyMap())

        fun encodeToolPermissions(map: Map<String, McpPermissionPolicy>): String {
            val obj = JSONObject()
            map.forEach { (k, v) -> obj.put(k, v.id) }
            return obj.toString()
        }

        fun parseToolsCache(json: String): List<McpToolInfo> = runCatching {
            val arr = JSONArray(json)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val name = o.optString("name", "").trim()
                    if (name.isNotEmpty()) {
                        add(McpToolInfo(name = name, description = o.optString("description", "")))
                    }
                }
            }
        }.getOrDefault(emptyList())

        fun encodeToolsCache(tools: List<McpToolInfo>): String {
            val arr = JSONArray()
            tools.forEach { t ->
                arr.put(JSONObject().put("name", t.name).put("description", t.description))
            }
            return arr.toString()
        }

        fun encryptEnvMap(env: Map<String, String>, secretStore: SecretStore): String {
            if (env.isEmpty()) return ""
            val obj = JSONObject()
            env.forEach { (k, v) ->
                if (k.isNotBlank()) obj.put(k.trim(), v)
            }
            return secretStore.encrypt(obj.toString())
        }

        fun decryptEnvMap(encryptedJson: String, secretStore: SecretStore): Map<String, String> {
            if (encryptedJson.isBlank()) return emptyMap()
            return runCatching {
                val plain = secretStore.decrypt(encryptedJson)
                val obj = JSONObject(plain)
                val out = linkedMapOf<String, String>()
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    out[k] = obj.optString(k, "")
                }
                out
            }.getOrDefault(emptyMap())
        }

        fun isBuiltinAutomationServer(server: McpServerEntity): Boolean =
            server.id == AutomationMcpCatalog.BUILTIN_SERVER_ID

        fun requiresExplicitConsent(server: McpServerEntity): Boolean =
            server.mcpTransport == McpTransport.STDIO || isBuiltinAutomationServer(server)

        fun evaluateToolPermission(server: McpServerEntity, toolName: String): McpPermissionPolicy {
            if (!server.enabled) return McpPermissionPolicy.DENY
            if (requiresExplicitConsent(server) && !server.userConsented) {
                return McpPermissionPolicy.DENY
            }
            val perTool = parseToolPermissions(server.toolPermissionsJson)
            return perTool[toolName] ?: server.defaultPolicy
        }

        /**
         * Wraps untrusted MCP tool output safely as plain text with control characters stripped
         * and known secrets redacted.
         */
        fun sanitizeUntrustedToolOutput(raw: String, knownSecrets: Collection<String> = emptyList()): String {
            val noControl = raw.replace(Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F]"), "")
            return LogRedactor.redact(noControl, knownSecrets)
        }
    }

    /**
     * Real MCP connection test (JSON-RPC 2.0 `initialize` + `tools/list`) with strict timeout handling.
     * - Blocks stdio execution if [server.userConsented] is false.
     * - Handles invalid commands, HTTP errors, disconnects, and timeouts gracefully.
     */
    suspend fun testConnection(
        server: McpServerEntity,
        decryptedEnv: Map<String, String>,
        timeoutMs: Long = 8_000L,
        stdioProcessFactory: ((command: List<String>, env: Map<String, String>) -> Process)? = null,
    ): McpTestResult = withContext(Dispatchers.IO) {
        val knownSecrets = decryptedEnv.values.filter { it.length >= 6 }
        when (server.mcpTransport) {
            McpTransport.STDIO -> {
                if (!server.userConsented) {
                    return@withContext McpTestResult(
                        success = false,
                        status = "Consent Required",
                        error = "Untrusted stdio command '${server.command}' cannot run until you explicitly grant consent.",
                        logs = listOf("Blocked stdio execution: user consent not granted."),
                    )
                }
                val cmd = server.command.trim()
                if (cmd.isEmpty()) {
                    return@withContext McpTestResult(
                        success = false,
                        status = "Invalid Command",
                        error = "Command is required for stdio MCP server.",
                    )
                }
                testStdioMcp(
                    command = listOf(cmd) + parseArgsJson(server.argsJson),
                    env = decryptedEnv,
                    timeoutMs = timeoutMs,
                    knownSecrets = knownSecrets,
                    processFactory = stdioProcessFactory,
                )
            }
            McpTransport.HTTP -> {
                if (isBuiltinAutomationServer(server) && !server.userConsented) {
                    return@withContext McpTestResult(
                        success = false,
                        status = "Consent Required",
                        error = "Built-in '${server.name}' cannot connect until you explicitly grant consent.",
                        logs = listOf("Blocked automation MCP connection: user consent not granted."),
                    )
                }
                val effectiveUrl = if (isBuiltinAutomationServer(server)) {
                    val livePort = AutomationRuntimeBridge.scopeState.value.loopbackPort
                    "http://127.0.0.1:$livePort${AutomationMcpCatalog.ENDPOINT_PATH}"
                } else {
                    server.endpointUrl.trim()
                }
                if (!effectiveUrl.startsWith("http://") && !effectiveUrl.startsWith("https://")) {
                    return@withContext McpTestResult(
                        success = false,
                        status = "Invalid Endpoint",
                        error = "MCP HTTP endpoint must start with https:// or http://.",
                    )
                }
                val effectiveEnv = if (isBuiltinAutomationServer(server) && decryptedEnv["MCP_AUTH_HEADER"].isNullOrBlank()) {
                    decryptedEnv + ("MCP_AUTH_HEADER" to "Bearer ${AutomationRuntimeBridge.loopbackBearerToken}")
                } else {
                    decryptedEnv
                }
                val mergedSecrets = knownSecrets + listOfNotNull(effectiveEnv["MCP_AUTH_HEADER"]?.takeIf { it.length >= 6 })
                testHttpMcp(url = effectiveUrl, env = effectiveEnv, timeoutMs = timeoutMs, knownSecrets = mergedSecrets)
            }
        }
    }

    private suspend fun testStdioMcp(
        command: List<String>,
        env: Map<String, String>,
        timeoutMs: Long,
        knownSecrets: List<String>,
        processFactory: ((List<String>, Map<String, String>) -> Process)?,
    ): McpTestResult {
        val logs = mutableListOf<String>()
        var process: Process? = null
        return try {
            val result = withTimeoutOrNull(timeoutMs) {
                logs.add("Spawning stdio MCP: ${command.first()} (${command.size - 1} args)")
                process = if (processFactory != null) {
                    processFactory(command, env)
                } else {
                    ProcessBuilder(command).apply {
                        redirectErrorStream(false)
                        environment().putAll(env)
                    }.start()
                }
                val proc = process!!
                val writer = BufferedWriter(OutputStreamWriter(proc.outputStream, Charsets.UTF_8))
                val reader = BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8))

                val initReq = JSONObject().apply {
                    put("jsonrpc", "2.0")
                    put("id", 1)
                    put("method", "initialize")
                    put(
                        "params",
                        JSONObject().apply {
                            put("protocolVersion", PROTOCOL_VERSION)
                            put("capabilities", JSONObject())
                            put("clientInfo", JSONObject().put("name", "infinity-code").put("version", "1.0"))
                        },
                    )
                }
                writer.write(initReq.toString())
                writer.newLine()
                writer.flush()
                logs.add("Sent JSON-RPC initialize")

                val initLine = reader.readLine()
                    ?: throw IOException("MCP stdio server disconnected before responding to initialize.")
                val initObj = JSONObject(initLine)
                if (initObj.has("error") && !initObj.isNull("error")) {
                    throw IOException("MCP initialize error: ${initObj.optJSONObject("error")?.optString("message") ?: initLine.take(140)}")
                }
                logs.add("Received initialize response")

                val toolsReq = JSONObject().apply {
                    put("jsonrpc", "2.0")
                    put("id", 2)
                    put("method", "tools/list")
                    put("params", JSONObject())
                }
                writer.write(toolsReq.toString())
                writer.newLine()
                writer.flush()

                val toolsLine = reader.readLine()
                    ?: throw IOException("MCP stdio server disconnected before responding to tools/list.")
                val tools = parseToolsListResponse(toolsLine, knownSecrets)
                logs.add("Discovered ${tools.size} tool(s)")

                McpTestResult(
                    success = true,
                    status = "Connected (${tools.size} tools)",
                    tools = tools,
                    logs = logs.map { LogRedactor.redact(it, knownSecrets) },
                )
            }
            result ?: McpTestResult(
                success = false,
                status = "Timed Out",
                timedOut = true,
                error = "MCP stdio server did not respond within ${timeoutMs / 1000}s.",
                logs = (logs + "Timed out after ${timeoutMs}ms").map { LogRedactor.redact(it, knownSecrets) },
            )
        } catch (t: Throwable) {
            val cleanMsg = LogRedactor.redact(t.message ?: t.javaClass.simpleName, knownSecrets)
            McpTestResult(
                success = false,
                status = "Failed",
                error = cleanMsg,
                logs = (logs + "Error: $cleanMsg").map { LogRedactor.redact(it, knownSecrets) },
            )
        } finally {
            runCatching { process?.destroyForcibly() }
        }
    }

    private suspend fun testHttpMcp(
        url: String,
        env: Map<String, String>,
        timeoutMs: Long,
        knownSecrets: List<String>,
    ): McpTestResult {
        val logs = mutableListOf<String>()
        val scopedClient = httpClient.newBuilder()
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()
        return try {
            val res = withTimeoutOrNull(timeoutMs) {
                val initPayload = JSONObject().apply {
                    put("jsonrpc", "2.0")
                    put("id", 1)
                    put("method", "initialize")
                    put(
                        "params",
                        JSONObject().apply {
                            put("protocolVersion", PROTOCOL_VERSION)
                            put("capabilities", JSONObject())
                            put("clientInfo", JSONObject().put("name", "infinity-code").put("version", "1.0"))
                        },
                    )
                }
                val reqBuilder = Request.Builder()
                    .url(url)
                    .header("Accept", "application/json, text/event-stream")
                    .post(initPayload.toString().toRequestBody(JSON_MEDIA))
                env["MCP_AUTH_HEADER"]?.takeIf { it.isNotBlank() }?.let {
                    reqBuilder.header("Authorization", it)
                }
                logs.add("POST initialize -> $url")
                var sessionHeader: String? = null
                scopedClient.newCall(reqBuilder.build()).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    sessionHeader = resp.header("Mcp-Session-Id")
                    if (!resp.isSuccessful) {
                        throw IOException("HTTP ${resp.code}: ${body.take(180).ifBlank { resp.message }}")
                    }
                    logs.add("Initialize HTTP ${resp.code}")
                }

                val toolsPayload = JSONObject().apply {
                    put("jsonrpc", "2.0")
                    put("id", 2)
                    put("method", "tools/list")
                    put("params", JSONObject())
                }
                val toolsReqBuilder = Request.Builder()
                    .url(url)
                    .header("Accept", "application/json, text/event-stream")
                    .post(toolsPayload.toString().toRequestBody(JSON_MEDIA))
                sessionHeader?.let { toolsReqBuilder.header("Mcp-Session-Id", it) }
                env["MCP_AUTH_HEADER"]?.takeIf { it.isNotBlank() }?.let {
                    toolsReqBuilder.header("Authorization", it)
                }
                scopedClient.newCall(toolsReqBuilder.build()).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        throw IOException("tools/list HTTP ${resp.code}: ${body.take(180).ifBlank { resp.message }}")
                    }
                    val tools = parseToolsListResponse(body, knownSecrets)
                    logs.add("Discovered ${tools.size} tool(s)")
                    McpTestResult(
                        success = true,
                        status = "Connected (${tools.size} tools)",
                        tools = tools,
                        logs = logs.map { LogRedactor.redact(it, knownSecrets) },
                    )
                }
            }
            res ?: McpTestResult(
                success = false,
                status = "Timed Out",
                timedOut = true,
                error = "MCP HTTP endpoint did not respond within ${timeoutMs / 1000}s.",
                logs = (logs + "Timed out after ${timeoutMs}ms").map { LogRedactor.redact(it, knownSecrets) },
            )
        } catch (t: Throwable) {
            val isTimeout = t is java.net.SocketTimeoutException
            val clean = LogRedactor.redact(t.message ?: t.javaClass.simpleName, knownSecrets)
            McpTestResult(
                success = false,
                status = if (isTimeout) "Timed Out" else "Failed",
                timedOut = isTimeout,
                error = clean,
                logs = (logs + "Error: $clean").map { LogRedactor.redact(it, knownSecrets) },
            )
        }
    }

    internal fun parseToolsListResponse(raw: String, knownSecrets: List<String> = emptyList()): List<McpToolInfo> {
        // Support both plain JSON-RPC response and SSE `data: {...}` line from Streamable HTTP MCP.
        val jsonText = if (raw.trimStart().startsWith("data:") || raw.contains("\ndata:")) {
            raw.lineSequence()
                .filter { it.startsWith("data:") }
                .map { it.removePrefix("data:").trim() }
                .lastOrNull { it.startsWith("{") }
                ?: raw
        } else {
            raw
        }
        val root = JSONObject(jsonText)
        if (root.has("error") && !root.isNull("error")) {
            throw IOException("MCP tools/list error: ${root.optJSONObject("error")?.optString("message") ?: "unknown"}")
        }
        val resultObj = root.optJSONObject("result") ?: root
        val arr = resultObj.optJSONArray("tools") ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val name = sanitizeUntrustedToolOutput(item.optString("name", "").trim(), knownSecrets)
                val desc = sanitizeUntrustedToolOutput(item.optString("description", "").trim(), knownSecrets)
                if (name.isNotEmpty()) {
                    add(McpToolInfo(name = name, description = desc))
                }
            }
        }
    }
}
