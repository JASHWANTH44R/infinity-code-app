package com.infinitycode

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.infinitycode.data.ModelCatalogRepository
import com.infinitycode.data.ModelCatalogRepository.Companion.toEntity
import com.infinitycode.data.db.InfinityDatabase
import com.infinitycode.data.db.ProjectModelOverrideEntity
import com.infinitycode.data.db.ProviderConfigEntity
import com.infinitycode.data.db.ProviderType
import com.infinitycode.engine.LinuxEnvironmentManager
import com.infinitycode.engine.ModelValidationResult
import com.infinitycode.engine.OpenCodeAttachment
import com.infinitycode.engine.OpenCodeClient
import com.infinitycode.engine.OpenCodeManagerEngine
import com.infinitycode.engine.OpenCodeStreamEvent
import com.infinitycode.engine.RecoveryDecision
import com.infinitycode.model.LinuxDistro
import com.infinitycode.model.OpenCodeLifecyclePhase
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OpenCodeAutoStartAndModelsTest {

    private lateinit var db: InfinityDatabase
    private lateinit var tempRoot: File

    @Before
    fun setup() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            InfinityDatabase::class.java,
        ).allowMainThreadQueries().build()
        tempRoot = File(System.getProperty("java.io.tmpdir"), "ic_autostart_test_${System.nanoTime()}").apply {
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        db.close()
        tempRoot.deleteRecursively()
    }

    @Test
    fun duplicateServerPrevention_adoptsSurvivingDaemonInsteadOfSpawningSecond() {
        assertEquals(
            RecoveryDecision.ADOPT_EXISTING_DAEMON,
            LinuxEnvironmentManager.decideProcessDeathRecovery(
                desiredRunning = true,
                linuxInstalled = true,
                openCodeInstalled = true,
                loopbackDaemonHealthy = true,
            ),
        )
        assertEquals(
            RecoveryDecision.RESTART_DESIRED_DAEMON,
            LinuxEnvironmentManager.decideProcessDeathRecovery(
                desiredRunning = true,
                linuxInstalled = true,
                openCodeInstalled = true,
                loopbackDaemonHealthy = false,
            ),
        )
    }

    @Test
    fun watchdogRecovery_retriesWithExactBackoffAndRecoversOrFailsCleanly() = runTest {
        val observedDelays = mutableListOf<Long>()
        val recovered = OpenCodeManagerEngine.runWatchdogRecovery(
            backoffDelaysMs = OpenCodeManagerEngine.DEFAULT_WATCHDOG_BACKOFF_MS,
            delayFn = { ms -> observedDelays.add(ms) },
            restartAndProbe = { attempt ->
                if (attempt == 2) true to null else false to "Port not ready on attempt $attempt"
            },
        )
        assertTrue(recovered.recovered)
        assertEquals(2, recovered.attemptsUsed)
        assertEquals(listOf(2_000L, 5_000L), observedDelays)

        val exhaustedDelays = mutableListOf<Long>()
        val failed = OpenCodeManagerEngine.runWatchdogRecovery(
            backoffDelaysMs = OpenCodeManagerEngine.DEFAULT_WATCHDOG_BACKOFF_MS,
            delayFn = { ms -> exhaustedDelays.add(ms) },
            restartAndProbe = { attempt -> false to "Crash loop #$attempt" },
        )
        assertFalse(failed.recovered)
        assertEquals(3, failed.attemptsUsed)
        assertEquals(listOf(2_000L, 5_000L, 10_000L), exhaustedDelays)
        assertTrue(failed.lastError.orEmpty().contains("Crash loop #3"))
    }

    @Test
    fun openCodeRepairAndReinstallWipe_preservesLinuxRootfsAndWorkspaceProjects() {
        val rootfs = File(tempRoot, LinuxDistro.UBUNTU_24_04.rootfsDirName).apply { mkdirs() }
        val bin = File(rootfs, "root/.opencode/bin/opencode").apply {
            parentFile?.mkdirs()
            writeText("#!/bin/sh\necho opencode\n")
            setExecutable(false, false)
        }
        val workspaceFile = File(rootfs, "root/workspace/my-app/main.kt").apply {
            parentFile?.mkdirs()
            writeText("fun main() = println(\"hello\")")
        }
        val etcRelease = File(rootfs, "etc/os-release").apply {
            parentFile?.mkdirs()
            writeText("PRETTY_NAME=\"Ubuntu 24.04.5 LTS\"\n")
        }

        val repair = OpenCodeManagerEngine.repairOpenCodeFilesystemOnly(tempRoot, LinuxDistro.UBUNTU_24_04)
        assertTrue(repair.preservedLinuxRootfs)
        assertEquals(1, repair.preservedWorkspaceFiles)
        assertTrue(bin.canExecute())
        assertTrue(workspaceFile.exists())
        assertTrue(etcRelease.exists())
        assertTrue(File(rootfs, "root/.bashrc").readText().contains(".opencode/bin"))

        // Reinstall wipe deletes OpenCode binary only, keeping Linux and /root/workspace intact.
        OpenCodeManagerEngine.wipeOpenCodeBinaryOnly(tempRoot, LinuxDistro.UBUNTU_24_04)
        assertFalse(bin.exists())
        assertTrue(workspaceFile.exists())
        assertTrue(etcRelease.exists())
    }

    @Test
    fun liveOpenCodeCatalog_parsesFreeModelsFromRealMetadataCachesInRoomAndAutoSelectsFreeDefault() = runTest {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            val payload = """
                {
                  "all": [
                    {
                      "id": "opencode",
                      "name": "OpenCode Zen",
                      "models": {
                        "big-pickle": {
                          "id": "big-pickle",
                          "name": "Big Pickle",
                          "cost": { "input": 0, "output": 0 },
                          "limit": { "context": 128000, "output": 8192 },
                          "reasoning": true,
                          "tool_call": true
                        },
                        "retired-free": {
                          "id": "retired-free",
                          "name": "Old Free",
                          "cost": { "input": 0, "output": 0 },
                          "status": "deprecated"
                        }
                      }
                    },
                    {
                      "id": "openai",
                      "name": "OpenAI",
                      "models": {
                        "gpt-4.1": {
                          "id": "gpt-4.1",
                          "name": "GPT-4.1",
                          "cost": { "input": 2.0, "output": 8.0 },
                          "limit": { "context": 1000000, "output": 32768 }
                        },
                        "mystery-model": {
                          "id": "mystery-model",
                          "name": "Mystery Model"
                        }
                      }
                    }
                  ],
                  "connected": ["opencode"]
                }
            """.trimIndent()

            // Return 404 on /api/provider to also exercise real fallback to /provider!
            server.createContext("/api/provider") { ex ->
                ex.sendResponseHeaders(404, -1)
                ex.close()
            }
            server.createContext("/provider") { ex ->
                val bytes = payload.toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            server.start()

            val client = OpenCodeClient()
            val repo = ModelCatalogRepository(db.modelCatalogDao(), client)
            val result = repo.refreshFromOpenCode(port = server.address.port, password = "secret")

            assertTrue(result.success)
            assertEquals("/provider", result.endpoint)
            assertEquals(4, result.models.size)

            val freeModel = result.models.first { it.modelId == "big-pickle" }
            val paidModel = result.models.first { it.modelId == "gpt-4.1" }
            val unknownCostModel = result.models.first { it.modelId == "mystery-model" }

            // Strictly from OpenCode metadata: never guess Free on paid or unknown-cost models!
            assertTrue(freeModel.isFree)
            assertEquals(128000, freeModel.contextWindow)
            assertFalse(paidModel.isFree)
            assertFalse(unknownCostModel.isFree)
            assertNull(unknownCostModel.contextWindow)

            // Cached in Room & first-run auto-selection skips deprecated free model
            val cached = repo.getCachedModels()
            assertEquals(4, cached.size)
            val autoPick = ModelCatalogRepository.pickFirstRunFreeDefault(cached)
            assertNotNull(autoPick)
            assertEquals("opencode", autoPick?.providerId)
            assertEquals("big-pickle", autoPick?.modelId)

            // Per-project override precedence check
            repo.setProjectOverride("proj_1", "openai", "gpt-4.1", "OpenAI · GPT-4.1")
            val override = repo.getProjectOverride("proj_1")
            val resolvedForProject = ModelCatalogRepository.resolveEffectiveModelTarget(
                chatCatalogProviderId = null,
                chatCatalogModelId = null,
                chatSavedProviderId = null,
                projectOverride = override,
                defaultCatalogProviderId = "opencode",
                defaultCatalogModelId = "big-pickle",
                savedProviders = emptyList(),
                catalogModels = cached,
            )
            assertEquals("openai", resolvedForProject?.openCodeProviderId)
            assertEquals("gpt-4.1", resolvedForProject?.modelId)
            assertEquals("project", resolvedForProject?.source)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun validateModel_handlesRetiredUnauthorizedAndNotFoundModelsHonestErrors() = runTest {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            server.createContext("/models") { ex ->
                val auth = ex.requestHeaders.getFirst("Authorization").orEmpty()
                if (auth == "Bearer bad-key") {
                    ex.sendResponseHeaders(401, -1)
                    ex.close()
                } else {
                    val body = """{"data":[{"id":"gpt-4o"},{"id":"gpt-4.1"}]}""".toByteArray()
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
            }
            server.start()
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val client = OpenCodeClient()

            // 1. Unauthorized key
            val unauth = client.validateModel(
                providerType = ProviderType.CUSTOM_OPENAI_COMPATIBLE,
                openCodeProviderId = "custom",
                modelId = "gpt-4.1",
                apiKey = "bad-key",
                baseUrl = baseUrl,
                catalogModels = emptyList(),
            )
            assertTrue(unauth is ModelValidationResult.Unauthorized)

            // 2. Non-existent model ID
            val missing = client.validateModel(
                providerType = ProviderType.CUSTOM_OPENAI_COMPATIBLE,
                openCodeProviderId = "custom",
                modelId = "nonexistent-model-xyz",
                apiKey = "good-key",
                baseUrl = baseUrl,
                catalogModels = emptyList(),
            )
            assertTrue(missing is ModelValidationResult.NotFound)

            // 3. Retired model from OpenCode metadata
            val retiredCatalog = client.parseProviderCatalogJson(
                """{"all":[{"id":"opencode","name":"OpenCode","models":{"old-v1":{"id":"old-v1","name":"Old","status":"retired"}}}],"connected":["opencode"]}""",
                "/api/provider",
                200,
            ).models
            val retired = client.validateModel(
                providerType = null,
                openCodeProviderId = "opencode",
                modelId = "old-v1",
                apiKey = "",
                baseUrl = "",
                catalogModels = retiredCatalog,
            )
            assertTrue(retired is ModelValidationResult.RetiredOrDeprecated)

            // 4. Valid live model
            val valid = client.validateModel(
                providerType = ProviderType.CUSTOM_OPENAI_COMPATIBLE,
                openCodeProviderId = "custom",
                modelId = "gpt-4.1",
                apiKey = "good-key",
                baseUrl = baseUrl,
                catalogModels = emptyList(),
            )
            assertTrue(valid is ModelValidationResult.Valid)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun emptyCatalogReason_alwaysExplainsRealStateHonestly() {
        assertTrue(
            ModelCatalogRepository.emptyCatalogReason(
                isOnline = false,
                lifecyclePhase = OpenCodeLifecyclePhase.READY,
                isServerAlive = true,
                lastCatalogError = null,
                isRefreshing = false,
            ).contains("offline", ignoreCase = true)
        )
        assertTrue(
            ModelCatalogRepository.emptyCatalogReason(
                isOnline = true,
                lifecyclePhase = OpenCodeLifecyclePhase.STARTING,
                isServerAlive = false,
                lastCatalogError = null,
                isRefreshing = false,
            ).contains("starting", ignoreCase = true)
        )
    }

    @Test
    fun streamPrompt_serializesAttachmentsWithDataUriAndName() = runTest {
        val capturedPayload = AtomicReference<String>("")
        val promptReceived = CountDownLatch(1)
        val serverExecutor = Executors.newCachedThreadPool()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.executor = serverExecutor
        try {
            server.createContext("/api/event") { ex ->
                ex.responseHeaders.add("Content-Type", "text/event-stream")
                ex.sendResponseHeaders(200, 0)
                ex.responseBody.use { out ->
                    out.write("data: {\"type\":\"server.connected\",\"data\":{}}\n\n".toByteArray())
                    out.flush()
                    // Don't report execution completion until the prompt request is observed.
                    // Otherwise a slow CI worker can close the flow before promptJob posts it.
                    promptReceived.await(5, TimeUnit.SECONDS)
                    out.write("data: {\"type\":\"session.text.delta\",\"data\":{\"sessionID\":\"sess_1\",\"delta\":\"That is a circuit board.\",\"assistantMessageID\":\"msg_1\",\"ordinal\":0}}\n\n".toByteArray())
                    out.flush()
                    out.write("data: {\"type\":\"session.execution.succeeded\",\"data\":{\"sessionID\":\"sess_1\"}}\n\n".toByteArray())
                    out.flush()
                }
            }
            server.createContext("/api/session/sess_1/prompt") { ex ->
                val body = ex.requestBody.bufferedReader().readText()
                capturedPayload.set(body)
                promptReceived.countDown()
                val obj = JSONObject(body)
                val files = obj.optJSONArray("files")
                val first = files?.optJSONObject(0)
                if (first == null || !first.has("uri") || first.optString("uri").isBlank()) {
                    val err = """{"error":{"message":"Missing key at [\"files\"][0][\"uri\"]"}}""".toByteArray()
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(400, err.size.toLong())
                    ex.responseBody.use { it.write(err) }
                } else {
                    val ok = """{"ok":true}""".toByteArray()
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, ok.size.toLong())
                    ex.responseBody.use { it.write(ok) }
                }
            }
            server.start()

            val client = OpenCodeClient()
            val events = client.streamPrompt(
                sessionId = "sess_1",
                promptText = "What is this",
                attachments = listOf(
                    OpenCodeAttachment(
                        name = "capture_1796735584564.jpg",
                        mimeType = "image/jpeg",
                        bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()),
                    )
                ),
                port = server.address.port,
                password = "pw",
            ).toList()

            assertTrue("Prompt endpoint should receive the request before stream completion", promptReceived.await(0, TimeUnit.MILLISECONDS))
            val sent = JSONObject(capturedPayload.get())
            val sentFiles = sent.getJSONArray("files")
            assertEquals(1, sentFiles.length())
            val firstFile = sentFiles.getJSONObject(0)
            assertTrue(firstFile.getString("uri").startsWith("data:image/jpeg;base64,"))
            assertEquals("capture_1796735584564.jpg", firstFile.getString("name"))
            assertFalse(firstFile.has("data"))
            assertFalse(firstFile.has("source"))
            assertTrue(events.any { it is OpenCodeStreamEvent.Completed })
            assertFalse(events.any { it is OpenCodeStreamEvent.Failed })
        } finally {
            server.stop(0)
            serverExecutor.shutdownNow()
        }
    }

    @Test
    fun parseProviderCatalogJson_unwrapsLocationDataWrapperAcrossObjectAndArrayShapes() = runTest {
        val client = OpenCodeClient()

        // Shape 1: { location, data: { models: { ... } } } where models is a map instead of an array
        val nestedModelMap = """
            {
              "location": "/root",
              "data": {
                "models": {
                  "opencode/big-pickle": {
                    "id": "opencode/big-pickle",
                    "name": "Big Pickle",
                    "cost": { "text": { "input": { "price": 0 }, "output": { "price": 0 } } }
                  }
                }
              }
            }
        """.trimIndent()
        val parsedMap = client.parseProviderCatalogJson(nestedModelMap, "/api/model", 200)
        assertTrue(parsedMap.success)
        assertEquals(1, parsedMap.models.size)
        assertEquals("opencode", parsedMap.models.first().providerId)
        assertEquals("big-pickle", parsedMap.models.first().modelId)
        assertTrue(parsedMap.models.first().isFree)

        // Shape 2: { location, data: { providers: [...provider metadata...], models: [...flat models...] } }
        val splitProvidersAndModels = """
            {
              "location": "/root",
              "data": {
                "providers": [{ "id": "openrouter", "name": "OpenRouter", "connected": true }],
                "models": [{ "id": "openrouter/anthropic/claude-sonnet-4", "name": "Claude Sonnet 4", "providerID": "openrouter" }]
              }
            }
        """.trimIndent()
        val parsedSplit = client.parseProviderCatalogJson(splitProvidersAndModels, "/api/provider", 200)
        assertTrue(parsedSplit.success)
        assertEquals(1, parsedSplit.models.size)
        assertEquals("openrouter", parsedSplit.models.first().providerId)
        assertEquals("anthropic/claude-sonnet-4", parsedSplit.models.first().modelId)

        // Shape 3: { location, data: { "<providerId>": { "<modelId>": { ... } } } } (2-level provider->model map)
        val twoLevelMap = """
            {
              "location": "/root",
              "data": {
                "opencode": {
                  "zen-mini": {
                    "id": "zen-mini",
                    "name": "Zen Mini",
                    "free": true
                  }
                }
              }
            }
        """.trimIndent()
        val parsedTwoLevel = client.parseProviderCatalogJson(twoLevelMap, "/api/provider", 200)
        assertTrue(parsedTwoLevel.success)
        assertEquals(1, parsedTwoLevel.models.size)
        assertEquals("zen-mini", parsedTwoLevel.models.first().modelId)
        assertTrue(parsedTwoLevel.models.first().isFree)

        // Shape 4: Location-scoped empty 200 response recovers cleanly when ?directory=%2Froot returns models
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            server.createContext("/api/model") { ex ->
                val query = ex.requestURI.rawQuery.orEmpty()
                val body = if (query.contains("directory=")) {
                    """{"location":"/root","data":[{"id":"opencode/big-pickle","name":"Big Pickle","free":true}]}"""
                } else {
                    """{"location":"/root","data":[]}"""
                }.toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.createContext("/api/provider") { ex ->
                val body = """{"location":"/root","data":[]}""".toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.createContext("/provider") { ex ->
                val body = "<html></html>".toByteArray()
                ex.responseHeaders.add("Content-Type", "text/html")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.createContext("/config/providers") { ex ->
                val body = "<html></html>".toByteArray()
                ex.responseHeaders.add("Content-Type", "text/html")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.start()

            val fallbackRes = client.fetchModelCatalog(port = server.address.port, password = "pw")
            assertTrue("Must recover using ?directory=/root fallback", fallbackRes.success)
            assertEquals("big-pickle", fallbackRes.models.first().modelId)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun fallbackCatalog_loadsFromRootfsCacheAndModelsDevWhenLoopbackReturnsEmpty200() = runTest {
        val client = OpenCodeClient()

        // 1. Rootfs OpenCode disk cache recovers cleanly when loopback returns 200 {data:[]}
        val rootfsDir = File(tempRoot, "ubuntu-rootfs")
        val cacheFile = File(rootfsDir, "root/.cache/opencode/models.json").apply {
            parentFile?.mkdirs()
            writeText(
                """
                {
                  "opencode": {
                    "id": "opencode",
                    "name": "OpenCode Zen",
                    "models": {
                      "big-pickle": {
                        "id": "big-pickle",
                        "name": "Big Pickle",
                        "cost": { "input": 0, "output": 0 },
                        "limit": { "context": 200000, "output": 16384 }
                      }
                    }
                  }
                }
                """.trimIndent()
            )
        }
        assertTrue(cacheFile.exists())

        val emptyServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            listOf("/api/model", "/api/provider", "/provider").forEach { path ->
                emptyServer.createContext(path) { ex ->
                    val body = """{"location":"/root","data":[]}""".toByteArray()
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
            }
            emptyServer.createContext("/config/providers") { ex ->
                ex.sendResponseHeaders(200, 0)
                ex.close()
            }
            emptyServer.createContext("/models.dev.json") { ex ->
                val body = """
                    {
                      "opencode": {
                        "id": "opencode",
                        "name": "OpenCode Zen",
                        "models": {
                          "zen-remote-free": {
                            "id": "zen-remote-free",
                            "name": "Zen Remote Free",
                            "cost": { "input": 0, "output": 0 },
                            "limit": { "context": 128000, "output": 8192 }
                          }
                        }
                      }
                    }
                """.trimIndent().toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            emptyServer.start()

            val repo = ModelCatalogRepository(db.modelCatalogDao(), client)
            val fromDisk = repo.refreshFromOpenCode(
                port = emptyServer.address.port,
                password = "pw",
                rootfsDir = rootfsDir,
            )
            assertTrue("Must recover from OpenCode disk cache when loopback returns empty 200", fromDisk.success)
            assertEquals("big-pickle", fromDisk.models.first().modelId)
            assertTrue(fromDisk.models.first().isFree)
            assertEquals(1, repo.getCachedModels().size)

            // 2. When no rootfs cache exists, models.dev feed parses cleanly
            val fromModelsDev = client.fetchFallbackModelCatalog(
                rootfsDir = null,
                modelsDevUrl = "http://127.0.0.1:${emptyServer.address.port}/models.dev.json",
            )
            assertTrue(fromModelsDev.success)
            assertEquals("zen-remote-free", fromModelsDev.models.first().modelId)
            assertTrue(fromModelsDev.models.first().isFree)
            assertTrue(fromModelsDev.models.first().isConnected)
        } finally {
            emptyServer.stop(0)
        }
    }

}
