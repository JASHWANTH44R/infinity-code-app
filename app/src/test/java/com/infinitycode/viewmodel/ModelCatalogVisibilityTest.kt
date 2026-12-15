package com.infinitycode.viewmodel

import com.infinitycode.data.ModelCatalogRepository
import com.infinitycode.data.db.CachedCatalogModelEntity
import com.infinitycode.data.db.ProviderConfigEntity
import com.infinitycode.data.db.ProviderType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogVisibilityTest {

    private fun model(provider: String, id: String, free: Boolean = false) = CachedCatalogModelEntity(
        compositeId = "$provider/$id",
        providerId = provider,
        providerName = provider,
        modelId = id,
        modelName = id,
        isFree = free,
        isConnected = false,
        usableNow = free,
        requiresApiKey = !free,
    )

    private fun savedProvider(provider: String) = ProviderConfigEntity(
        id = "p_$provider",
        name = provider,
        providerTypeId = ProviderType.CUSTOM_OPENAI_COMPATIBLE.id,
        openCodeProviderId = provider,
        encryptedApiKey = "enc:key",
        maskedKeyHint = "…abcd",
        baseUrl = "",
        modelId = "m",
        isDefault = false,
        syncPending = false,
        lastSyncError = "",
        lastTestSummary = "",
        createdAtMs = 0L,
        updatedAtMs = 0L,
    )

    @Test
    fun connectedOpenCodeProviderMakesItsModelsUsableWithoutRoomEntry() {
        val anthropic = model("anthropic", "claude-sonnet-4")

        assertFalse(ModelCatalogRepository.isUsableNow(anthropic, emptyList()))
        assertTrue(ModelCatalogRepository.isUsableNow(anthropic, emptyList(), setOf("anthropic")))
    }

    @Test
    fun visibleModelsIncludeConnectedRegistryProviders() {
        val models = listOf(
            model("anthropic", "claude-sonnet-4"),
            model("openai", "gpt-5"),
            model("opencode", "free-model", free = true),
        )

        assertEquals(1, ModelCatalogRepository.visibleModelsForUser(models, emptyList()).size)
        assertEquals(
            setOf("anthropic", "opencode"),
            ModelCatalogRepository.visibleModelsForUser(models, emptyList(), setOf("anthropic"))
                .map { it.providerId }
                .toSet(),
        )
    }

    @Test
    fun savedProviderKeyStillMakesModelsUsable() {
        val model = model("custom-openai", "llama")

        assertTrue(
            ModelCatalogRepository.isUsableNow(model, listOf(savedProvider("custom-openai"))),
        )
    }

    @Test
    fun disconnectingRemovesTheModelsAgain() {
        val model = model("anthropic", "claude-sonnet-4")

        assertTrue(ModelCatalogRepository.visibleModelsForUser(listOf(model), emptyList(), setOf("anthropic")).isNotEmpty())
        assertTrue(ModelCatalogRepository.visibleModelsForUser(listOf(model), emptyList(), emptySet()).isEmpty())
    }
}