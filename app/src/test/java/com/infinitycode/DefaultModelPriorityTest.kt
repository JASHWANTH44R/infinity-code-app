package com.infinitycode

import com.infinitycode.data.ModelCatalogRepository
import com.infinitycode.data.db.CachedCatalogModelEntity
import com.infinitycode.data.db.ProviderConfigEntity
import com.infinitycode.data.db.ProviderType
import com.infinitycode.included.INCLUDED_PROVIDER_ID
import com.infinitycode.included.INCLUDED_PROVIDER_DISPLAY_NAME
import org.junit.Assert.assertEquals
import org.junit.Test

class DefaultModelPriorityTest {

    private val adminModelId = "af9a712a-ffec-4a9c-8a43-8636c00b8945"

    private fun openCodeFree() = CachedCatalogModelEntity(
        compositeId = "opencode/deepseek-v4.1-flash-free",
        providerId = "opencode",
        providerName = "OpenCode",
        modelId = "deepseek-v4.1-flash-free",
        modelName = "DeepSeek Flash Free",
        isFree = true,
        isConnected = false,
        usableNow = true,
    )

    private fun adminModel() = CachedCatalogModelEntity(
        compositeId = "$INCLUDED_PROVIDER_ID/$adminModelId",
        providerId = INCLUDED_PROVIDER_ID,
        providerName = INCLUDED_PROVIDER_DISPLAY_NAME,
        modelId = adminModelId,
        modelName = "claude-opus-5-5",
        isFree = false,
        isConnected = true,
        usableNow = true,
        requiresApiKey = false,
    )

    private fun byokModel() = CachedCatalogModelEntity(
        compositeId = "openai/gpt-4.1",
        providerId = "openai",
        providerName = "OpenAI",
        modelId = "gpt-4.1",
        modelName = "GPT-4.1",
        isFree = false,
        isConnected = false,
        usableNow = false,
    )

    private val byokProvider = ProviderConfigEntity(
        id = "prov-openai",
        name = "OpenAI",
        providerTypeId = ProviderType.OPENAI.id,
        openCodeProviderId = "openai",
        encryptedApiKey = "enc_key",
        maskedKeyHint = "sk-...1234",
        baseUrl = "",
        modelId = "gpt-4.1",
        isDefault = true,
        createdAtMs = 1L,
        updatedAtMs = 1L,
    )

    @Test
    fun priority_opencodeFree_first_thenAdminProvided_thenByok() {
        val all = listOf(adminModel(), byokModel(), openCodeFree())
        assertEquals(
            "opencode/deepseek-v4.1-flash-free",
            ModelCatalogRepository.pickFirstRunFreeDefault(all, listOf(byokProvider))?.compositeId,
        )
        val withoutOpenCodeFree = listOf(adminModel(), byokModel())
        assertEquals(
            "$INCLUDED_PROVIDER_ID/$adminModelId",
            ModelCatalogRepository.pickFirstRunFreeDefault(withoutOpenCodeFree, listOf(byokProvider))?.compositeId,
        )
        val onlyByok = listOf(byokModel())
        assertEquals(
            "openai/gpt-4.1",
            ModelCatalogRepository.pickFirstRunFreeDefault(onlyByok, listOf(byokProvider))?.compositeId,
        )
    }

    @Test
    fun explicitAdminDefault_overridesOpenCodeFreePriority() {
        val all = listOf(openCodeFree(), adminModel())
        assertEquals(
            "$INCLUDED_PROVIDER_ID/$adminModelId",
            ModelCatalogRepository.pickFirstRunFreeDefault(
                models = all,
                savedProviders = emptyList(),
                adminDefaultModelId = adminModelId,
            )?.compositeId,
        )
        // A disabled/absent admin default id is ignored and falls back to OpenCode free.
        assertEquals(
            "opencode/deepseek-v4.1-flash-free",
            ModelCatalogRepository.pickFirstRunFreeDefault(
                models = all,
                savedProviders = emptyList(),
                adminDefaultModelId = "00000000-0000-0000-0000-000000000000",
            )?.compositeId,
        )
    }
}
