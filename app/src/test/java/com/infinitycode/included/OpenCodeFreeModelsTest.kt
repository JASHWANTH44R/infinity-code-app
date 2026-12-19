package com.infinitycode.included

import com.infinitycode.data.db.CachedCatalogModelEntity
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenCodeFreeModelsTest {

    private fun model(
        providerId: String,
        providerName: String,
        modelId: String,
        modelName: String = modelId,
        isFree: Boolean = providerId == "opencode",
        usableNow: Boolean = isFree,
    ) = CachedCatalogModelEntity(
        compositeId = "$providerId/$modelId",
        providerId = providerId,
        providerName = providerName,
        modelId = modelId,
        modelName = modelName,
        isFree = isFree,
        isConnected = false,
        usableNow = usableNow,
    )

    @Test
    fun applyAllowlist_hidesUnlistedAndDisabledOpenCodeFree_butKeepsByokAndPaid() {
        val catalog = listOf(
            model("opencode", "OpenCode", "allowed-free", "Allowed Free Original"),
            model("opencode", "OpenCode", "disabled-free"),
            model("opencode", "OpenCode", "unlisted-free"),
            model("openai", "OpenAI", "gpt-4.1", isFree = false, usableNow = false),
            CachedCatalogModelEntity(
                compositeId = "$INCLUDED_PROVIDER_ID/paid-id",
                providerId = INCLUDED_PROVIDER_ID,
                providerName = INCLUDED_PROVIDER_DISPLAY_NAME,
                modelId = "paid-id",
                modelName = "Admin Paid",
                isFree = false,
                isConnected = true,
                usableNow = true,
                requiresApiKey = false,
            ),
        )
        val entries = listOf(
            OpenCodeFreeModelEntry("allowed-free", "Nice Name", true),
            OpenCodeFreeModelEntry("disabled-free", null, false),
            OpenCodeFreeModelEntry("typo-does-not-exist", null, true),
        )
        val curated = OpenCodeFreeModels.applyAllowlist(catalog, entries)
        assertEquals(
            listOf("opencode/allowed-free", "openai/gpt-4.1", "$INCLUDED_PROVIDER_ID/paid-id"),
            curated.map { it.compositeId },
        )
        val allowed = curated.first()
        assertEquals("Nice Name", allowed.modelName)
        assertTrue(allowed.usableNow)
        // Typo entry never matches anything and causes no error.
        assertEquals(1, OpenCodeFreeModels.allowedMatchCount(catalog, entries))
    }

    @Test
    fun emptyAllowlist_hidesAllOpenCodeFree_andReportsZeroMatches() {
        val catalog = listOf(
            model("opencode", "OpenCode", "free-a"),
            model("openai", "OpenAI", "gpt-4.1", isFree = false, usableNow = false),
        )
        val curated = OpenCodeFreeModels.applyAllowlist(catalog, emptyList())
        assertEquals(listOf("openai/gpt-4.1"), curated.map { it.compositeId })
        assertEquals(0, OpenCodeFreeModels.allowedMatchCount(catalog, emptyList()))
        assertEquals(0, OpenCodeFreeModels.enabledCount(emptyList()))
    }

    @Test
    fun parseAndCacheRoundTrip() {
        val raw = """
            [
              {"modelId":"deepseek-v4.1-flash-free","displayNameOverride":"DeepSeek Flash","enabled":true,"createdAt":"2026-12-19T00:00:00Z"},
              {"modelId":"gpt-oss-free","displayNameOverride":null,"enabled":false,"createdAt":"2026-12-19T01:00:00Z"}
            ]
        """.trimIndent()
        val entries = OpenCodeFreeModels.parseJson(raw)
        assertEquals(2, entries.size)
        assertEquals("DeepSeek Flash", entries[0].displayNameOverride)
        assertNull(entries[1].displayNameOverride)
        assertFalse(entries[1].enabled)
        assertEquals(entries, OpenCodeFreeModels.fromCacheJson(OpenCodeFreeModels.toCacheJson(entries)))
    }

    @Test
    fun realtimeEventsInsertUpdateDelete() {
        val a = OpenCodeFreeModelEntry("a", null, true)
        val b = OpenCodeFreeModelEntry("b", "Bee", true)
        var list = OpenCodeFreeModels.applyRealtimeEvent(emptyList(), "INSERT", a, null)
        assertEquals(listOf(a), list)
        list = OpenCodeFreeModels.applyRealtimeEvent(list, "UPDATE", a.copy(enabled = false), null)
        assertFalse(list.single().enabled)
        list = OpenCodeFreeModels.applyRealtimeEvent(list, "INSERT", b, null)
        assertEquals(2, list.size)
        list = OpenCodeFreeModels.applyRealtimeEvent(list, "DELETE", null, "a")
        assertEquals(listOf(b), list)
    }

    @Test
    fun apiReadsOnlyAllowlistColumnsWithSessionBearer() = runTest {
        var capturedUrl = ""
        var capturedHeaders: Map<String, String> = emptyMap()
        val api = SupabaseOpenCodeFreeAllowlistApi(
            baseUrl = "https://demo.supabase.co",
            publishableKey = "sb_publishable_test",
            executor = HttpJsonExecutor { _, url, headers, _ ->
                capturedUrl = url
                capturedHeaders = headers
                HttpResult(
                    200,
                    """[{"modelId":"free-a","displayNameOverride":null,"enabled":true,"createdAt":"2026-12-19T00:00:00Z"}]""",
                )
            },
        )
        val entries = api.fetchAllowlist("token-1")
        assertEquals(1, entries.size)
        assertTrue(capturedUrl.startsWith("https://demo.supabase.co/rest/v1/openCodeModelAllowlist?"))
        assertTrue(capturedUrl.contains("select=modelId,displayNameOverride,enabled,createdAt"))
        assertEquals("Bearer token-1", capturedHeaders["Authorization"])
        assertEquals("sb_publishable_test", capturedHeaders["apikey"])
    }

    @Test
    fun apiThrowsUnauthorizedOn401() = runTest {
        val api = SupabaseOpenCodeFreeAllowlistApi(
            baseUrl = "https://demo.supabase.co",
            publishableKey = "sb_publishable_test",
            executor = HttpJsonExecutor { _, _, _, _ -> HttpResult(401, "{}") },
        )
        val result = runCatching { api.fetchAllowlist("expired") }
        assertTrue(result.exceptionOrNull() is UnauthorizedException)
    }

    @Test
    fun realtimeProtocol_supportsAllowlistTableAndGenericRecordJson() {
        val join = RealtimeProtocol.joinMessage("token-1", "1", "openCodeModelAllowlist")
        assertTrue(join.contains("\"topic\":\"realtime:public:openCodeModelAllowlist\""))
        assertTrue(join.contains("\"table\":\"openCodeModelAllowlist\""))
        val tokenMsg = RealtimeProtocol.accessTokenMessage("t2", "2", "openCodeModelAllowlist")
        assertTrue(tokenMsg.contains("\"topic\":\"realtime:public:openCodeModelAllowlist\""))

        val event = RealtimeProtocol.parseMessage(
            """{"topic":"realtime:public:openCodeModelAllowlist","event":"postgres_changes","payload":{"data":{"type":"INSERT","table":"openCodeModelAllowlist","record":{"modelId":"free-a","displayNameOverride":"A","enabled":true}}}}""",
        )
        assertTrue(event is RealtimeEvent.PostgresChange)
        val change = event as RealtimeEvent.PostgresChange
        assertEquals("openCodeModelAllowlist", change.table)
        assertNull(change.record)
        assertNotNull(change.recordJson)
        val parsed = OpenCodeFreeModels.parseEntry(JSONObject(change.recordJson.toString()))
        assertEquals("free-a", parsed?.modelId)
        assertEquals("A", parsed?.displayNameOverride)
    }
}
