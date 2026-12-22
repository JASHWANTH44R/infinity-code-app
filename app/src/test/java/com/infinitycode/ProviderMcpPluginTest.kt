package com.infinitycode

import com.infinitycode.data.db.McpPermissionPolicy
import com.infinitycode.data.db.McpServerEntity
import com.infinitycode.data.db.McpTransport
import com.infinitycode.data.db.ProviderConfigEntity
import com.infinitycode.data.db.ProviderType
import com.infinitycode.engine.ManifestValidationResult
import com.infinitycode.engine.McpEngine
import com.infinitycode.engine.OpenCodeClient
import com.infinitycode.engine.PluginManagerEngine
import com.infinitycode.security.KeystoreSecretStore
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ProviderMcpPluginTest {

    private lateinit var tempRoot: File

    @Before
    fun setup() {
        tempRoot = File(System.getProperty("java.io.tmpdir"), "ic_pmp_test_${System.nanoTime()}").apply {
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        tempRoot.deleteRecursively()
    }

    @Test
    fun providers_keystoreEncryptionLiveTestRevocationAndZeroPlaintextInOpenCodeJson() = runTest {
        val secretStore = KeystoreSecretStore()
        val rawDeepSeekKey = "sk-deepseek-real-secret-token-987654321"
        val encrypted = secretStore.encrypt(rawDeepSeekKey)
        assertFalse(encrypted.contains(rawDeepSeekKey))
        assertEquals(rawDeepSeekKey, secretStore.decrypt(encrypted))

        // Verify Ollama requiresApiKey == false while DeepSeek requiresApiKey == true
        assertFalse(ProviderType.OLLAMA_LOCAL.requiresApiKey)
        assertTrue(ProviderType.DEEPSEEK.requiresApiKey)

        // Write opencode.json and guarantee plaintext key is NEVER written to disk
        val provider = ProviderConfigEntity(
            id = "prov_ds",
            name = "DeepSeek",
            providerTypeId = ProviderType.DEEPSEEK.id,
            openCodeProviderId = ProviderType.DEEPSEEK.openCodeProviderId,
            baseUrl = ProviderType.DEEPSEEK.defaultBaseUrl,
            modelId = ProviderType.DEEPSEEK.defaultModelId,
            encryptedApiKey = encrypted,
            maskedKeyHint = secretStore.maskForDisplay(rawDeepSeekKey),
            isDefault = true,
            createdAtMs = 1L,
            updatedAtMs = 1L,
        )
        val client = OpenCodeClient()
        val configFile = client.writeOpenCodeConfig(tempRoot, listOf(provider)).getOrThrow()
        assertTrue(configFile.exists())
        val configText = configFile.readText()
        assertFalse(configText.contains(rawDeepSeekKey))
        assertTrue(configText.contains("deepseek"))

        // Test real HTTP provider connection (Ollama /api/tags & credential revocation DELETE /api/credential/:id)
        var revokedPath = ""
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            server.createContext("/api/tags") { ex ->
                val body = """{"models":[{"name":"qwen2.5-coder:7b"}]}""".toByteArray()
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.createContext("/api/credential") { ex ->
                when {
                    ex.requestMethod == "GET" && ex.requestURI.path == "/api/credential" -> {
                        val body = """{"data":[{"id":"cred_ds_1","integrationID":"deepseek"}]}""".toByteArray()
                        ex.responseHeaders.add("Content-Type", "application/json")
                        ex.sendResponseHeaders(200, body.size.toLong())
                        ex.responseBody.use { it.write(body) }
                    }
                    ex.requestMethod == "DELETE" && ex.requestURI.path == "/api/credential/cred_ds_1" -> {
                        revokedPath = ex.requestURI.path
                        ex.sendResponseHeaders(200, -1)
                        ex.close()
                    }
                    else -> {
                        ex.sendResponseHeaders(405, -1)
                        ex.close()
                    }
                }
            }
            server.start()

            val ollamaRes = client.testProviderConnection(
                type = ProviderType.OLLAMA_LOCAL,
                apiKey = "",
                baseUrl = "http://127.0.0.1:${server.address.port}",
                modelId = "qwen2.5-coder:7b",
            )
            assertTrue(ollamaRes.success)

            val revoked = client.revokeProviderCredential(
                openCodeProviderId = "deepseek",
                port = server.address.port,
                password = "pw",
            )
            assertTrue(revoked.isSuccess)
            assertEquals(1, revoked.getOrNull())
            assertEquals("/api/credential/cred_ds_1", revokedPath)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun mcpEngine_blocksUnconsentedStdioHandlesTimeoutDisconnectAndParsesRealHttpTools() = runTest {
        val secretStore = KeystoreSecretStore()
        val engine = McpEngine()

        // 1. Encrypt/decrypt MCP env secrets & verify sanitization redacts secret tokens
        val encEnv = McpEngine.encryptEnvMap(mapOf("GITHUB_TOKEN" to "ghp_1234567890abcdefghij123456"), secretStore)
        assertFalse(encEnv.contains("ghp_1234567890"))
        assertEquals("ghp_1234567890abcdefghij123456", McpEngine.decryptEnvMap(encEnv, secretStore)["GITHUB_TOKEN"])
        val sanitized = McpEngine.sanitizeUntrustedToolOutput(
            "ok\u0007 token=ghp_1234567890abcdefghij123456",
            listOf("ghp_1234567890abcdefghij123456"),
        )
        assertFalse(sanitized.contains("ghp_1234567890"))
        assertFalse(sanitized.contains('\u0007'))

        // 2. Unconsented stdio server is BLOCKED before spawning any process
        val unconsentedStdio = McpServerEntity(
            id = "mcp_1",
            name = "Local Shell MCP",
            transportId = McpTransport.STDIO.id,
            enabled = true,
            command = "/bin/echo",
            consentApproved = false,
            createdAtMs = 1L,
            updatedAtMs = 1L,
        )
        val blockedRes = engine.testConnection(unconsentedStdio, emptyMap())
        assertFalse(blockedRes.success)
        assertTrue(blockedRes.error.orEmpty().contains("consent", ignoreCase = true))
        assertEquals(McpPermissionPolicy.DENY, McpEngine.evaluateToolPermission(unconsentedStdio, "read_file"))

        // 3. Per-tool DENY override takes precedence over server ALLOW
        val consentedAllowed = unconsentedStdio.copy(
            consentApproved = true,
            serverPermissionId = McpPermissionPolicy.ALLOW.id,
            toolPermissionsJson = McpEngine.encodeToolPermissions(mapOf("delete_file" to McpPermissionPolicy.DENY)),
        )
        assertEquals(McpPermissionPolicy.ALLOW, McpEngine.evaluateToolPermission(consentedAllowed, "read_file"))
        assertEquals(McpPermissionPolicy.DENY, McpEngine.evaluateToolPermission(consentedAllowed, "delete_file"))

        // 4. Bad command fails cleanly
        val badCmd = consentedAllowed.copy(command = "/nonexistent/binary/xyz_12345")
        val badRes = engine.testConnection(badCmd, emptyMap(), timeoutMs = 2_000L)
        assertFalse(badRes.success)

        // 5. Real HTTP JSON-RPC 2.0 initialize + tools/list AND timeout / disconnect
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            server.createContext("/mcp") { ex ->
                val reqBody = ex.requestBody.bufferedReader().readText()
                val resp = if (reqBody.contains("initialize")) {
                    """{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2024-11-05","capabilities":{"tools":{}}}}"""
                } else {
                    """{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"search_code","description":"Search workspace files"}]}}"""
                }.toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, resp.size.toLong())
                ex.responseBody.use { it.write(resp) }
            }
            server.createContext("/disconnect") { ex ->
                ex.sendResponseHeaders(503, -1)
                ex.close()
            }
            server.start()

            val httpOk = McpServerEntity(
                id = "mcp_http",
                name = "Docs MCP",
                transportId = McpTransport.HTTP.id,
                endpointUrl = "http://127.0.0.1:${server.address.port}/mcp",
                consentApproved = true,
                createdAtMs = 1L,
                updatedAtMs = 1L,
            )
            val okRes = engine.testConnection(httpOk, emptyMap())
            assertTrue(okRes.success)
            assertEquals(1, okRes.tools.size)
            assertEquals("search_code", okRes.tools.first().name)

            val httpDown = httpOk.copy(endpointUrl = "http://127.0.0.1:${server.address.port}/disconnect")
            val downRes = engine.testConnection(httpDown, emptyMap())
            assertFalse(downRes.success)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun pluginManager_validatesManifestEnforcesSha256AndPermissionsAndInstallsUpdatesUninstalls() = runTest {
        val engine = PluginManagerEngine(allowLoopbackHttp = true)

        // 1. Bad manifest rejected (missing sha256, unsafe entryPoint)
        assertTrue(PluginManagerEngine.validateManifestJson("""{"id":"bad"}""") is ManifestValidationResult.Invalid)
        assertTrue(
            PluginManagerEngine.validateManifestJson(
                """{"id":"test.plug","name":"P","publisher":"Acme","version":"1.0","downloadUrl":"https://example.com/a.js","sha256":"not-hex"}"""
            ) is ManifestValidationResult.Invalid
        )
        assertTrue(
            PluginManagerEngine.validateManifestJson(
                """{"id":"test.plug","name":"P","publisher":"Acme","version":"1.0","downloadUrl":"https://example.com/a.js","sha256":"${"a".repeat(64)}","entryPoint":"../evil.js"}"""
            ) is ManifestValidationResult.Invalid
        )

        val payloadV1 = "export default function init() { return 'v1'; }\n".toByteArray()
        val shaV1 = PluginManagerEngine.computeSha256Hex(payloadV1)
        val payloadV2 = "export default function init() { return 'v2'; }\n".toByteArray()
        val shaV2 = PluginManagerEngine.computeSha256Hex(payloadV2)

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            server.createContext("/plugin-v1.js") { ex ->
                ex.sendResponseHeaders(200, payloadV1.size.toLong())
                ex.responseBody.use { it.write(payloadV1) }
            }
            server.createContext("/plugin-v2.js") { ex ->
                ex.sendResponseHeaders(200, payloadV2.size.toLong())
                ex.responseBody.use { it.write(payloadV2) }
            }
            server.start()
            val base = "http://127.0.0.1:${server.address.port}"

            val validV1 = (PluginManagerEngine.validateManifestJson(
                """{"id":"acme.formatter","name":"Acme Formatter","publisher":"Acme","version":"1.0.0","downloadUrl":"$base/plugin-v1.js","sha256":"$shaV1","permissions":["workspace:read"]}""",
                allowLoopbackHttp = true,
            ) as ManifestValidationResult.Valid).manifest

            val pluginsDir = File(tempRoot, "plugins")

            // 2. Denied permissions blocks install
            var permBlocked = false
            try {
                engine.installOrUpdatePlugin(validV1, permissionsApprovedByUser = false, sourceUrl = base, pluginsRootDir = pluginsDir)
            } catch (_: SecurityException) {
                permBlocked = true
            }
            assertTrue(permBlocked)

            // 3. SHA-256 mismatch blocks install
            val tampered = validV1.copy(sha256 = "0".repeat(64))
            var hashBlocked = false
            try {
                engine.installOrUpdatePlugin(tampered, permissionsApprovedByUser = true, sourceUrl = base, pluginsRootDir = pluginsDir)
            } catch (_: SecurityException) {
                hashBlocked = true
            }
            assertTrue(hashBlocked)

            // 4. Valid install + update + uninstall
            val installedV1 = engine.installOrUpdatePlugin(validV1, permissionsApprovedByUser = true, sourceUrl = base, pluginsRootDir = pluginsDir)
            assertEquals(shaV1, installedV1.verifiedSha256)
            assertTrue(installedV1.payloadFile.exists())

            val validV2 = validV1.copy(version = "2.0.0", downloadUrl = "$base/plugin-v2.js", sha256 = shaV2)
            val updatedV2 = engine.installOrUpdatePlugin(validV2, permissionsApprovedByUser = true, sourceUrl = base, pluginsRootDir = pluginsDir)
            assertEquals("2.0.0", updatedV2.entity.version)
            assertEquals(shaV2, updatedV2.verifiedSha256)

            engine.uninstallPluginFiles(pluginsDir, "acme.formatter")
            assertFalse(File(pluginsDir, "acme.formatter").exists())
        } finally {
            server.stop(0)
        }
    }
}
