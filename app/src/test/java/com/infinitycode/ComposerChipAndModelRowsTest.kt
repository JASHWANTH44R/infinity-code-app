package com.infinitycode

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import com.infinitycode.data.ModelCatalogRepository
import com.infinitycode.data.db.CachedCatalogModelEntity
import com.infinitycode.data.db.ChatMessageEntity
import com.infinitycode.data.db.MessageRole
import com.infinitycode.data.db.ProviderConfigEntity
import com.infinitycode.data.db.ProviderType
import com.infinitycode.included.INCLUDED_PROVIDER_DISPLAY_NAME
import com.infinitycode.included.INCLUDED_PROVIDER_ID
import com.infinitycode.included.IncludedModel
import com.infinitycode.included.IncludedModels
import com.infinitycode.model.AppThemeMode
import com.infinitycode.model.OpenCodeLifecyclePhase
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.model.RuntimeHealthState
import com.infinitycode.ui.screens.HomeChatScreen
import com.infinitycode.ui.screens.ModelPickerSheet
import com.infinitycode.ui.screens.ModelSettingsScreen
import com.infinitycode.ui.theme.InfinityCodeTheme
import com.infinitycode.viewmodel.ChatScreenUiState
import com.infinitycode.viewmodel.ModelCatalogUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ComposerChipAndModelRowsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val adminId = "af9a712a-ffec-4a9c-8a43-8636c00b8945"

    private val readyHealth = RuntimeHealthState(
        isServiceRunning = true,
        isServerAlive = true,
        lifecyclePhase = OpenCodeLifecyclePhase.READY,
    )

    private val installedState = PersistedInstallState(
        linuxInstalled = true,
        openCodeInstalled = true,
        openCodeVersion = "2.4.5",
    )

    private val adminModel = CachedCatalogModelEntity(
        compositeId = "$INCLUDED_PROVIDER_ID/$adminId",
        providerId = INCLUDED_PROVIDER_ID,
        providerName = INCLUDED_PROVIDER_DISPLAY_NAME,
        modelId = adminId,
        modelName = "claude-opus-5-5",
        isFree = false,
        isConnected = true,
        usableNow = true,
        requiresApiKey = false,
        contextWindow = 1_000_000,
        maxOutputTokens = 32_768,
        supportsTools = true,
    )

    private val openCodeFree = CachedCatalogModelEntity(
        compositeId = "opencode/deepseek-v4.1-flash-free",
        providerId = "opencode",
        providerName = "OpenCode",
        modelId = "deepseek-v4.1-flash-free",
        modelName = "DeepSeek V4.1 Flash 1214 Free",
        isFree = true,
        isConnected = false,
        usableNow = true,
    )

    private val byokModel = CachedCatalogModelEntity(
        compositeId = "openai/gpt-4.1",
        providerId = "openai",
        providerName = "OpenAI",
        modelId = "gpt-4.1",
        modelName = "GPT-4.1",
        isFree = false,
        isConnected = true,
        usableNow = true,
    )

    private val savedOpenAi = ProviderConfigEntity(
        id = "prov-openai",
        name = "OpenAI",
        providerTypeId = ProviderType.OPENAI.id,
        openCodeProviderId = "openai",
        encryptedApiKey = "enc_key",
        maskedKeyHint = "sk-...1234",
        baseUrl = "",
        modelId = "gpt-4.1",
        isDefault = false,
        createdAtMs = 1L,
        updatedAtMs = 1L,
    )

    @Test
    fun resolveEffectiveModelTarget_exposesActualModelDisplayNameForAllThreeModelTypes() {
        val catalog = listOf(adminModel, openCodeFree, byokModel)
        val included = listOf(
            IncludedModel(
                id = adminId,
                displayName = "claude-opus-5-5",
                enabled = true,
                dailyTokenQuotaPerUser = 500_000,
            )
        )
        val adminResolved = ModelCatalogRepository.resolveEffectiveModelTarget(
            chatCatalogProviderId = INCLUDED_PROVIDER_ID,
            chatCatalogModelId = adminId,
            chatSavedProviderId = null,
            projectOverride = null,
            defaultCatalogProviderId = "",
            defaultCatalogModelId = "",
            savedProviders = emptyList(),
            catalogModels = catalog,
            includedModels = included,
        )
        assertEquals("claude-opus-5-5", adminResolved?.modelDisplayName)
        assertTrue(adminResolved?.displayLabel?.contains("claude-opus-5-5") == true)
        assertNotEquals(adminResolved?.modelDisplayName, INCLUDED_PROVIDER_DISPLAY_NAME)

        val freeResolved = ModelCatalogRepository.resolveEffectiveModelTarget(
            chatCatalogProviderId = "opencode",
            chatCatalogModelId = "deepseek-v4.1-flash-free",
            chatSavedProviderId = null,
            projectOverride = null,
            defaultCatalogProviderId = "",
            defaultCatalogModelId = "",
            savedProviders = emptyList(),
            catalogModels = catalog,
        )
        assertEquals("DeepSeek V4.1 Flash 1214 Free", freeResolved?.modelDisplayName)
        assertNotEquals("OpenCode", freeResolved?.modelDisplayName)

        val byokResolved = ModelCatalogRepository.resolveEffectiveModelTarget(
            chatCatalogProviderId = "openai",
            chatCatalogModelId = "gpt-4.1",
            chatSavedProviderId = null,
            projectOverride = null,
            defaultCatalogProviderId = "",
            defaultCatalogModelId = "",
            savedProviders = listOf(savedOpenAi),
            catalogModels = catalog,
        )
        assertEquals("GPT-4.1", byokResolved?.modelDisplayName)
        assertNotEquals("OpenAI", byokResolved?.modelDisplayName)

        // Even if the catalog entry is temporarily missing, an admin model resolves to its
        // admin displayName rather than the group label or raw UUID.
        val adminMissingCatalog = ModelCatalogRepository.resolveEffectiveModelTarget(
            chatCatalogProviderId = INCLUDED_PROVIDER_ID,
            chatCatalogModelId = adminId,
            chatSavedProviderId = null,
            projectOverride = null,
            defaultCatalogProviderId = "",
            defaultCatalogModelId = "",
            savedProviders = emptyList(),
            catalogModels = emptyList(),
            includedModels = included,
        )
        assertEquals("claude-opus-5-5", adminMissingCatalog?.modelDisplayName)
    }

    @Test
    fun composerChip_showsSelectedModelNameOnly_forAdminOpenCodeAndByok_andLongPressShowsFullName() {
        val activeMessage = ChatMessageEntity(
            id = "m1",
            chatLocalId = "chat_1",
            role = MessageRole.ASSISTANT.value,
            content = "Hello",
            createdAtMs = 1L,
        )
        var chatState by mutableStateOf(
            ChatScreenUiState(
                activeChatId = "chat_1",
                messages = listOf(activeMessage),
                selectedCatalogProviderId = INCLUDED_PROVIDER_ID,
                selectedCatalogModelId = adminId,
                activeModelDisplayLabel = "$INCLUDED_PROVIDER_DISPLAY_NAME · claude-opus-5-5",
                activeModelName = "claude-opus-5-5",
            )
        )
        composeRule.setContent {
            InfinityCodeTheme(themeMode = AppThemeMode.LIGHT) {
                HomeChatScreen(
                    persistedState = installedState,
                    runtimeHealth = readyHealth,
                    chatState = chatState,
                    providers = emptyList(),
                    onComposerChange = {},
                    onVoiceResult = {},
                    onAttachFile = {},
                    onRemoveAttachment = {},
                    onSetProjectTag = {},
                    onSelectProvider = {},
                    onOpenProviderSetup = {},
                    onStartOpenCodeServer = {},
                    onSend = {},
                    onStop = {},
                    onRetry = {},
                    onRegenerate = {},
                    onContinueInNewSession = {},
                )
            }
        }
        composeRule.onNodeWithText("claude-opus-5-5").assertIsDisplayed()
        composeRule.onNodeWithText("$INCLUDED_PROVIDER_DISPLAY_NAME · claude-opus-5-5").assertDoesNotExist()

        // Tapping the chip opens the picker; long-press opens the full model name dialog.
        composeRule.onNodeWithTag("composer_provider_selector").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("full_model_name_dialog").assertIsDisplayed()
        composeRule.onNodeWithText(claudeRawId()).assertIsDisplayed()
        composeRule.onNodeWithText("Close").performClick()
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            chatState = chatState.copy(
                selectedCatalogProviderId = "opencode",
                selectedCatalogModelId = "deepseek-v4.1-flash-free",
                activeModelDisplayLabel = "OpenCode · DeepSeek V4.1 Flash 1214 Free",
                activeModelName = "DeepSeek V4.1 Flash 1214 Free",
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("DeepSeek V4.1 Flash 1214 Free").assertIsDisplayed()
        composeRule.onNodeWithText("OpenCode · DeepSeek V4.1 Flash 1214 Free").assertDoesNotExist()

        composeRule.runOnIdle {
            chatState = chatState.copy(
                selectedCatalogProviderId = "openai",
                selectedCatalogModelId = "gpt-4.1",
                activeModelDisplayLabel = "OpenAI · GPT-4.1",
                activeModelName = "GPT-4.1",
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("GPT-4.1").assertIsDisplayed()
        composeRule.onNodeWithText("OpenAI · GPT-4.1").assertDoesNotExist()
    }

    private fun claudeRawId(): String = "$INCLUDED_PROVIDER_ID/$adminId"

    @Test
    fun modelSettings_groupHeader_keepsCountVisibleAtLargeFontAndLongLabels() {
        val longNameAdmin = adminModel.copy(
            modelName = "Very long admin display name for claude opus that should truncate cleanly without hiding the count",
        )
        val catalog = listOf(longNameAdmin, openCodeFree)
        val included = listOf(
            IncludedModel(
                id = adminId,
                displayName = longNameAdmin.modelName,
                enabled = true,
                dailyTokenQuotaPerUser = 500_000,
                contextWindow = 1_000_000,
                supportsTools = true,
            )
        )
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 1.5f)) {
                InfinityCodeTheme(themeMode = AppThemeMode.LIGHT) {
                    ModelSettingsScreen(
                        uiState = ModelCatalogUiState(
                            models = catalog,
                            includedModels = included,
                            defaultCatalogProviderId = INCLUDED_PROVIDER_ID,
                            defaultCatalogModelId = adminId,
                        ),
                        savedProviders = emptyList(),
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
        }
        composeRule.onNodeWithTag("model_settings_screen")
            .performScrollToNode(hasTestTag("model_group_infinity-included"))
        val rootRight = composeRule.onRoot().getUnclippedBoundsInRoot().right
        val includedLabel = composeRule.onNodeWithTag("model_group_label_$INCLUDED_PROVIDER_ID")
            .assertIsDisplayed()
            .assertTextEquals(INCLUDED_PROVIDER_DISPLAY_NAME)
            .getUnclippedBoundsInRoot()
        val includedCount = composeRule.onNodeWithTag("model_group_count_$INCLUDED_PROVIDER_ID")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue("count must stay inside screen: ${includedCount.right} <= $rootRight", includedCount.right <= rootRight)
        assertTrue("label must not overlap count", includedLabel.right <= includedCount.left)

        composeRule.onNodeWithTag("model_settings_screen")
            .performScrollToNode(hasTestTag("model_group_opencode"))
        val openCodeCount = composeRule.onNodeWithTag("model_group_count_opencode")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue("OpenCode count must stay inside screen", openCodeCount.right <= rootRight)
    }

    @Test
    fun pickerSheet_usesInfinityModelsLabelEverywhere_andNeverOldGroupLabel() {
        val included = listOf(
            IncludedModel(
                id = adminId,
                displayName = "claude-opus-5-5",
                enabled = true,
                dailyTokenQuotaPerUser = 500_000,
                contextWindow = 1_000_000,
            )
        )
        composeRule.setContent {
            InfinityCodeTheme(themeMode = AppThemeMode.LIGHT) {
                ModelPickerSheet(
                    modelCatalogState = ModelCatalogUiState(
                        models = listOf(adminModel, openCodeFree),
                        includedModels = included,
                        defaultCatalogProviderId = INCLUDED_PROVIDER_ID,
                        defaultCatalogModelId = adminId,
                    ),
                    savedProviders = emptyList(),
                    projectTag = null,
                    defaultProviderId = INCLUDED_PROVIDER_ID,
                    defaultModelId = adminId,
                    onRefresh = {},
                    onSelectCatalogModel = { _, _ -> },
                    onSelectSavedProvider = {},
                    onOpenModelSettings = {},
                    onOpenProviders = {},
                    onOpenProjectTag = {},
                    onDismiss = {},
                )
            }
        }
        assertEquals("Infinity Models", INCLUDED_PROVIDER_DISPLAY_NAME)
        composeRule.onNodeWithText("Infinity Models (1)").assertIsDisplayed()
        composeRule.onNodeWithText("INFINITY MODELS").assertIsDisplayed()
        composeRule.onNodeWithText("Infinity Models · 500K tokens/day", substring = true).assertExists()
        composeRule.onNodeWithText("Included with your account (1)").assertDoesNotExist()
        composeRule.onNodeWithText("INCLUDED WITH YOUR ACCOUNT").assertDoesNotExist()
        composeRule.onAllNodesWithText("Included with your account", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("infinity-included", substring = true).assertCountEquals(0)
    }

    @Test
    fun modelSettings_rows_showOnlyRealMetadata_andAllRowsHaveSetDefaultAction() {
        val included = listOf(
            IncludedModel(
                id = adminId,
                displayName = "claude-opus-5-5",
                enabled = true,
                dailyTokenQuotaPerUser = 500_000,
                contextWindow = 1_000_000,
                maxOutputTokens = 32_768,
                supportsTools = true,
                status = "active",
            )
        )
        val catalog = IncludedModels.mergeCatalog(
            base = listOf(
                openCodeFree.copy(
                    contextWindow = 200_000,
                    maxOutputTokens = 16_384,
                    supportsTools = true,
                ),
                byokModel,
            ),
            included = included,
        )
        composeRule.setContent {
            InfinityCodeTheme(themeMode = AppThemeMode.LIGHT) {
                ModelSettingsScreen(
                    uiState = ModelCatalogUiState(
                        models = catalog,
                        includedModels = included,
                        defaultCatalogProviderId = INCLUDED_PROVIDER_ID,
                        defaultCatalogModelId = adminId,
                    ),
                    savedProviders = listOf(savedOpenAi),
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
        composeRule.onNodeWithTag("model_settings_screen")
            .performScrollToNode(hasTestTag("catalog_model_${INCLUDED_PROVIDER_ID}_$adminId"))
        composeRule.onNodeWithTag("set_default_btn_${INCLUDED_PROVIDER_ID}_$adminId").assertIsDisplayed()
        composeRule.onNodeWithText("$INCLUDED_PROVIDER_DISPLAY_NAME · 500K tokens/day").assertExists()
        composeRule.onNodeWithText("Context: 1,000,000").assertExists()
        composeRule.onNodeWithText("Max out: 32,768").assertExists()
        composeRule.onAllNodesWithText("Tools").assertCountEquals(2)
        composeRule.onNodeWithText("Status: active").assertExists()

        composeRule.onNodeWithTag("model_settings_screen")
            .performScrollToNode(hasTestTag("catalog_model_opencode_deepseek-v4.1-flash-free"))
        composeRule.onNodeWithTag("set_default_btn_opencode_deepseek-v4.1-flash-free").assertIsDisplayed()
        composeRule.onNodeWithText("Context: 200,000").assertExists()
        composeRule.onNodeWithText("Max out: 16,384").assertExists()

        composeRule.onNodeWithTag("model_settings_screen")
            .performScrollToNode(hasTestTag("catalog_model_openai_gpt-4.1"))
        composeRule.onNodeWithTag("set_default_btn_openai_gpt-4.1").assertIsDisplayed()
    }
}
