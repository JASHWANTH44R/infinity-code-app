package com.infinitycode

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.infinitycode.data.ModelCatalogRepository
import com.infinitycode.data.db.CachedCatalogModelEntity
import com.infinitycode.data.db.ProviderConfigEntity
import com.infinitycode.data.db.ProviderType
import com.infinitycode.ui.screens.ModelPickerSheet
import com.infinitycode.ui.screens.ModelSettingsScreen
import com.infinitycode.ui.screens.ProviderSetupScreen
import com.infinitycode.ui.theme.InfinityCodeTheme
import com.infinitycode.viewmodel.ModelCatalogUiState
import com.infinitycode.viewmodel.ProviderUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ModelCatalogUsableNowTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleCatalog(): List<CachedCatalogModelEntity> = listOf(
        CachedCatalogModelEntity(
            compositeId = "opencode/big-pickle",
            providerId = "opencode",
            providerName = "OpenCode",
            modelId = "big-pickle",
            modelName = "Big Pickle",
            isFree = true,
            isConnected = false,
            usableNow = true,
        ),
        CachedCatalogModelEntity(
            compositeId = "opencode/zen-pro",
            providerId = "opencode",
            providerName = "OpenCode",
            modelId = "zen-pro",
            modelName = "OpenCode Zen Pro",
            isFree = false,
            isConnected = false,
            usableNow = false,
            costInputPerMillion = 3.0,
            costOutputPerMillion = 15.0,
        ),
        CachedCatalogModelEntity(
            compositeId = "agnes-ai/agnes-free-1",
            providerId = "agnes-ai",
            providerName = "Agnes AI",
            modelId = "agnes-free-1",
            modelName = "Agnes Free",
            isFree = true,
            isConnected = false,
            usableNow = false,
        ),
        CachedCatalogModelEntity(
            compositeId = "aihubmix/mix-zero",
            providerId = "aihubmix",
            providerName = "AIHubMix",
            modelId = "mix-zero",
            modelName = "AIHubMix Zero",
            isFree = true,
            isConnected = true, // Even if catalog claims connected, user has NOT entered an API key!
            usableNow = true,
        ),
        CachedCatalogModelEntity(
            compositeId = "openai/gpt-4.1",
            providerId = "openai",
            providerName = "OpenAI",
            modelId = "gpt-4.1",
            modelName = "GPT-4.1",
            isFree = false,
            isConnected = false,
            usableNow = false,
            costInputPerMillion = 2.0,
            costOutputPerMillion = 8.0,
        ),
    )

    private fun savedProvider(
        id: String,
        name: String,
        openCodeProviderId: String,
        type: ProviderType = ProviderType.CUSTOM_OPENAI_COMPATIBLE,
        encryptedKey: String = "enc_valid_key",
    ) = ProviderConfigEntity(
        id = id,
        name = name,
        providerTypeId = type.id,
        openCodeProviderId = openCodeProviderId,
        encryptedApiKey = encryptedKey,
        maskedKeyHint = if (encryptedKey.isNotBlank()) "sk-...9999" else "",
        baseUrl = type.defaultBaseUrl.ifBlank { "https://api.example.com/v1" },
        modelId = "mix-zero",
        isDefault = true,
        createdAtMs = 1L,
        updatedAtMs = 1L,
    )

    @Test
    fun freshInstall_onlyOpenCodeFreeModelsAreVisibleAndUsable_neverOtherProvidersWithoutApiKey() {
        val catalog = sampleCatalog()

        val visible = ModelCatalogRepository.visibleModelsForUser(catalog, emptyList())
        val hidden = catalog.filterNot { ModelCatalogRepository.isUsableNow(it, emptyList()) }

        assertEquals(listOf("opencode/big-pickle"), visible.map { it.compositeId })
        assertEquals(
            listOf("opencode/zen-pro", "agnes-ai/agnes-free-1", "aihubmix/mix-zero", "openai/gpt-4.1"),
            hidden.map { it.compositeId },
        )

        // isFree remains a pure pricing fact, yet third-party free providers stay hidden without an API key
        assertEquals(3, catalog.count { it.isFree })
        assertTrue(catalog.first { it.providerId == "agnes-ai" }.isFree)
        assertFalse(ModelCatalogRepository.isUsableNow(catalog.first { it.providerId == "agnes-ai" }, emptyList()))
        assertFalse(ModelCatalogRepository.isUsableNow(catalog.first { it.providerId == "aihubmix" }, emptyList()))
        assertFalse(ModelCatalogRepository.isUsableNow(catalog.first { it.compositeId == "opencode/zen-pro" }, emptyList()))

        // First-run default picks OpenCode built-in free model
        val firstRunPick = ModelCatalogRepository.pickFirstRunFreeDefault(catalog, emptyList())
        assertNotNull(firstRunPick)
        assertEquals("opencode/big-pickle", firstRunPick?.compositeId)

        // If ONLY unconnected third-party models exist, first-run default MUST return null
        val onlyUnconnected = catalog.filterNot { it.providerId == "opencode" }
        assertNull(ModelCatalogRepository.pickFirstRunFreeDefault(onlyUnconnected, emptyList()))
        assertNull(
            ModelCatalogRepository.resolveEffectiveModelTarget(
                chatCatalogProviderId = null,
                chatCatalogModelId = null,
                chatSavedProviderId = null,
                projectOverride = null,
                defaultCatalogProviderId = "",
                defaultCatalogModelId = "",
                savedProviders = emptyList(),
                catalogModels = onlyUnconnected,
            )
        )
    }

    @Test
    fun enteringProviderApiKey_unlocksOnlyThatProvidersModelsAlongsideOpenCodeFree() {
        val catalog = sampleCatalog()
        val connectedAiHubMix = listOf(
            savedProvider(
                id = "prov-aihubmix",
                name = "AIHubMix",
                openCodeProviderId = "custom-aihubmix",
            )
        )

        val visible = ModelCatalogRepository.visibleModelsForUser(catalog, connectedAiHubMix)
        assertEquals(
            setOf("opencode/big-pickle", "aihubmix/mix-zero"),
            visible.map { it.compositeId }.toSet(),
        )
        assertFalse(ModelCatalogRepository.isUsableNow(catalog.first { it.providerId == "agnes-ai" }, connectedAiHubMix))
        assertFalse(ModelCatalogRepository.isUsableNow(catalog.first { it.providerId == "openai" }, connectedAiHubMix))

        // Provider requiring an API key with blank encrypted key MUST stay hidden
        val openAiNoKey = listOf(
            savedProvider(
                id = "prov-openai-empty",
                name = "OpenAI",
                openCodeProviderId = "openai",
                type = ProviderType.OPENAI,
                encryptedKey = "",
            )
        )
        assertFalse(ModelCatalogRepository.isUsableNow(catalog.first { it.providerId == "openai" }, openAiNoKey))
    }

    @Test
    fun homePicker_hidesAllOtherProvidersUntilApiKeyEntered_andUnlocksAfterApiKeySaved() {
        val catalog = sampleCatalog()
        var selectedModel: Pair<String, String>? = null
        val savedProvidersState = androidx.compose.runtime.mutableStateOf<List<ProviderConfigEntity>>(emptyList())

        composeRule.setContent {
            InfinityCodeTheme {
                ModelPickerSheet(
                    modelCatalogState = ModelCatalogUiState(models = catalog),
                    savedProviders = savedProvidersState.value,
                    projectTag = null,
                    onRefresh = {},
                    onSelectCatalogModel = { p, m -> selectedModel = p to m },
                    onSelectSavedProvider = {},
                    onOpenModelSettings = {},
                    onOpenProviders = {},
                    onOpenProjectTag = {},
                    onDismiss = {},
                )
            }
        }

        // Before entering any API key: ONLY the OpenCode free model is shown; no other providers appear
        composeRule.onNodeWithTag("picker_model_opencode_big-pickle").assertIsDisplayed().performClick()
        assertEquals("opencode" to "big-pickle", selectedModel)

        composeRule.onNodeWithTag("picker_section_needs_setup").assertDoesNotExist()
        composeRule.onNodeWithTag("picker_model_opencode_zen-pro").assertDoesNotExist()
        composeRule.onNodeWithTag("picker_model_agnes-ai_agnes-free-1").assertDoesNotExist()
        composeRule.onNodeWithTag("picker_model_aihubmix_mix-zero").assertDoesNotExist()
        composeRule.onNodeWithTag("picker_model_openai_gpt-4.1").assertDoesNotExist()

        // After entering OpenAI API key: OpenAI model appears alongside OpenCode free model; others stay hidden
        savedProvidersState.value = listOf(
            savedProvider(
                id = "prov-openai",
                name = "OpenAI",
                openCodeProviderId = "openai",
                type = ProviderType.OPENAI,
            )
        )
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("model_picker_all_chip").assertIsDisplayed()
        composeRule.onNodeWithTag("model_picker_lazy_list")
            .performScrollToNode(hasTestTag("picker_model_openai_gpt-4.1"))
        composeRule.onNodeWithTag("picker_model_openai_gpt-4.1").assertIsDisplayed().performClick()
        assertEquals("openai" to "gpt-4.1", selectedModel)
        composeRule.onNodeWithTag("picker_model_agnes-ai_agnes-free-1").assertDoesNotExist()
    }

    @Test
    fun modelSettings_onlyShowsOpenCodeFreeAndProvidersWithEnteredApiKeys() {
        val catalog = sampleCatalog()
        val connectedOpenAi = listOf(
            savedProvider(
                id = "prov-openai",
                name = "OpenAI",
                openCodeProviderId = "openai",
                type = ProviderType.OPENAI,
            )
        )

        composeRule.setContent {
            InfinityCodeTheme {
                ModelSettingsScreen(
                    uiState = ModelCatalogUiState(models = catalog),
                    savedProviders = connectedOpenAi,
                    onRefreshModels = {},
                    onSetDefaultModel = { _, _ -> },
                    onSetProjectOverride = { _, _, _, _ -> },
                    onClearProjectOverride = {},
                    onValidateAndSaveTypedModel = { _, _, _ -> },
                    onClearValidation = {},
                    onOpenProviders = {},
                    onBack = {},
                )
            }
        }

        // Only OpenCode free (1) + OpenAI with API key (1) = 2 visible models total; Free = 1
        composeRule.onNodeWithTag("model_settings_screen")
            .performScrollToNode(hasTestTag("model_filter_all_chip"))
        composeRule.onNodeWithText("All (2)").assertIsDisplayed()
        composeRule.onNodeWithText("Free (1)").assertIsDisplayed()

        composeRule.onNodeWithTag("model_settings_screen")
            .performScrollToNode(hasTestTag("model_group_opencode"))
        composeRule.onNodeWithTag("model_group_opencode").assertIsDisplayed()
        composeRule.onNodeWithTag("model_settings_screen")
            .performScrollToNode(hasTestTag("model_group_openai"))
        composeRule.onNodeWithTag("model_group_openai").assertIsDisplayed()

        // Unconfigured providers and paid OpenCode model NEVER appear
        composeRule.onNodeWithTag("model_group_agnes-ai").assertDoesNotExist()
        composeRule.onNodeWithTag("model_group_aihubmix").assertDoesNotExist()
        composeRule.onNodeWithTag("catalog_model_opencode_zen-pro").assertDoesNotExist()

        // Filter to Free -> keeps only OpenCode free model, hides paid OpenAI
        composeRule.onNodeWithTag("model_settings_screen")
            .performScrollToNode(hasTestTag("model_filter_free_chip"))
        composeRule.onNodeWithTag("model_filter_free_chip").performClick()
        composeRule.onNodeWithTag("model_group_openai").assertDoesNotExist()
        composeRule.onNodeWithTag("model_settings_screen")
            .performScrollToNode(hasTestTag("model_group_opencode"))
        composeRule.onNodeWithTag("model_group_opencode").assertIsDisplayed()
    }

    @Test
    fun providerSetupScreen_prefillsTargetedNeedsSetupProvider() {
        composeRule.setContent {
            InfinityCodeTheme {
                ProviderSetupScreen(
                    uiState = ProviderUiState(),
                    onTestConnection = {},
                    onSaveProvider = {},
                    onSetDefault = {},
                    onDeleteProvider = {},
                    onClearMessages = {},
                    onBack = {},
                    initialProviderId = "agnes-ai",
                    initialProviderName = "Agnes AI",
                )
            }
        }

        composeRule.onNodeWithText("Agnes AI").assertExists()
    }

    @Test
    fun providerSetupScreen_editsExistingSavedProviderInsteadOfCreatingAnother() {
        val existing = ProviderConfigEntity(
            id = "prov-deepseek",
            name = "DeepSeek Personal",
            providerTypeId = ProviderType.DEEPSEEK.id,
            openCodeProviderId = ProviderType.DEEPSEEK.openCodeProviderId,
            encryptedApiKey = "encrypted",
            maskedKeyHint = "sk-…1234",
            baseUrl = ProviderType.DEEPSEEK.defaultBaseUrl,
            modelId = "deepseek-chat",
            isDefault = false,
            createdAtMs = 1L,
            updatedAtMs = 1L,
        )

        composeRule.setContent {
            InfinityCodeTheme {
                ProviderSetupScreen(
                    uiState = ProviderUiState(providers = listOf(existing)),
                    onTestConnection = {},
                    onSaveProvider = {},
                    onSetDefault = {},
                    onDeleteProvider = {},
                    onClearMessages = {},
                    onBack = {},
                    initialProviderId = existing.id,
                    initialProviderName = existing.name,
                )
            }
        }

        composeRule.onNodeWithText("Edit Provider").assertExists()
        composeRule.onNodeWithTag("provider_name_input").assertTextContains("DeepSeek Personal")
        composeRule.onNodeWithTag("provider_api_key_input").assertExists()
        composeRule.onNodeWithText("API key (leave blank to keep existing key)").assertExists()
    }
}
