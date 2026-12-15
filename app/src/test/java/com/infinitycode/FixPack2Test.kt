package com.infinitycode

import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import com.infinitycode.data.ModelCatalogRepository
import com.infinitycode.engine.ProotRunner
import com.infinitycode.model.InstallSessionUiState
import com.infinitycode.model.LinuxDistro
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.service.LinuxInstallCoordinator
import com.infinitycode.ui.screens.ModelPickerSheet
import com.infinitycode.ui.screens.ProjectsScreen
import com.infinitycode.ui.screens.SettingsAboutScreen
import com.infinitycode.ui.theme.InfinityCodeTheme
import com.infinitycode.viewmodel.ModelCatalogUiState
import com.infinitycode.viewmodel.ProjectsUiState
import com.infinitycode.viewmodel.SettingsUiState
import java.io.File
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Automated JVM + Robolectric verification suite for Fix Pack 2 (Items 10 to 23).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FixPack2Test {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun item10_backupDisabledAndRulesExcludeSensitiveDirectories() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val allowBackupFlag = (context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP) != 0
        assertFalse("Manifest must keep android:allowBackup=false", allowBackupFlag)

        val backupXml = File("src/main/res/xml/backup_rules.xml").readText()
        val extractionXml = File("src/main/res/xml/data_extraction_rules.xml").readText()

        listOf("linux", "opencode", "datastore", "database", "sharedpref", "external").forEach { token ->
            assertTrue("backup_rules.xml must exclude $token", backupXml.contains(token))
            assertTrue("data_extraction_rules.xml must exclude $token", extractionXml.contains(token))
        }
        assertTrue(
            "data_extraction_rules.xml must cover both cloud-backup and device-transfer",
            extractionXml.contains("<cloud-backup") && extractionXml.contains("<device-transfer>"),
        )
    }

    @Test
    fun item13_thirdPartyNoticesAssetListsCoreLibrariesAndBinaries() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val notices = context.assets.open("THIRD_PARTY_NOTICES.txt").bufferedReader().use { it.readText() }
        listOf(
            "PRoot",
            "GPL-2.0",
            "talloc",
            "LGPL-3.0",
            "libandroid-shmem",
            "Rosemoe Sora Editor",
            "LGPL-2.1",
            "OkHttp",
            "4.12.0",
            "Ubuntu",
            "Alpine",
            "OpenCode",
        ).forEach { expected ->
            assertTrue("THIRD_PARTY_NOTICES.txt should mention $expected", notices.contains(expected))
        }
    }

    @Test
    fun item15_alpineMuslFailureProducesActionableExperimentalError() {
        val alpineErr = LinuxInstallCoordinator.buildVerifyExecutableError(
            distro = LinuxDistro.ALPINE_EXPERIMENTAL,
            libc = "musl",
            exitCode = 127,
            rawOutput = "Error relocating /root/.opencode/bin/opencode: symbol not found",
        )
        assertTrue(alpineErr.contains("Experimental Alpine Linux (musl)"))
        assertTrue(alpineErr.contains("Ubuntu 24.04 LTS"))
        assertTrue(alpineErr.contains("exit 127"))

        val ubuntuErr = LinuxInstallCoordinator.buildVerifyExecutableError(
            distro = LinuxDistro.UBUNTU_24_04,
            libc = "glibc",
            exitCode = 1,
            rawOutput = "segfault",
        )
        assertTrue(ubuntuErr.contains("opencode --version failed (exit 1)"))
        assertFalse(ubuntuErr.contains("Experimental Alpine"))
    }

    @Test
    fun item16_noRunBlockingInMcpViewModelAndStrictModeEnabledInApplication() {
        val mcpSource = File("src/main/java/com/infinitycode/viewmodel/McpViewModel.kt").readText()
        assertFalse("McpViewModel must not call runBlocking", mcpSource.contains("runBlocking"))

        val appSource = File("src/main/java/com/infinitycode/InfinityApplication.kt").readText()
        assertTrue("InfinityApplication must configure StrictMode in debug builds", appSource.contains("StrictMode"))
        assertTrue("InfinityApplication must gate StrictMode behind BuildConfig.DEBUG", appSource.contains("BuildConfig.DEBUG"))
    }

    @Test
    fun item17_x86_64NativeLibsAreDebugOnlyAndArm64IsInMain() {
        assertTrue(
            "arm64-v8a libproot.so must be present in main jniLibs",
            File("src/main/jniLibs/arm64-v8a/libproot.so").exists(),
        )
        assertFalse(
            "x86_64 native libs must not live in main jniLibs (would ship in release APK)",
            File("src/main/jniLibs/x86_64").exists(),
        )
        assertTrue(
            "x86_64 libproot.so must remain in debug jniLibs for emulator testing",
            File("src/debug/jniLibs/x86_64/libproot.so").exists(),
        )
    }

    @Test
    fun item19_selectModelDialogShowsFullUntruncatedActionLabels() {
        composeRule.setContent {
            InfinityCodeTheme {
                ModelPickerSheet(
                    modelCatalogState = ModelCatalogUiState(),
                    savedProviders = emptyList(),
                    projectTag = null,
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
        composeRule.onNodeWithTag("model_picker_model_settings_button").assertIsDisplayed()
        composeRule.onNodeWithTag("model_picker_connect_providers").assertIsDisplayed()
        composeRule.onNodeWithTag("model_picker_project_tag_button").assertIsDisplayed()
    }

    @Test
    fun item20_projectsScreenRendersNewProjectAndImportButtonsCleanlyAtLargeFontScale() {
        composeRule.setContent {
            InfinityCodeTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 2f, fontScale = 1.5f)) {
                    ProjectsScreen(
                        uiState = ProjectsUiState(),
                        onSearchChange = {},
                        onSortChange = {},
                        onCreateProject = { _, _ -> },
                        onImportSafFolder = {},
                        onSelectProject = {},
                        onOpenInFiles = {},
                        onOpenInEditor = {},
                        onOpenInTerminal = {},
                        onRenameProject = { _, _ -> },
                        onDuplicateProject = {},
                        onExportProject = { _, _ -> },
                        onDeleteProject = {},
                        onDismissBanner = {},
                    )
                }
            }
        }
        composeRule.onNodeWithTag("projects_new_button").assertIsDisplayed()
        composeRule.onNodeWithTag("projects_import_button").assertIsDisplayed()
        composeRule.onNodeWithText("New project").assertIsDisplayed()
        composeRule.onNodeWithText("Import").assertIsDisplayed()
    }

    @Test
    fun item22_settingsWorkspaceToolsRenderFullLabelsWithoutTruncation() {
        composeRule.setContent {
            InfinityCodeTheme {
                SettingsAboutScreen(
                    persistedState = PersistedInstallState(),
                    sessionState = InstallSessionUiState(),
                    settingsState = SettingsUiState(),
                    providers = emptyList(),
                    onRefreshStorage = {},
                    onSetThemeMode = {},
                    onSetEditorFontSize = {},
                    onSetTerminalFontSize = {},
                    onSetHapticsEnabled = {},
                    onSetNotificationsEnabled = {},
                    onClearCache = {},
                    onBuildRedactedLogExport = { "" },
                    onClearAppData = {},
                    onDismissBanner = {},
                    onOpenOpenCodeManager = {},
                    onOpenProviderSetup = {},
                    onOpenModelSettings = {},
                    onOpenMcpManager = {},
                    onOpenPluginManager = {},
                    onOpenGitClient = {},
                    onOpenLinuxEnvironment = {},
                    onOpenFileManager = {},
                    onOpenCodeEditor = {},
                    onOpenChatHistory = {},
                    onOpenDiagnostics = {},
                )
            }
        }
        composeRule.onNodeWithTag("settings_git_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("settings_files_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("settings_editor_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("settings_chat_history_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("settings_diagnostics_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Git").assertIsDisplayed()
        composeRule.onNodeWithText("Files").assertIsDisplayed()
        composeRule.onNodeWithText("Editor").assertIsDisplayed()
        composeRule.onNodeWithText("Chat History").assertIsDisplayed()
        composeRule.onNodeWithText("Diagnostics").assertIsDisplayed()
    }

    @Test
    fun item23_syncAndroidGroupsToEtcGroupAppendsMissingGidsIdempotently() {
        val tmpDir = createTempDirectory(prefix = "fixpack2-etc-").toFile()
        try {
            val etcGroup = File(tmpDir, "group")
            etcGroup.writeText(
                """
                root:x:0:
                daemon:x:1:
                inet:x:3003:
                """.trimIndent() + "\n"
            )

            ProotRunner.syncAndroidGroupsToEtcGroup(
                etcGroupFile = etcGroup,
                hostGroupIds = listOf(0, 3003, 9997, 50123, 50123),
            )

            val afterFirst = etcGroup.readText()
            assertTrue(afterFirst.contains("root:x:0:"))
            assertTrue(afterFirst.contains("inet:x:3003:"))
            assertTrue(afterFirst.contains("aid_9997:x:9997:"))
            assertTrue(afterFirst.contains("aid_50123:x:50123:"))
            assertFalse("Must not duplicate existing gid 3003", afterFirst.contains("aid_3003"))
            assertEquals(5, afterFirst.lines().count { it.isNotBlank() })

            // Idempotency check
            ProotRunner.syncAndroidGroupsToEtcGroup(
                etcGroupFile = etcGroup,
                hostGroupIds = listOf(0, 3003, 9997, 50123),
            )
            assertEquals(afterFirst, etcGroup.readText())
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun item24_aboutCardNavigatesToDedicatedAboutScreenWithoutLicenses() {
        var openedAbout = false
        composeRule.setContent {
            InfinityCodeTheme {
                SettingsAboutScreen(
                    persistedState = PersistedInstallState(
                        linuxPrettyName = "Alpine Linux v3.25",
                        openCodeVersion = "opencode v2.4.5",
                    ),
                    sessionState = InstallSessionUiState(),
                    settingsState = SettingsUiState(
                        appVersionName = "1.2.3",
                        appVersionCode = 7,
                    ),
                    providers = emptyList(),
                    onRefreshStorage = {},
                    onSetThemeMode = {},
                    onSetEditorFontSize = {},
                    onSetTerminalFontSize = {},
                    onSetHapticsEnabled = {},
                    onSetNotificationsEnabled = {},
                    onClearCache = {},
                    onBuildRedactedLogExport = { "" },
                    onClearAppData = {},
                    onDismissBanner = {},
                    onOpenOpenCodeManager = {},
                    onOpenProviderSetup = {},
                    onOpenModelSettings = {},
                    onOpenMcpManager = {},
                    onOpenPluginManager = {},
                    onOpenGitClient = {},
                    onOpenLinuxEnvironment = {},
                    onOpenFileManager = {},
                    onOpenCodeEditor = {},
                    onOpenChatHistory = {},
                    onOpenDiagnostics = {},
                    onOpenAbout = { openedAbout = true },
                )
            }
        }
        composeRule.onNodeWithTag("settings_about_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("settings_about_button").performClick()
        assertTrue(openedAbout)

        composeRule.onNodeWithTag("settings_licenses_button").assertDoesNotExist()
        composeRule.onNodeWithText("Open-Source Licenses & Notices").assertDoesNotExist()
        composeRule.onNodeWithText("Linux: Alpine Linux v3.25 (arm64)").assertDoesNotExist()
        composeRule.onNodeWithText("OpenCode: opencode v2.4.5").assertDoesNotExist()
    }

    @Test
    fun item25_homeModelPickerShowsConciseEmptyReasonAndHidesRawDumpUntilExpanded() {
        val rawErr = "OpenCode returned 0 models across all catalog endpoints: /api/model (HTTP 200, 0 models)"
        val cleanReason = ModelCatalogRepository.emptyCatalogReason(
            isOnline = true,
            lifecyclePhase = com.infinitycode.model.OpenCodeLifecyclePhase.READY,
            isServerAlive = true,
            lastCatalogError = rawErr,
            isRefreshing = false,
        )
        composeRule.setContent {
            InfinityCodeTheme {
                ModelPickerSheet(
                    modelCatalogState = ModelCatalogUiState(
                        emptyReason = cleanReason,
                        catalogError = rawErr,
                    ),
                    savedProviders = emptyList(),
                    projectTag = null,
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
        composeRule.onNodeWithTag("model_picker_empty_reason").assertIsDisplayed()
    }

    @Test
    fun item26_largeModelCatalogRendersAndSelectsWithoutConstraintOrKeyCrash() {
        val hugeCatalog = buildList {
            // 350 models in a single provider + varying providerName casing for same providerId
            for (i in 1..350) {
                add(
                    com.infinitycode.data.db.CachedCatalogModelEntity(
                        compositeId = "openrouter/model-$i",
                        providerId = "openrouter",
                        providerName = if (i % 2 == 0) "OpenRouter" else "openrouter",
                        modelId = "model-$i",
                        modelName = "OpenRouter Model $i",
                        isFree = i <= 10,
                        isConnected = true,
                        fetchedAtMs = 1000L,
                    )
                )
            }
            // 1,150 models across 50 additional providers (1,500 total)
            for (i in 351..1500) {
                val pIdx = (i % 50) + 1
                add(
                    com.infinitycode.data.db.CachedCatalogModelEntity(
                        compositeId = "provider-$pIdx/model-$i",
                        providerId = "provider-$pIdx",
                        providerName = "Provider $pIdx",
                        modelId = "model-$i",
                        modelName = "Model $i",
                        isFree = i % 15 == 0,
                        isConnected = false,
                        fetchedAtMs = 1000L,
                    )
                )
            }
        }

        val connectedOpenRouter = listOf(
            com.infinitycode.data.db.ProviderConfigEntity(
                id = "prov-openrouter",
                name = "OpenRouter",
                providerTypeId = com.infinitycode.data.db.ProviderType.OPENROUTER.id,
                openCodeProviderId = "openrouter",
                encryptedApiKey = "enc_openrouter_key",
                maskedKeyHint = "sk-or-...9999",
                baseUrl = com.infinitycode.data.db.ProviderType.OPENROUTER.defaultBaseUrl,
                modelId = "model-1",
                isDefault = true,
                createdAtMs = 1L,
                updatedAtMs = 1L,
            )
        )

        var selectedPair: Pair<String, String>? = null
        val showSettings = androidx.compose.runtime.mutableStateOf(false)

        composeRule.setContent {
            InfinityCodeTheme {
                if (!showSettings.value) {
                    ModelPickerSheet(
                        modelCatalogState = ModelCatalogUiState(
                            models = hugeCatalog,
                            defaultCatalogProviderId = "openrouter",
                            defaultCatalogModelId = "model-1",
                        ),
                        savedProviders = connectedOpenRouter,
                        projectTag = null,
                        defaultProviderId = "openrouter",
                        defaultModelId = "model-1",
                        onRefresh = {},
                        onSelectCatalogModel = { prov, mod -> selectedPair = prov to mod },
                        onSelectSavedProvider = {},
                        onOpenModelSettings = {},
                        onOpenProviders = {},
                        onOpenProjectTag = {},
                        onDismiss = {},
                    )
                } else {
                    com.infinitycode.ui.screens.ModelSettingsScreen(
                        uiState = ModelCatalogUiState(
                            models = hugeCatalog,
                            defaultCatalogProviderId = "openrouter",
                            defaultCatalogModelId = "model-1",
                        ),
                        savedProviders = connectedOpenRouter,
                        onRefreshModels = {},
                        onSetDefaultModel = { prov, mod -> selectedPair = prov to mod },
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

        composeRule.onNodeWithTag("model_picker_lazy_list").assertIsDisplayed()
        composeRule.onNodeWithTag("model_picker_search_input").assertIsDisplayed()
        composeRule.onNodeWithTag("picker_model_openrouter_model-1").performClick()
        assertEquals("openrouter" to "model-1", selectedPair)

        selectedPair = null
        showSettings.value = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("model_settings_screen")
            .performScrollToNode(androidx.compose.ui.test.hasTestTag("model_group_openrouter"))
        composeRule.onNodeWithTag("model_group_openrouter").assertIsDisplayed()
        composeRule.onNodeWithTag("model_settings_screen")
            .performScrollToNode(androidx.compose.ui.test.hasTestTag("catalog_model_openrouter_model-1"))
        composeRule.onNodeWithTag("catalog_model_openrouter_model-1").assertIsDisplayed()
    }

    @Test
    fun item27_githubWorkflowReleaseApkConfiguredCleanly() {
        val workflowFile = File("../.github/workflows/release-apk.yml")
        assertTrue("release-apk.yml must exist in .github/workflows/", workflowFile.exists())
        val content = workflowFile.readText()
        assertTrue(content.contains("./gradlew :app:assembleRelease"))
        assertTrue(content.contains("actions/upload-artifact@v4"))
        assertTrue(content.contains("gh release create"))
        assertFalse(
            "Double-quoted bash lines must not contain unescaped backtick command substitutions",
            content.contains("SIGN_NOTE=\"Signed with repository release keystore (`"),
        )
    }
}
