package com.infinitycode

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.data.ModelCatalogRepository
import com.infinitycode.data.ProviderInput
import com.infinitycode.data.ProviderRepository
import com.infinitycode.data.db.InfinityDatabase
import com.infinitycode.data.db.ProviderConfigEntity
import com.infinitycode.data.db.ProviderType
import com.infinitycode.engine.ChecksumMismatchException
import com.infinitycode.engine.OpenCodeClient
import com.infinitycode.engine.OpenCodeReleaseVerifier
import com.infinitycode.security.KeystoreSecretStore
import com.infinitycode.security.LogRedactor
import com.infinitycode.security.ProviderUrlValidator
import com.infinitycode.security.SecretStore
import com.infinitycode.service.EnvironmentCoordinator
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.util.Base64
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
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FixPack1Test {

    private lateinit var context: Context
    private lateinit var db: InfinityDatabase
    private lateinit var tempRoot: File

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, InfinityDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        tempRoot = File(System.getProperty("java.io.tmpdir"), "ic_fixpack1_${System.nanoTime()}").apply {
            mkdirs()
        }
        LogRedactor.clearRuntimeSecrets()
    }

    @After
    fun tearDown() {
        db.close()
        tempRoot.deleteRecursively()
        LogRedactor.clearRuntimeSecrets()
    }

    // -------------------------------------------------------------------------
    // ITEM 2: MODELS SHOW AS 0
    // -------------------------------------------------------------------------

    @Test
    fun item2_catalogZeroModelsCountsAsFailureFallsThroughAndParsesV2AndV1Shapes() = runTest {
        val client = OpenCodeClient()

        // 1. Direct parser check: HTTP 200 with 0 models MUST return success=false + top-level keys
        val emptyParse = client.parseProviderCatalogJson(
            rawJson = """{"data":[],"meta":{"count":0}}""",
            endpoint = "/api/model",
            httpCode = 200,
        )
        assertFalse("0 parsed models must count as endpoint failure", emptyParse.success)
        assertTrue(emptyParse.models.isEmpty())
        assertTrue(emptyParse.error.orEmpty().contains("200"))
        assertTrue(emptyParse.error.orEmpty().contains("data"))

        // 2. Real OpenCode v2 flat model array shape on /api/model
        val v2ModelPayload = """
            {
              "data": [
                {
                  "id": "big-pickle",
                  "name": "Big Pickle",
                  "providerID": "opencode",
                  "providerName": "OpenCode Zen",
                  "pricing": { "input": 0, "output": 0 },
                  "context_window": 128000,
                  "max_output_tokens": 8192,
                  "reasoning": true,
                  "tool_call": true
                },
                {
                  "id": "gpt-4.1",
                  "name": "GPT-4.1",
                  "provider": "openai",
                  "cost": { "input": 2.0, "output": 8.0 },
                  "limit": { "context": 1000000, "output": 32768 }
                }
              ]
            }
        """.trimIndent()
        val parsedV2 = client.parseProviderCatalogJson(v2ModelPayload, "/api/model", 200)
        assertTrue(parsedV2.success)
        assertEquals(2, parsedV2.models.size)
        val freeV2 = parsedV2.models.first { it.modelId == "big-pickle" }
        assertTrue(freeV2.isFree)
        assertEquals("opencode", freeV2.providerId)
        assertEquals(128000, freeV2.contextWindow)
        assertFalse(parsedV2.models.first { it.modelId == "gpt-4.1" }.isFree)

        // 3. Live loopback fallback: /api/model returns HTTP 200 empty {"data":[]},
        //    /api/provider returns HTTP 200 empty {"providers":[]},
        //    /provider returns real OpenCode provider map -> fetchModelCatalog falls through & succeeds!
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            server.createContext("/api/model") { ex ->
                val body = """{"data":[]}""".toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.createContext("/api/provider") { ex ->
                val body = """{"providers":[]}""".toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.createContext("/provider") { ex ->
                val body = """
                    {
                      "all": [
                        {
                          "id": "opencode",
                          "name": "OpenCode",
                          "models": {
                            "zen-free": {
                              "id": "zen-free",
                              "name": "Zen Free",
                              "cost": { "input": 0, "output": 0 },
                              "limit": { "context": 65536, "output": 4096 }
                            }
                          }
                        }
                      ],
                      "connected": ["opencode"]
                    }
                """.trimIndent().toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.start()

            val result = client.fetchModelCatalog(port = server.address.port, password = "super-secret-password-999")
            assertTrue("Must fall through empty 200 endpoints to /provider", result.success)
            assertEquals("/provider", result.endpoint)
            assertEquals(1, result.models.size)
            assertEquals("zen-free", result.models.first().modelId)
            assertEquals(3, result.diagnostics.size)
            assertTrue(result.rawCaptureSummary.contains("/api/model"))
            assertTrue(result.rawCaptureSummary.contains("/provider"))
            assertFalse(result.rawCaptureSummary.contains("super-secret-password-999"))
            assertTrue(EnvironmentCoordinator.sessionState.value.lastCatalogCapture.contains("/provider"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun item2_catalogAllEndpointsFailReturnsPerEndpointStatusTopLevelKeysAndRedactedCapture() = runTest {
        val secretApiKey = "sk-proj-abc12345678901234567890"
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            server.createContext("/api/model") { ex ->
                val body = """{"items":[],"apiKey":"$secretApiKey"}""".toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.createContext("/api/provider") { ex ->
                val body = """{"error":"not_found"}""".toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(404, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.createContext("/provider") { ex ->
                val body = """{"providers":{},"connected":[]}""".toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.createContext("/config/providers") { ex ->
                val body = """{"serverError":true}""".toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(500, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.start()

            val client = OpenCodeClient()
            val result = client.fetchModelCatalog(port = server.address.port, password = "pw")
            assertFalse(result.success)
            assertEquals(4, result.diagnostics.size)
            val err = result.error.orEmpty()
            assertTrue(err.contains("/api/model (HTTP 200"))
            assertTrue(err.contains("items"))
            assertTrue(err.contains("/api/provider (HTTP 404"))
            assertTrue(err.contains("/provider (HTTP 200"))
            assertTrue(err.contains("providers"))
            assertTrue(err.contains("/config/providers (HTTP 500"))
            assertTrue(err.contains("serverError"))
            // Secrets MUST be redacted in both error and raw capture view
            assertFalse(err.contains(secretApiKey))
            assertFalse(result.rawCaptureSummary.contains(secretApiKey))
        } finally {
            server.stop(0)
        }
    }

    // -------------------------------------------------------------------------
    // ITEM 3: DUPLICATE PROVIDERS + MIGRATION 3->4 + opencode.json
    // -------------------------------------------------------------------------

    @Test
    fun item3_saveProviderDeduplicatesBuiltInAndCustomEditAndDeleteWorkCleanly() = runTest {
        val secretStore = KeystoreSecretStore()
        val repo = ProviderRepository(db.providerDao(), secretStore)

        // 1. Save OpenAI twice without passing id -> must update existing row, NOT create 2 rows
        val firstOpenAi = repo.saveProvider(
            ProviderInput(
                id = null,
                name = "OpenAI",
                type = ProviderType.OPENAI,
                apiKey = "sk-old-openai-key-1111111111111111",
                baseUrl = ProviderType.OPENAI.defaultBaseUrl,
                modelId = "gpt-4o",
                isDefault = true,
            )
        )
        val secondOpenAi = repo.saveProvider(
            ProviderInput(
                id = null,
                name = "OpenAI Work",
                type = ProviderType.OPENAI,
                apiKey = "sk-new-openai-key-2222222222222222",
                baseUrl = ProviderType.OPENAI.defaultBaseUrl,
                modelId = "gpt-4.1",
                isDefault = false,
            )
        )
        assertEquals(firstOpenAi.id, secondOpenAi.id)
        assertEquals(1, repo.getAll().size)
        assertEquals("gpt-4.1", repo.getAll().first().modelId)
        assertEquals("sk-new-openai-key-2222222222222222", repo.decryptApiKey(repo.getAll().first()))
        assertTrue("Default flag preserved when sole provider", repo.getAll().first().isDefault)

        // 2. Save custom provider twice: first by same name, then by same base URL -> still 1 custom row
        val custom1 = repo.saveProvider(
            ProviderInput(
                id = null,
                name = "My vLLM",
                type = ProviderType.CUSTOM_OPENAI_COMPATIBLE,
                apiKey = "sk-custom-v1-1111111111111111",
                baseUrl = "https://vllm.example.com/v1",
                modelId = "llama-3.1",
                isDefault = false,
            )
        )
        val custom2SameName = repo.saveProvider(
            ProviderInput(
                id = null,
                name = "  my vllm  ",
                type = ProviderType.CUSTOM_OPENAI_COMPATIBLE,
                apiKey = "", // Blank keeps existing key
                baseUrl = "https://vllm.example.com/v1/",
                modelId = "llama-3.3",
                isDefault = false,
            )
        )
        val custom3SameUrl = repo.saveProvider(
            ProviderInput(
                id = null,
                name = "Renamed vLLM",
                type = ProviderType.CUSTOM_OPENAI_COMPATIBLE,
                apiKey = "sk-custom-v3-3333333333333333",
                baseUrl = "https://vllm.example.com/v1",
                modelId = "qwen-2.5",
                isDefault = true,
            )
        )
        assertEquals(custom1.id, custom2SameName.id)
        assertEquals(custom1.id, custom3SameUrl.id)
        assertEquals(2, repo.getAll().size)
        assertEquals("qwen-2.5", repo.getById(custom1.id)?.modelId)
        assertEquals("sk-custom-v3-3333333333333333", repo.decryptApiKey(repo.getById(custom1.id)!!))

        // 3. Explicit edit by id updates cleanly
        val edited = repo.saveProvider(
            ProviderInput(
                id = custom1.id,
                name = "Edited vLLM",
                type = ProviderType.CUSTOM_OPENAI_COMPATIBLE,
                apiKey = "",
                baseUrl = "https://vllm.example.com/v1",
                modelId = "qwen-3",
                isDefault = true,
            )
        )
        assertEquals(custom1.id, edited.id)
        assertEquals("Edited vLLM", edited.name)
        assertEquals("qwen-3", edited.modelId)

        // 4. Delete custom provider promotes remaining OpenAI back to default
        repo.deleteProvider(custom1.id)
        val remaining = repo.getAll()
        assertEquals(1, remaining.size)
        assertEquals(firstOpenAi.id, remaining.first().id)
        assertTrue(remaining.first().isDefault)
    }

    @Test
    fun item3_migration3To4MergesDuplicatesKeepingNewestKeyAndDefaultFlag() {
        val dbFile = File(tempRoot, "migration_3_4_test.db")
        // Build a real SQLite DB with exact v3 `providers` schema and seed duplicates
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbFile.absolutePath)
            .callback(object : SupportSQLiteOpenHelper.Callback(3) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `providers` (
                            `id` TEXT NOT NULL,
                            `name` TEXT NOT NULL,
                            `providerTypeId` TEXT NOT NULL,
                            `openCodeProviderId` TEXT NOT NULL,
                            `encryptedApiKey` TEXT NOT NULL,
                            `maskedKeyHint` TEXT NOT NULL,
                            `baseUrl` TEXT NOT NULL,
                            `modelId` TEXT NOT NULL,
                            `isDefault` INTEGER NOT NULL,
                            `lastTestSummary` TEXT NOT NULL,
                            `lastTestedAtMs` INTEGER NOT NULL,
                            `createdAtMs` INTEGER NOT NULL,
                            `updatedAtMs` INTEGER NOT NULL,
                            PRIMARY KEY(`id`)
                        )
                        """.trimIndent()
                    )
                    // Older OpenAI row has isDefault=1, older key
                    db.execSQL(
                        """
                        INSERT INTO providers VALUES (
                            'prov_openai_old','OpenAI','openai','openai','enc_old_key','sk-o...old',
                            'https://api.openai.com/v1','gpt-4o',1,'',0,1000,1000
                        )
                        """.trimIndent()
                    )
                    // Newer OpenAI row has isDefault=0, NEWEST key
                    db.execSQL(
                        """
                        INSERT INTO providers VALUES (
                            'prov_openai_new','OpenAI New','openai','openai','enc_newest_key','sk-n...new',
                            'https://api.openai.com/v1','gpt-4.1',0,'',0,2000,5000
                        )
                        """.trimIndent()
                    )
                    // Duplicate custom providers sharing same baseUrl (different trailing slash/case)
                    db.execSQL(
                        """
                        INSERT INTO providers VALUES (
                            'prov_custom_1','Local Gateway','custom','custom-local-gateway','enc_c1','sk-1',
                            'https://gw.example.com/v1/','m1',0,'',0,1000,1500
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        INSERT INTO providers VALUES (
                            'prov_custom_2','Local Gateway 2','custom','custom-local-gateway-2','enc_c2','sk-2',
                            'https://gw.example.com/v1','m2',0,'',0,2000,4000
                        )
                        """.trimIndent()
                    )
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()

        val helper = FrameworkSQLiteOpenHelperFactory().create(config)
        val sqliteDb = helper.writableDatabase
        // Run MIGRATION_3_4 directly
        InfinityDatabase.MIGRATION_3_4.migrate(sqliteDb)

        val rows = mutableListOf<Map<String, Any?>>()
        sqliteDb.query(
            "SELECT id, providerTypeId, encryptedApiKey, isDefault, modelId, syncPending, lastSyncError, lastSyncedAtMs FROM providers ORDER BY providerTypeId"
        ).use { cursor ->
            while (cursor.moveToNext()) {
                rows.add(
                    mapOf(
                        "id" to cursor.getString(0),
                        "type" to cursor.getString(1),
                        "key" to cursor.getString(2),
                        "isDefault" to cursor.getInt(3),
                        "modelId" to cursor.getString(4),
                        "syncPending" to cursor.getInt(5),
                        "lastSyncError" to cursor.getString(6),
                        "lastSyncedAtMs" to cursor.getLong(7),
                    )
                )
            }
        }
        helper.close()

        assertEquals("Duplicates must merge down to 2 distinct providers", 2, rows.size)
        val openAiRow = rows.first { it["type"] == "openai" }
        assertEquals("prov_openai_new", openAiRow["id"])
        assertEquals("enc_newest_key", openAiRow["key"])
        assertEquals("Default flag from older duplicate must be preserved", 1, openAiRow["isDefault"])
        assertEquals(0, openAiRow["syncPending"])
        assertEquals("", openAiRow["lastSyncError"])

        val customRow = rows.first { it["type"] == "custom" }
        assertEquals("prov_custom_2", customRow["id"])
        assertEquals("enc_c2", customRow["key"])
    }

    @Test
    fun item3_writeOpenCodeConfigEmitsStrictlyOneEntryPerProvider() {
        val client = OpenCodeClient()
        val dup1 = ProviderConfigEntity(
            id = "p1",
            name = "Custom A",
            providerTypeId = ProviderType.CUSTOM_OPENAI_COMPATIBLE.id,
            openCodeProviderId = "custom-a",
            encryptedApiKey = "",
            maskedKeyHint = "",
            baseUrl = "https://old.example.com/v1",
            modelId = "old-model",
            isDefault = false,
            createdAtMs = 100L,
            updatedAtMs = 100L,
        )
        val dup2 = dup1.copy(
            id = "p2",
            baseUrl = "https://new.example.com/v1",
            modelId = "new-model",
            updatedAtMs = 200L,
        )
        val configFile = client.writeOpenCodeConfig(tempRoot, listOf(dup1, dup2)).getOrThrow()
        val json = JSONObject(configFile.readText())
        val providersObj = json.getJSONObject("provider")
        assertEquals(1, providersObj.length())
        val customObj = providersObj.getJSONObject("custom-a")
        assertEquals("https://new.example.com/v1", customObj.getJSONObject("options").getString("baseURL"))
        assertTrue(customObj.getJSONObject("models").has("new-model"))
    }

    // -------------------------------------------------------------------------
    // ITEM 4: CONFIG RELOAD ENDPOINT PROBE & SAFE FALLBACK
    // -------------------------------------------------------------------------

    @Test
    fun item4_reloadConfigProbesReloadEndpointsAndFallsBackWhenUnsupported() = runTest {
        val client = OpenCodeClient()

        // Server A supports POST /api/config/reload -> reloaded=true
        val reloadableServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            reloadableServer.createContext("/api/config/reload") { ex ->
                if (ex.requestMethod == "POST") {
                    ex.sendResponseHeaders(200, -1)
                } else {
                    ex.sendResponseHeaders(405, -1)
                }
                ex.close()
            }
            reloadableServer.start()

            val res = client.reloadConfig(port = reloadableServer.address.port, password = "pw")
            assertTrue(res.reloaded)
            assertEquals("/api/config/reload", res.endpoint)
        } finally {
            reloadableServer.stop(0)
        }

        // Server B returns 404 on all reload endpoints -> reloaded=false (caller triggers safe restart)
        val unsupportedServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            unsupportedServer.createContext("/") { ex ->
                ex.sendResponseHeaders(404, -1)
                ex.close()
            }
            unsupportedServer.start()

            val res = client.reloadConfig(port = unsupportedServer.address.port, password = "pw")
            assertFalse(res.reloaded)
            assertTrue(res.detail.contains("404"))
        } finally {
            unsupportedServer.stop(0)
        }
    }

    // -------------------------------------------------------------------------
    // ITEM 6: OPENCODE DOWNLOAD INTEGRITY (PINNED VERSION + SHA-256)
    // -------------------------------------------------------------------------

    @Test
    fun item6_pinnedOpenCodeReleaseSha256MismatchAbortsAndDeletesArchive() {
        val arm64Release = OpenCodeReleaseVerifier.resolvePinnedRelease("arm64", "glibc")
        assertNotNull(arm64Release)
        assertEquals(OpenCodeReleaseVerifier.PINNED_VERSION, arm64Release!!.version)
        assertEquals(64, arm64Release.expectedSha256.length)
        assertTrue(arm64Release.downloadUrl.contains(OpenCodeReleaseVerifier.PINNED_VERSION))
        assertFalse(arm64Release.downloadUrl.contains("latest"))

        // 1. Matching SHA-256 passes and preserves archive
        val validArchive = File(tempRoot, "valid-opencode.tar.gz").apply {
            writeBytes("pinned-opencode-payload-bytes".toByteArray())
        }
        val expectedHash = OpenCodeReleaseVerifier.computeSha256Hex(validArchive)
        val verified = OpenCodeReleaseVerifier.verifyArchiveSha256OrAbort(validArchive, expectedHash)
        assertEquals(expectedHash, verified)
        assertTrue(validArchive.exists())

        // 2. Tampered/wrong SHA-256 throws ChecksumMismatchException AND deletes corrupt archive
        val tamperedArchive = File(tempRoot, "tampered-opencode.tar.gz").apply {
            writeBytes("corrupted-binary-payload".toByteArray())
        }
        var mismatchCaught = false
        try {
            OpenCodeReleaseVerifier.verifyArchiveSha256OrAbort(
                archiveFile = tamperedArchive,
                expectedSha256 = "0".repeat(64),
            )
        } catch (e: ChecksumMismatchException) {
            mismatchCaught = true
            assertEquals("0".repeat(64), e.expected)
        }
        assertTrue("ChecksumMismatchException must be thrown on bad SHA-256", mismatchCaught)
        assertFalse("Corrupt archive MUST be deleted on checksum mismatch", tamperedArchive.exists())

        // 3. GitHub Release official digest parsing enforces matching pinned tag
        val digestHex = "a".repeat(64)
        val ghJson = """
            {
              "tag_name": "v2.4.5",
              "assets": [
                {
                  "name": "opencode-linux-arm64-musl.tar.gz",
                  "browser_download_url": "https://github.com/anomalyco/opencode/releases/download/v2.4.5/opencode-linux-arm64-musl.tar.gz",
                  "digest": "sha256:$digestHex"
                }
              ]
            }
        """.trimIndent()
        val parsedDigest = OpenCodeReleaseVerifier.resolveFromGitHubReleaseDigest(
            releaseJson = ghJson,
            expectedTag = "v2.4.5",
            assetName = "opencode-linux-arm64-musl.tar.gz",
            arch = "arm64",
            libc = "musl",
        )
        assertNotNull(parsedDigest)
        assertEquals(digestHex, parsedDigest?.expectedSha256)
        assertNull(
            OpenCodeReleaseVerifier.resolveFromGitHubReleaseDigest(
                releaseJson = ghJson,
                expectedTag = "v9.9.9",
                assetName = "opencode-linux-arm64-musl.tar.gz",
                arch = "arm64",
                libc = "musl",
            )
        )

        val latestJson = """
            {
              "tag_name": "v2.6.4",
              "draft": false,
              "prerelease": false,
              "assets": [{
                "name": "opencode-linux-arm64.tar.gz",
                "browser_download_url": "https://github.com/anomalyco/opencode/releases/download/v2.6.4/opencode-linux-arm64.tar.gz",
                "digest": "sha256:$digestHex"
              }]
            }
        """.trimIndent()
        val latestRelease = OpenCodeReleaseVerifier.resolveLatestFromGitHubReleaseDigest(
            releaseJson = latestJson,
            arch = "arm64",
            libc = "glibc",
        )
        assertNotNull(latestRelease)
        assertEquals("2.6.4", latestRelease?.version)
        assertEquals(digestHex, latestRelease?.expectedSha256)
        assertNull(
            OpenCodeReleaseVerifier.resolveLatestFromGitHubReleaseDigest(
                releaseJson = latestJson.replace("\"prerelease\": false", "\"prerelease\": true"),
                arch = "arm64",
                libc = "glibc",
            )
        )
        assertNull(
            OpenCodeReleaseVerifier.resolveLatestFromGitHubReleaseDigest(
                releaseJson = latestJson.replace("sha256:$digestHex", ""),
                arch = "arm64",
                libc = "glibc",
            )
        )
    }

    // -------------------------------------------------------------------------
    // ITEM 7: SERVER PASSWORD STORAGE (KEYSTORE ENCRYPTION + LEGACY MIGRATION)
    // -------------------------------------------------------------------------

    @Test
    fun item7_serverPasswordMigratesLegacyPlaintextToEncryptedAndKeepsRunningServerWorking() = runTest {
        val legacyPassword = "legacy-running-opencode-pw-42a9c8f1e0"
        val secretStore = object : SecretStore {
            override fun encrypt(plaintext: String): String =
                "enc_v1:" + Base64.getEncoder().encodeToString(plaintext.reversed().toByteArray())

            override fun decrypt(ciphertext: String): String =
                String(Base64.getDecoder().decode(ciphertext.removePrefix("enc_v1:"))).reversed()

            override fun maskForDisplay(secret: String): String = "****"
        }

        val prefsRepo = InstallPreferencesRepository(context, secretStore)
        // Simulate an existing installation that had plaintext `server_password` in DataStore
        prefsRepo.seedLegacyPlaintextPasswordForTest(legacyPassword)

        // Start a loopback OpenCode-like server already authenticating with `legacyPassword`
        val expectedAuthHeader = "Basic " + Base64.getEncoder().encodeToString("opencode:$legacyPassword".toByteArray())
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            server.createContext("/global/health") { ex ->
                val auth = ex.requestHeaders.getFirst("Authorization")
                if (auth == expectedAuthHeader) {
                    val body = """{"healthy":true,"version":"2.4.5"}""".toByteArray()
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                } else {
                    ex.sendResponseHeaders(401, -1)
                    ex.close()
                }
            }
            server.start()

            // Migration runs on ensureServerPassword()
            val migratedPassword = prefsRepo.ensureServerPassword()
            assertEquals("Upgraded app must preserve exact password so running server keeps working", legacyPassword, migratedPassword)

            // Verify raw DataStore: legacy plaintext key removed, encrypted key stored without plaintext
            val (rawLegacyPlaintext, rawEncrypted) = prefsRepo.readRawStoredPasswordFields()
            assertNull("Legacy plaintext server_password MUST be removed after migration", rawLegacyPlaintext)
            assertNotNull("Encrypted server_password_encrypted MUST be written", rawEncrypted)
            assertFalse("Stored value must not contain plaintext password", rawEncrypted!!.contains(legacyPassword))

            // Verify running server still authenticates cleanly with the migrated password
            val health = OpenCodeClient().checkHealth(port = server.address.port, password = migratedPassword)
            assertTrue("Running server must continue authenticating after migration", health.healthy)

            // Verify password is registered with LogRedactor & scrubbed from logs + toString()
            val redacted = LogRedactor.redact("Failed auth with $legacyPassword on 127.0.0.1")
            assertFalse(redacted.contains(legacyPassword))
            assertFalse(prefsRepo.getSnapshot().toString().contains(legacyPassword))
        } finally {
            server.stop(0)
        }
    }

    // -------------------------------------------------------------------------
    // ITEM 8: LOCAL-NETWORK PROVIDERS POLICY (OPTION A: LOOPBACK-ONLY CLEARTEXT)
    // -------------------------------------------------------------------------

    @Test
    fun item8_providerUrlPolicyAllowsLoopbackOllamaAndBlocksLanCleartextConsistently() = runTest {
        // Allowed: HTTPS anywhere + HTTP on loopback only
        assertTrue(ProviderUrlValidator.validateBaseUrl("http://127.0.0.1:11434/v1").isValid)
        assertTrue(ProviderUrlValidator.validateBaseUrl("http://localhost:11434/v1").isValid)
        assertTrue(ProviderUrlValidator.validateBaseUrl("https://192.168.1.50:8443/v1").isValid)
        assertTrue(ProviderUrlValidator.validateBaseUrl("https://api.openai.com/v1").isValid)

        // Non-loopback cleartext HTTP is allowed only as an explicit insecure opt-in: the URL is
        // valid but flagged, and the UI must show the warning and require consent before saving.
        val lanResult = ProviderUrlValidator.validateBaseUrl("http://192.168.1.50:11434/v1")
        assertTrue(lanResult.isValid)
        assertTrue(lanResult.isInsecure)
        assertTrue(lanResult.insecureWarning.orEmpty().contains("192.168.1.50"))

        assertTrue(ProviderUrlValidator.validateBaseUrl("http://10.0.0.5:11434/v1").isInsecure)
        assertTrue(ProviderUrlValidator.validateBaseUrl("http://localhost.evil.com/v1").isInsecure)

        // Real HTTP test: localhost Ollama succeeds; a remote http:// host is never probed
        // directly from the app (Android blocks cleartext), so the probe reports it as blocked.
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            server.createContext("/api/tags") { ex ->
                val body = """{"models":[{"name":"llama3.2:latest"}]}""".toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.start()

            val client = OpenCodeClient()
            val localOk = client.testProviderConnection(
                type = ProviderType.OLLAMA_LOCAL,
                apiKey = "",
                baseUrl = "http://localhost:${server.address.port}",
                modelId = "llama3.2:latest",
            )
            assertTrue("Loopback Ollama must work", localOk.success)

            val lanBlocked = client.testProviderConnection(
                type = ProviderType.OLLAMA_LOCAL,
                apiKey = "",
                baseUrl = "http://192.168.1.50:11434",
                modelId = "llama3.2:latest",
            )
            assertFalse("Remote cleartext HTTP is not probed directly from the app", lanBlocked.success)
            assertTrue(
                "The cleartext warning must name the insecure transport",
                lanBlocked.summary.contains("cleartext", ignoreCase = true),
            )
        } finally {
            server.stop(0)
        }
    }

    // -------------------------------------------------------------------------
    // ITEM 9: SYNC ERRORS SURFACED + PENDING RETRY WITH BACKOFF WHEN HEALTHY
    // -------------------------------------------------------------------------

    @Test
    fun item9_saveWhileStoppedMarksPendingAndAutoSyncsWithBackoffWhenHealthy() = runTest {
        val secretStore = KeystoreSecretStore()
        val providerRepo = ProviderRepository(db.providerDao(), secretStore)
        val client = OpenCodeClient()
        val rawApiKey = "sk-live-secret-openai-998877665544332211"

        // 1. Save provider while OpenCode is stopped -> markSyncPending stores redacted error
        val saved = providerRepo.saveProvider(
            ProviderInput(
                id = null,
                name = "OpenAI",
                type = ProviderType.OPENAI,
                apiKey = rawApiKey,
                baseUrl = ProviderType.OPENAI.defaultBaseUrl,
                modelId = "gpt-4.1",
                isDefault = true,
            )
        )
        providerRepo.markSyncPending(
            saved.id,
            "OpenCode is stopped; sync failed with key $rawApiKey",
        )
        val pendingBefore = providerRepo.getPendingSyncProviders()
        assertEquals(1, pendingBefore.size)
        assertTrue(pendingBefore.first().syncPending)
        assertFalse("API key MUST be redacted in lastSyncError", pendingBefore.first().lastSyncError.contains(rawApiKey))
        assertTrue(pendingBefore.first().lastSyncError.contains("stopped", ignoreCase = true))

        // 2. OpenCode becomes healthy; first credential POST fails transiently (503), second succeeds (200),
        //    and /api/model then returns OpenAI models!
        var credentialAttempts = 0
        var syncedModelAvailable = false
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        try {
            server.createContext("/api/credential") { ex ->
                if (ex.requestMethod == "GET") {
                    val emptyList = """{"data":[]}""".toByteArray()
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, emptyList.size.toLong())
                    ex.responseBody.use { it.write(emptyList) }
                    return@createContext
                }
                credentialAttempts++
                if (credentialAttempts == 1) {
                    val err = """{"error":"warming up"}""".toByteArray()
                    ex.sendResponseHeaders(503, err.size.toLong())
                    ex.responseBody.use { it.write(err) }
                } else {
                    syncedModelAvailable = true
                    val ok = """{"id":"cred_1"}""".toByteArray()
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, ok.size.toLong())
                    ex.responseBody.use { it.write(ok) }
                }
            }
            server.createContext("/api/model") { ex ->
                val body = if (syncedModelAvailable) {
                    """{"data":[{"id":"gpt-4.1","name":"GPT-4.1","providerID":"openai"}]}"""
                } else {
                    """{"data":[]}"""
                }.toByteArray()
                ex.responseHeaders.add("Content-Type", "application/json")
                ex.sendResponseHeaders(200, body.size.toLong())
                ex.responseBody.use { it.write(body) }
            }
            server.start()

            val observedDelays = mutableListOf<Long>()
            val pending = providerRepo.getPendingSyncProviders().first()
            val retryOutcome = ProviderRepository.runSyncWithBackoff(
                backoffDelaysMs = ProviderRepository.DEFAULT_SYNC_RETRY_BACKOFF_MS,
                delayFn = { ms -> observedDelays.add(ms) },
                attemptSync = {
                    client.syncProviderCredential(
                        openCodeProviderId = pending.openCodeProviderId,
                        label = pending.name,
                        apiKey = providerRepo.decryptApiKey(pending),
                        port = server.address.port,
                        password = "pw",
                    )
                },
            )
            assertTrue("Retry with backoff should succeed on attempt 2", retryOutcome.succeeded)
            assertEquals(2, retryOutcome.attemptsUsed)
            assertEquals(listOf(1_000L), observedDelays)

            providerRepo.markSynced(pending.id)
            assertTrue(providerRepo.getPendingSyncProviders().isEmpty())
            val updated = providerRepo.getById(pending.id)!!
            assertFalse(updated.syncPending)
            assertEquals("", updated.lastSyncError)
            assertTrue(updated.lastSyncedAtMs > 0L)

            // Models now appear in catalog!
            val catalogRepo = ModelCatalogRepository(db.modelCatalogDao(), client)
            val catalog = catalogRepo.refreshFromOpenCode(port = server.address.port, password = "pw")
            assertTrue(catalog.success)
            assertTrue(catalog.models.any { it.providerId == "openai" && it.modelId == "gpt-4.1" })
        } finally {
            server.stop(0)
        }
    }
}
