package com.infinitycode.included

import com.infinitycode.data.ModelCatalogRepository
import com.infinitycode.data.db.CachedCatalogModelEntity
import com.infinitycode.engine.OpenCodeClient
import java.io.File
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class IncludedModelsTest {

    @get:Rule
    val temp = TemporaryFolder()

    private class MemorySessionStore(var session: SupabaseSession? = null) : SupabaseSessionStore {
        override fun load(): SupabaseSession? = session
        override fun save(session: SupabaseSession) {
            this.session = session
        }
        override fun clear() {
            session = null
        }
    }

    @Test
    fun formatDailyQuota_matchesSpecExamples() {
        assertEquals("500K tokens/day", IncludedModels.formatDailyQuota(500_000))
        assertEquals("1.5M tokens/day", IncludedModels.formatDailyQuota(1_500_000))
        assertEquals("2B tokens/day", IncludedModels.formatDailyQuota(2_000_000_000))
        assertEquals("250 tokens/day", IncludedModels.formatDailyQuota(250))
        assertEquals("0 tokens/day", IncludedModels.formatDailyQuota(0))
    }

    @Test
    fun parseAdminModelsJson_andCacheRoundTrip() {
        val raw = """
            [
              {"id":"11111111-1111-4111-8111-111111111111","displayName":"GPT-4.1 mini","enabled":true,"dailyTokenQuotaPerUser":500000,"createdAt":"2026-12-19T00:00:00Z"},
              {"id":"22222222-2222-4222-8222-222222222222","displayName":"Claude","enabled":false,"dailyTokenQuotaPerUser":1000000,"createdAt":"2026-12-19T01:00:00Z"}
            ]
        """.trimIndent()
        val models = IncludedModels.parseAdminModelsJson(raw)
        assertEquals(2, models.size)
        assertEquals("GPT-4.1 mini", models[0].displayName)
        assertEquals(500_000L, models[0].dailyTokenQuotaPerUser)
        assertFalse(models[1].enabled)
        assertEquals(models, IncludedModels.fromCacheJson(IncludedModels.toCacheJson(models)))

        val withDefault = IncludedModels.parseAdminModelsJson(
            """[{"id":"d1","displayName":"Default Model","enabled":true,"dailyTokenQuotaPerUser":1000,"isDefault":true}]""",
        )
        assertTrue(withDefault.single().isDefault)
        assertEquals(
            withDefault,
            IncludedModels.fromCacheJson(IncludedModels.toCacheJson(withDefault)),
        )

        val withMetadata = IncludedModels.parseAdminModelsJson(
            """[{"id":"m1","displayName":"Admin Model","enabled":true,"dailyTokenQuotaPerUser":1000,"contextWindow":1000000,"maxOutputTokens":32768,"supportsTools":true,"supportsVision":false,"supportsReasoning":true,"status":"active"}]""",
        ).single()
        assertEquals(1_000_000L, withMetadata.contextWindow)
        assertEquals(32_768L, withMetadata.maxOutputTokens)
        assertEquals(true, withMetadata.supportsTools)
        assertEquals(false, withMetadata.supportsVision)
        assertEquals(true, withMetadata.supportsReasoning)
        assertEquals("active", withMetadata.status)
        assertEquals(
            withMetadata,
            IncludedModels.fromCacheJson(IncludedModels.toCacheJson(listOf(withMetadata))).single(),
        )
        val entity = IncludedModels.toEntity(withMetadata)
        assertEquals(1_000_000L, entity.contextWindow)
        assertEquals(32_768L, entity.maxOutputTokens)
        assertEquals(true, entity.supportsTools)
        assertEquals(false, entity.supportsVision)
        assertEquals(true, entity.supportsReasoning)
        assertEquals("active", entity.status)
        // Missing metadata stays null/0 (never fabricated).
        val noMetadata = IncludedModels.parseAdminModelsJson(
            """[{"id":"m2","displayName":"Bare","enabled":true,"dailyTokenQuotaPerUser":1000}]""",
        ).single()
        assertNull(noMetadata.contextWindow)
        assertNull(noMetadata.maxOutputTokens)
        assertNull(noMetadata.supportsTools)
        assertNull(noMetadata.status)
    }

    @Test
    fun mergeCatalog_overlaysOnlyEnabledIncludedModelsAtTheTopAndRemovesStaleRows() {
        val base = listOf(
            CachedCatalogModelEntity(
                compositeId = "opencode/free",
                providerId = "opencode",
                providerName = "OpenCode",
                modelId = "free",
                modelName = "Free",
                isFree = true,
                usableNow = true,
            ),
            CachedCatalogModelEntity(
                compositeId = "$INCLUDED_PROVIDER_ID/stale",
                providerId = INCLUDED_PROVIDER_ID,
                providerName = INCLUDED_PROVIDER_DISPLAY_NAME,
                modelId = "stale",
                modelName = "Stale",
                usableNow = true,
            ),
        )
        val included = listOf(
            IncludedModel("m1", "Included A", enabled = true, dailyTokenQuotaPerUser = 500_000),
            IncludedModel("m2", "Disabled B", enabled = false, dailyTokenQuotaPerUser = 500_000),
        )
        val merged = IncludedModels.mergeCatalog(base, included)
        assertEquals(listOf("$INCLUDED_PROVIDER_ID/m1", "opencode/free"), merged.map { it.compositeId })
        val includedRow = merged.first()
        assertEquals("Included A", includedRow.modelName)
        assertEquals(INCLUDED_PROVIDER_DISPLAY_NAME, includedRow.providerName)
        assertTrue(includedRow.usableNow)
        assertTrue(ModelCatalogRepository.isUsableNow(includedRow))
        assertEquals(
            listOf("$INCLUDED_PROVIDER_ID/m1", "opencode/free"),
            ModelCatalogRepository.visibleModelsForUser(merged, emptyList()).map { it.compositeId },
        )
    }

    @Test
    fun realtimeEvents_insertUpdateDelete() {
        val a = IncludedModel("a", "A", true, 1000)
        val b = IncludedModel("b", "B", true, 2000)
        var state = IncludedModels.applyRealtimeEvent(emptyList(), "INSERT", a, null)
        assertEquals(listOf(a), state)
        state = IncludedModels.applyRealtimeEvent(state, "UPDATE", a.copy(displayName = "A2"), null)
        assertEquals("A2", state.single().displayName)
        state = IncludedModels.applyRealtimeEvent(state, "INSERT", b, null)
        assertEquals(2, state.size)
        state = IncludedModels.applyRealtimeEvent(state, "DELETE", null, "a")
        assertEquals(listOf(b), state)
    }

    @Test
    fun quotaLabelFor_onlyReturnsEnabledModelQuota() {
        val models = listOf(
            IncludedModel("a", "A", true, 500_000),
            IncludedModel("b", "B", false, 900_000),
        )
        assertEquals("500K tokens/day", IncludedModels.quotaLabelFor("a", models))
        assertNull(IncludedModels.quotaLabelFor("b", models))
        assertNull(IncludedModels.quotaLabelFor("missing", models))
    }

    @Test
    fun authClient_createsAnonymousSession_persistsIt_andReusesItUntilRefreshNeeded() = runTest {
        val base = 1_700_000_000_000L
        var now = base
        val requests = mutableListOf<Triple<String, String, String?>>()
        val executor = HttpJsonExecutor { method, url, headers, body ->
            requests += Triple(method, url, body)
            assertEquals("sb_publishable_test", headers["apikey"])
            val response = if (url.contains("grant_type=refresh_token")) {
                """{"access_token":"access-2","refresh_token":"refresh-2","expires_in":3600,"user":{"id":"user-1"}}"""
            } else {
                """{"access_token":"access-1","refresh_token":"refresh-1","expires_in":3600,"user":{"id":"user-1"}}"""
            }
            HttpResult(200, response)
        }
        val store = MemorySessionStore()
        val client = SupabaseAuthClient(
            baseUrl = "https://demo.supabase.co",
            publishableKey = "sb_publishable_test",
            store = store,
            executor = executor,
            clock = { now },
        )

        val first = client.ensureSession().getOrThrow()
        assertEquals("access-1", first.accessToken)
        assertEquals("refresh-1", first.refreshToken)
        assertEquals("user-1", first.userId)
        assertEquals(base + 3_600_000L, first.expiresAtMs)
        assertEquals(1, requests.size)
        assertTrue(requests[0].second.endsWith("/auth/v1/signup"))
        assertEquals("access-1", store.session?.accessToken)

        // Cached session is reused without a network call.
        val second = client.ensureSession().getOrThrow()
        assertEquals("access-1", second.accessToken)
        assertEquals(1, requests.size)

        // Within the 5-minute refresh margin -> refresh token is used.
        now = base + 3_600_000L - 60_000L
        val refreshed = client.ensureSession().getOrThrow()
        assertEquals("access-2", refreshed.accessToken)
        assertEquals("refresh-2", refreshed.refreshToken)
        assertEquals(2, requests.size)
        assertTrue(requests[1].second.contains("grant_type=refresh_token"))
    }

    @Test
    fun authClient_refreshesWhenWithinMargin_andFallsBackToSignupWhenRefreshFails() = runTest {
        var now = 1_700_000_000_000L
        var failRefresh = false
        val executor = HttpJsonExecutor { _, url, _, _ ->
            when {
                url.contains("grant_type=refresh_token") && !failRefresh -> HttpResult(200, """{"access_token":"access-2","refresh_token":"refresh-2","expires_in":3600,"user":{"id":"user-1"}}""")
                url.contains("grant_type=refresh_token") -> HttpResult(400, """{"error_description":"Invalid Refresh Token"}""")
                url.endsWith("/auth/v1/signup") -> HttpResult(200, """{"access_token":"access-new","refresh_token":"refresh-new","expires_in":3600,"user":{"id":"user-2"}}""")
                else -> HttpResult(500, "")
            }
        }
        val store = MemorySessionStore(
            SupabaseSession(
                accessToken = "old-access",
                refreshToken = "old-refresh",
                expiresAtMs = now + 60_000L, // inside the 5 minute refresh margin
                userId = "user-1",
            ),
        )
        val client = SupabaseAuthClient(
            baseUrl = "https://demo.supabase.co",
            publishableKey = "sb_publishable_test",
            store = store,
            executor = executor,
            clock = { now },
        )

        val refreshed = client.ensureSession().getOrThrow()
        assertEquals("access-2", refreshed.accessToken)
        assertEquals("user-1", refreshed.userId)

        // Force refresh; refresh fails, so a new anonymous session is created.
        now += 3_600_000L
        failRefresh = true
        val recreated = client.ensureSession(forceRefresh = true).getOrThrow()
        assertEquals("access-new", recreated.accessToken)
        assertEquals("user-2", recreated.userId)
    }

    @Test
    fun authClient_reportsUnconfiguredBackend() = runTest {
        val client = SupabaseAuthClient(
            baseUrl = "",
            publishableKey = "",
            store = MemorySessionStore(),
            executor = HttpJsonExecutor { _, _, _, _ -> error("should not be called") },
        )
        assertFalse(client.isConfigured)
        val result = client.ensureSession()
        assertTrue(result.isFailure)
    }

    @Test
    fun modelsApi_readsOnlyPublicColumnsWithSessionBearer() = runTest {
        var capturedUrl = ""
        var capturedHeaders: Map<String, String> = emptyMap()
        val executor = HttpJsonExecutor { _, url, headers, _ ->
            capturedUrl = url
            capturedHeaders = headers
            HttpResult(
                200,
                """[{"id":"m1","displayName":"Included","enabled":true,"dailyTokenQuotaPerUser":500000}]""",
            )
        }
        val api = SupabaseIncludedModelsApi(
            baseUrl = "https://demo.supabase.co",
            publishableKey = "sb_publishable_test",
            executor = executor,
        )
        val models = api.fetchAdminModels(SupabaseSession("token-1", "r", Long.MAX_VALUE, "u1"))
        assertEquals(1, models.size)
        assertTrue(capturedUrl.startsWith("https://demo.supabase.co/rest/v1/adminModels?"))
        assertTrue(capturedUrl.contains("select=id,displayName,enabled,dailyTokenQuotaPerUser,createdAt"))
        assertTrue(capturedUrl.contains("isDefault"))
        assertTrue(capturedUrl.contains("contextWindow"))
        assertTrue(capturedUrl.contains("supportsTools"))
        assertTrue(capturedUrl.contains("status"))
        assertFalse(capturedUrl.contains("realApiKey"))
        assertEquals("Bearer token-1", capturedHeaders["Authorization"])
        assertEquals("sb_publishable_test", capturedHeaders["apikey"])
    }

    @Test
    fun modelsApi_throwsUnauthorizedOn401() = runTest {
        val api = SupabaseIncludedModelsApi(
            baseUrl = "https://demo.supabase.co",
            publishableKey = "sb_publishable_test",
            executor = HttpJsonExecutor { _, _, _, _ -> HttpResult(401, "{}") },
        )
        val result = runCatching {
            api.fetchAdminModels(SupabaseSession("expired", "r", 1L, "u1"))
        }
        assertTrue(result.exceptionOrNull() is UnauthorizedException)
    }

    @Test
    fun realtimeProtocol_joinParseAndHeartbeat() {
        assertEquals(
            "wss://demo.supabase.co/realtime/v1/websocket?apikey=sb_publishable_test&vsn=1.0.0",
            RealtimeProtocol.socketUrl("https://demo.supabase.co/", "sb_publishable_test"),
        )
        val join = RealtimeProtocol.joinMessage("token-123", "1")
        assertTrue(join.contains("\"event\":\"phx_join\""))
        assertTrue(join.contains("\"topic\":\"realtime:public:adminModels\""))
        assertTrue(join.contains("\"table\":\"adminModels\""))
        assertTrue(join.contains("\"access_token\":\"token-123\""))

        assertEquals(
            RealtimeEvent.Joined,
            RealtimeProtocol.parseMessage(
                """{"topic":"realtime:public:adminModels","event":"phx_reply","payload":{"status":"ok","response":{}},"ref":"1"}""",
            ),
        )

        val insert = RealtimeProtocol.parseMessage(
            """{"topic":"realtime:public:adminModels","event":"postgres_changes","payload":{"data":{"type":"INSERT","record":{"id":"m1","displayName":"New","enabled":true,"dailyTokenQuotaPerUser":500000}}}}""",
        )
        assertTrue(insert is RealtimeEvent.PostgresChange)
        val insertChange = insert as RealtimeEvent.PostgresChange
        assertEquals("INSERT", insertChange.type)
        assertEquals("New", insertChange.record?.displayName)
        assertEquals(500_000L, insertChange.record?.dailyTokenQuotaPerUser)

        val delete = RealtimeProtocol.parseMessage(
            """{"topic":"realtime:public:adminModels","event":"postgres_changes","payload":{"data":{"eventType":"DELETE","old":{"id":"m1"}}}}""",
        )
        assertTrue(delete is RealtimeEvent.PostgresChange)
        val deleteChange = delete as RealtimeEvent.PostgresChange
        assertEquals("DELETE", deleteChange.type)
        assertNull(deleteChange.record)
        assertEquals("m1", deleteChange.oldId)

        assertTrue(RealtimeProtocol.accessTokenMessage("new-token", "2").contains("access_token"))
        assertTrue(RealtimeProtocol.heartbeatMessage("3").contains("phoenix"))
    }

    @Test
    fun errorHumanizer_surfacesExactQuotaMessageWithEmDash() {
        val raw = """AI_APICallError: 429 {"error":{"message":"Daily limit reached for this model — try again tomorrow, or use your own key","type":"quota_exceeded","code":"daily_quota_exceeded"}}"""
        val human = IncludedModelErrors.humanize(raw)
        assertEquals(
            "Daily limit reached for this model — try again tomorrow, or use your own key",
            human,
        )
        assertEquals(
            IncludedModelErrors.QUOTA_EXCEEDED_MESSAGE,
            IncludedModelErrors.humanize("daily_quota_exceeded"),
        )
        assertEquals(
            IncludedModelErrors.MODEL_DISABLED_MESSAGE,
            IncludedModelErrors.humanize("model_disabled"),
        )
        assertEquals("plain error", IncludedModelErrors.humanize("plain error"))
    }

    @Test
    fun openCodeConfig_includesHiddenProviderWithoutProviderKeys() {
        val rootfs = temp.newFolder("rootfs-included")
        val client = OpenCodeClient()
        val result = client.writeOpenCodeConfig(
            rootfsDir = rootfs,
            providers = emptyList(),
            includedModels = listOf(
                IncludedModel("11111111-1111-4111-8111-111111111111", "Included GPT", true, 500_000),
                IncludedModel("22222222-2222-4222-8222-222222222222", "Disabled", false, 500_000),
            ),
        )
        assertTrue(result.isSuccess)
        val file = File(rootfs, "root/.config/opencode/opencode.json")
        val parsed = Json.parseToJsonElement(file.readText()) as JsonObject
        val provider = parsed["provider"]!!.jsonObject[INCLUDED_PROVIDER_ID]!!.jsonObject
        assertEquals(INCLUDED_PROVIDER_DISPLAY_NAME, provider["name"]!!.jsonPrimitive.content)
        assertEquals("@ai-sdk/openai-compatible", provider["npm"]!!.jsonPrimitive.content)
        val models = provider["models"]!!.jsonObject
        assertTrue(models.containsKey("11111111-1111-4111-8111-111111111111"))
        assertFalse(models.containsKey("22222222-2222-4222-8222-222222222222"))
        assertFalse(file.readText().contains("realApiKey"))
    }
}
