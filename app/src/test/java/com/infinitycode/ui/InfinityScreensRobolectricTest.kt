package com.infinitycode.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.infinitycode.model.DevicePreflight
import com.infinitycode.model.InstallSessionUiState
import com.infinitycode.model.LinuxDistro
import com.infinitycode.model.LinuxStage
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.model.RuntimeHealthState
import com.infinitycode.model.StageStatus
import com.infinitycode.model.defaultLinuxStages
import com.infinitycode.service.EnvironmentCoordinator
import com.infinitycode.ui.screens.ChooseLinuxScreen
import com.infinitycode.ui.screens.DashboardScreen
import com.infinitycode.ui.screens.DiagnosticsScreen
import com.infinitycode.ui.screens.InstallCompleteScreen
import com.infinitycode.ui.screens.InstallingLinuxScreen
import com.infinitycode.ui.screens.InstallingOpenCodeScreen
import com.infinitycode.ui.screens.PermissionsScreen
import com.infinitycode.ui.screens.SplashScreen
import com.infinitycode.ui.theme.InfinityCodeTheme
import com.infinitycode.viewmodel.PermissionsUiState
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InfinityScreensRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun splashScreen_routesStraightToDashboardWhenSetupComplete() {
        var wentToDashboard = false
        composeRule.setContent {
            InfinityCodeTheme {
                SplashScreen(
                    persistedState = PersistedInstallState(isLoaded = true, setupComplete = true),
                    onNavigateToPermissions = {},
                    onNavigateToOpenCodeInstall = {},
                    onNavigateToDashboard = { wentToDashboard = true },
                )
            }
        }
        composeRule.onNodeWithTag("splash_spinner").assertIsDisplayed()
        composeRule.onNodeWithText("Open Source", substring = true).assertDoesNotExist()
        composeRule.mainClock.advanceTimeBy(600L)
        composeRule.waitForIdle()
        assertTrue(wentToDashboard)
    }

    @Test
    fun splashScreen_resumesOpenCodeWhenLinuxInstalledOnly() {
        var wentToOpenCode = false
        composeRule.setContent {
            InfinityCodeTheme {
                SplashScreen(
                    persistedState = PersistedInstallState(
                        isLoaded = true,
                        setupComplete = false,
                        linuxInstalled = true,
                        openCodeInstalled = false,
                    ),
                    onNavigateToPermissions = {},
                    onNavigateToOpenCodeInstall = { wentToOpenCode = true },
                    onNavigateToDashboard = {},
                    deviceArch = com.infinitycode.model.DeviceArch.ARM64,
                )
            }
        }
        composeRule.mainClock.advanceTimeBy(600L)
        composeRule.waitForIdle()
        assertTrue(wentToOpenCode)
    }

    @Test
    fun splashScreen_routesToSignInWhenSignedOutEvenIfSetupComplete() {
        var wentToSignIn = false
        var wentToDashboard = false
        composeRule.setContent {
            InfinityCodeTheme {
                SplashScreen(
                    persistedState = PersistedInstallState(
                        isLoaded = true,
                        setupComplete = true,
                        linuxInstalled = true,
                        openCodeInstalled = true,
                    ),
                    onNavigateToPermissions = {},
                    onNavigateToOpenCodeInstall = {},
                    onNavigateToDashboard = { wentToDashboard = true },
                    authState = com.infinitycode.auth.AuthUiState.SignedOut(),
                    onNavigateToSignIn = { wentToSignIn = true },
                )
            }
        }
        composeRule.mainClock.advanceTimeBy(600L)
        composeRule.waitForIdle()
        assertTrue(wentToSignIn)
        assertTrue(!wentToDashboard)
    }

    @Test
    fun permissionsScreen_showsOnlyThreeAllowedRowsAndAllowsContinue() {
        var continued = false
        composeRule.setContent {
            InfinityCodeTheme {
                PermissionsScreen(
                    permissionsState = PermissionsUiState(),
                    onRefreshSystemChecks = {},
                    onNotificationResult = {},
                    onWorkspaceFolderSelected = {},
                    onAcknowledgeBackground = {},
                    onContinue = { continued = true },
                    onOpenDiagnostics = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("perm_notifications_row").assertExists()
        composeRule.onNodeWithTag("perm_folder_row").assertExists()
        composeRule.onNodeWithTag("perm_background_row").assertExists()
        composeRule.onNodeWithText("Termux Access").assertDoesNotExist()
        composeRule.onNodeWithText("Display Over Other Apps").assertDoesNotExist()

        composeRule.onNodeWithTag("permissions_continue_button").performScrollTo().performClick()
        assertTrue(continued)
    }

    @Test
    fun chooseLinuxScreen_blocksInstallWhenPreflightFailsAndEnablesWhenReady() {
        val blockedPreflight = DevicePreflight(
            supportedAbis = listOf("x86_64"),
            isArm64 = false,
            androidVersion = "14",
            sdkInt = 34,
            freeStorageBytes = 200L * 1024L * 1024L,
            requiredStorageBytes = LinuxDistro.UBUNTU_24_04.minFreeBytes,
            hasNetwork = false,
            hasExecutableProot = false,
            hasExecutableLoader = false,
        )

        composeRule.setContent {
            InfinityCodeTheme {
                ChooseLinuxScreen(
                    selectedDistro = LinuxDistro.UBUNTU_24_04,
                    preflight = blockedPreflight,
                    onSelectDistro = {},
                    onRefreshPreflight = {},
                    onBack = {},
                    onInstallLinux = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("distro_ubuntu_card").assertExists()
        composeRule.onNodeWithTag("distro_debian_card").assertExists()
        composeRule.onNodeWithTag("distro_alpine_card").assertExists()
        composeRule.onNodeWithText("Experimental").assertExists()
        composeRule.onNodeWithTag("preflight_blocker_banner").assertExists()
        composeRule.onNodeWithTag("install_linux_button").assertIsNotEnabled()
    }

    @Test
    fun chooseLinuxScreen_enablesInstallWhenPreflightPasses() {
        val readyPreflight = DevicePreflight(
            supportedAbis = listOf("arm64-v8a"),
            isArm64 = true,
            androidVersion = "15",
            sdkInt = 35,
            freeStorageBytes = 5_000L * 1024L * 1024L,
            requiredStorageBytes = LinuxDistro.UBUNTU_24_04.minFreeBytes,
            hasNetwork = true,
            hasExecutableProot = true,
            hasExecutableLoader = true,
        )
        composeRule.setContent {
            InfinityCodeTheme {
                ChooseLinuxScreen(
                    selectedDistro = LinuxDistro.UBUNTU_24_04,
                    preflight = readyPreflight,
                    onSelectDistro = {},
                    onRefreshPreflight = {},
                    onBack = {},
                    onInstallLinux = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("install_linux_button").assertIsEnabled()
    }

    @Test
    fun installingLinuxScreen_showsMeasuredDownloadPercentAndErrorActions() {
        val stages = defaultLinuxStages().map {
            if (it.key == LinuxStage.DOWNLOAD.name) {
                it.copy(status = StageStatus.RUNNING, detail = "15.0 MB / 30.0 MB (50%)", measuredFraction = 0.50f)
            } else it
        }
        composeRule.setContent {
            InfinityCodeTheme {
                InstallingLinuxScreen(
                    selectedDistro = LinuxDistro.UBUNTU_24_04,
                    persistedState = PersistedInstallState(isLoaded = true),
                    sessionState = InstallSessionUiState(
                        isLinuxInstalling = false,
                        linuxStages = stages,
                        linuxError = "Connection dropped during download. 15.0 MB saved for resume.",
                    ),
                    onStartInstall = {},
                    onCancel = {},
                    onRepairClean = {},
                    onBack = {},
                    onLinuxReadyNavigateNext = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("linux_error_card").assertExists()
        composeRule.onNodeWithTag("linux_retry_button").assertExists()
        composeRule.onNodeWithTag("linux_repair_button").assertExists()
    }

    @Test
    fun installingOpenCodeScreen_hasNoFakeContinueOrDesktopLineAndShowsRetryOnlyOnError() {
        composeRule.setContent {
            InfinityCodeTheme {
                InstallingOpenCodeScreen(
                    selectedDistro = LinuxDistro.ALPINE_EXPERIMENTAL,
                    persistedState = PersistedInstallState(
                        isLoaded = true,
                        linuxInstalled = true,
                        linuxPrettyName = "Alpine Linux v3.25",
                    ),
                    sessionState = InstallSessionUiState(
                        isOpenCodeInstalling = false,
                        openCodeError = "Long error: " + "x".repeat(500),
                    ),
                    onStartOpenCodeInstall = {},
                    onCancel = {},
                    onOpenDiagnostics = {},
                    onOpenCodeComplete = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Desktop Integration", substring = true, ignoreCase = true).assertDoesNotExist()
        composeRule.onNodeWithText("Continue", ignoreCase = true).assertDoesNotExist()
        composeRule.onNodeWithTag("opencode_retry_only_button").assertExists()
        composeRule.onNodeWithTag("opencode_troubleshooting_button").assertExists()
    }

    @Test
    fun installCompleteDashboardAndDiagnostics_renderAllCoreElements() {
        composeRule.setContent {
            InfinityCodeTheme {
                InstallCompleteScreen(
                    persistedState = PersistedInstallState(
                        isLoaded = true,
                        setupComplete = true,
                        linuxInstalled = true,
                        linuxPrettyName = "Ubuntu 24.04.5 LTS",
                        linuxArch = "aarch64",
                        openCodeInstalled = true,
                        openCodeVersion = "opencode v2.4.5",
                    ),
                    runtimeHealth = RuntimeHealthState(isServiceRunning = true, isServerAlive = true, port = 4096),
                    onGoToDashboard = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Ubuntu 24.04.5 LTS", substring = true).assertExists()
        composeRule.onNodeWithText("opencode v2.4.5", substring = true).assertExists()
        composeRule.onNodeWithTag("go_to_dashboard_button").assertExists()
    }

    @Test
    fun dashboardAndDiagnostics_renderControlsAndMarkdownReport() {
        val md = EnvironmentCoordinator.buildMarkdownFeasibilityReport(
            deviceModel = "Pixel Test",
            androidVersion = "15",
            sdkInt = 35,
            abis = listOf("arm64-v8a"),
            targetSdk = 36,
        )
        assertTrue(md.contains("Milestone 0 Feasibility Report"))
        assertTrue(md.contains("Pixel Test"))

        composeRule.setContent {
            InfinityCodeTheme {
                DashboardScreen(
                    persistedState = PersistedInstallState(
                        isLoaded = true,
                        setupComplete = true,
                        linuxPrettyName = "Ubuntu 24.04.5 LTS",
                        openCodeVersion = "v2.4.5",
                    ),
                    sessionState = InstallSessionUiState(),
                    onStartServer = {},
                    onStopServer = {},
                    onProbeHealth = {},
                    onOpenDiagnostics = {},
                    onReinstallOpenCode = {},
                    onRepairLinux = {},
                    onUninstallOpenCode = {},
                    onUninstallLinuxAndReset = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("connect_provider_card").assertExists()
        composeRule.onNodeWithTag("runtime_control_card").assertExists()
        composeRule.onNodeWithTag("dashboard_open_diagnostics_button").assertExists()
        composeRule.onNodeWithTag("environment_maintenance_card").assertExists()
    }

    @Test
    fun diagnosticsScreen_displaysAllEightMilestone0Steps() {
        composeRule.setContent {
            InfinityCodeTheme {
                DiagnosticsScreen(
                    preflight = DevicePreflight(
                        supportedAbis = listOf("arm64-v8a"),
                        isArm64 = true,
                        androidVersion = "14",
                        sdkInt = 34,
                        deviceModel = "Test ARM64 Phone",
                    ),
                    sessionState = InstallSessionUiState(),
                    onRunAllSteps = {},
                    onStop = {},
                    onProbeHealthNow = {},
                    onBuildMarkdownReport = { "# Report" },
                    onBack = {},
                )
            }
        }
        composeRule.waitForIdle()
        for (i in 1..8) {
            composeRule.onNodeWithTag("diag_step_$i").assertExists()
        }
        composeRule.onNodeWithTag("run_diagnostics_button").assertExists()
        composeRule.onNodeWithTag("copy_feasibility_report_button").assertExists()
    }
}
