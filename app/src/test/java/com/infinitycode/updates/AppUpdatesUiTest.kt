package com.infinitycode.updates

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.infinitycode.ui.components.AppUpdateDialogHost
import com.infinitycode.ui.screens.AppUpdatesScreen
import com.infinitycode.ui.theme.InfinityCodeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppUpdatesUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val release = AppRelease(
        versionCode = 36,
        versionName = "1.0.36",
        changelog = listOf("New updater", "Bug fixes"),
        downloadUrl = "https://example.com/releases/36/app-release.apk",
        fileSizeBytes = 26L * 1024L * 1024L,
        sha256 = "a".repeat(64),
        isCritical = true,
        minSupportedVersionCode = 30,
        isBeta = false,
        createdAtMs = 1_700_000_000_000L,
        active = true,
    )

    @Test
    fun mandatoryUpdateDialog_cannotBeDismissed_andShowsChangelogAndSize() {
        var dismissed = 0
        var downloads = 0
        composeRule.setContent {
            InfinityCodeTheme {
                AppUpdateDialogHost(
                    state = AppUpdateUiState(
                        availableRelease = release,
                        isMandatory = true,
                    ),
                    onDownloadAndInstall = { downloads++ },
                    onOpenInstallPermissionSettings = {},
                    onDismiss = { dismissed++ },
                )
            }
        }
        composeRule.onNodeWithTag("app_update_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Required update").assertIsDisplayed()
        composeRule.onNodeWithText("• New updater").assertIsDisplayed()
        composeRule.onNodeWithText("Version 1.0.36 (code 36) · 26.0 MB").assertIsDisplayed()
        composeRule.onNodeWithTag("app_update_later_button").assertDoesNotExist()
        composeRule.onNodeWithTag("app_update_download_button").performClick()
        assertEquals(1, downloads)
        assertEquals(0, dismissed)
    }

    @Test
    fun normalUpdateDialog_isDismissible_andShowsDownloadProgressAndPermissionGuidance() {
        var dismissed = 0
        var permissionSettings = 0
        var state by mutableStateOf(
            AppUpdateUiState(
                availableRelease = release.copy(isCritical = false),
                isMandatory = false,
                isDownloading = true,
                downloadedBytes = 13L * 1024L * 1024L,
                totalBytes = 26L * 1024L * 1024L,
                progressPercent = 50,
                statusMessage = "Downloading update…",
            ),
        )
        composeRule.setContent {
            InfinityCodeTheme {
                AppUpdateDialogHost(
                    state = state,
                    onDownloadAndInstall = {},
                    onOpenInstallPermissionSettings = { permissionSettings++ },
                    onDismiss = { dismissed++ },
                )
            }
        }
        composeRule.onNodeWithTag("app_update_later_button").assertIsDisplayed().performClick()
        assertEquals(1, dismissed)
        composeRule.onNodeWithTag("app_update_progress").assertIsDisplayed()
        composeRule.onNodeWithTag("app_update_download_button").assertIsNotEnabled()

        composeRule.runOnIdle {
            state = state.copy(
                isDownloading = false,
                needsInstallPermission = true,
                statusMessage = "Allow \"Install unknown apps\" for Infinity Code, then return and tap Install update again.",
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("app_update_open_settings_button").assertIsDisplayed().performClick()
        assertEquals(1, permissionSettings)
        composeRule.onNodeWithText("Install update").assertIsDisplayed()
    }

    @Test
    fun updatesScreen_showsCurrentVersionBetaToggleDebugNoticeAndOfflineError() {
        var betaToggled: Boolean? = null
        var checks = 0
        composeRule.setContent {
            InfinityCodeTheme {
                AppUpdatesScreen(
                    state = AppUpdateUiState(
                        isDebugBuild = false,
                        currentVersionName = "1.0.35",
                        currentVersionCode = 35,
                        betaUpdatesEnabled = false,
                        lastCheckedAtMs = 0L,
                        errorMessage = "Couldn't check for updates. Check your internet connection and try again.",
                    ),
                    onCheckForUpdates = { checks++ },
                    onSetBetaUpdatesEnabled = { betaToggled = it },
                    onDownloadAndInstall = {},
                    onOpenInstallPermissionSettings = {},
                    onDismissMessages = {},
                    onBack = {},
                )
            }
        }
        composeRule.onNodeWithText("v1.0.35 (code 35)").assertIsDisplayed()
        composeRule.onNodeWithText("Last checked: Never").assertIsDisplayed()
        composeRule.onNodeWithTag("updates_check_button").assertIsDisplayed().performClick()
        assertEquals(1, checks)
        composeRule.onNodeWithTag("updates_beta_switch").performClick()
        assertTrue(betaToggled == true)
        composeRule.onNodeWithTag("updates_error_message").assertIsDisplayed()
        composeRule.onNodeWithText("Couldn't check for updates. Check your internet connection and try again.").assertIsDisplayed()
    }

    @Test
    fun updatesScreen_debugBuildShowsDisabledNotice_andNoBetaDefault() {
        composeRule.setContent {
            InfinityCodeTheme {
                AppUpdatesScreen(
                    state = AppUpdateUiState(
                        isDebugBuild = true,
                        betaUpdatesEnabled = false,
                        statusMessage = "Update checks are disabled in debug builds.",
                    ),
                    onCheckForUpdates = {},
                    onSetBetaUpdatesEnabled = {},
                    onDownloadAndInstall = {},
                    onOpenInstallPermissionSettings = {},
                    onDismissMessages = {},
                    onBack = {},
                )
            }
        }
        composeRule.onNodeWithTag("updates_debug_notice").assertIsDisplayed()
        composeRule.onNodeWithText("Update checks are disabled in debug builds.").assertIsDisplayed()
        composeRule.onNodeWithTag("updates_beta_switch").assertIsDisplayed()
        composeRule.onNodeWithText("Get beta updates").assertIsDisplayed()
    }
}
