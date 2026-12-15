package com.infinitycode

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.infinitycode.data.DataLossInventory
import com.infinitycode.data.DataLossProtectionManager
import com.infinitycode.data.DistroDataSummary
import com.infinitycode.data.SuspiciousStartupKind
import com.infinitycode.diagnostics.FloatingDiagnosticsController
import com.infinitycode.diagnostics.OpenCodeHttpTracker
import com.infinitycode.engine.DevicePreflightChecker
import com.infinitycode.engine.DistroEnvironmentSnapshot
import com.infinitycode.model.DevicePreflight
import com.infinitycode.model.InstallSessionUiState
import com.infinitycode.model.LinuxDistro
import com.infinitycode.model.OpenCodeLifecyclePhase
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.model.RuntimeHealthState
import com.infinitycode.service.EnvironmentCoordinator
import com.infinitycode.service.ProcessExitSummary
import com.infinitycode.service.StartupDiagnosticsStore
import com.infinitycode.ui.screens.DataLossProtectionScreen
import com.infinitycode.ui.screens.DiagnosticsScreen
import com.infinitycode.ui.screens.LinuxEnvironmentScreen
import com.infinitycode.ui.screens.SettingsAboutScreen
import com.infinitycode.ui.theme.InfinityCodeTheme
import com.infinitycode.viewmodel.LinuxEnvironmentUiState
import com.infinitycode.viewmodel.SettingsStorageBreakdown
import com.infinitycode.viewmodel.SettingsUiState
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DataLossAndOverlayTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var tempFilesDir: File

    @Before
    fun setUp() {
        tempFilesDir = Files.createTempDirectory("infinity_dlp_test").toFile()
        FloatingDiagnosticsController.resetForTest()
        OpenCodeHttpTracker.reset()
    }

    @After
    fun tearDown() {
        FloatingDiagnosticsController.resetForTest()
        OpenCodeHttpTracker.reset()
        tempFilesDir.deleteRecursively()
    }

    private fun seedFakeUbuntuRootfsWithProjects(): File {
        val rootfs = File(tempFilesDir, LinuxDistro.UBUNTU_24_04.rootfsDirName)
        File(rootfs, "bin").mkdirs()
        File(rootfs, "bin/sh").writeText("#!/bin/sh\n")
        File(rootfs, "etc").mkdirs()
        File(rootfs, "etc/os-release").writeText("PRETTY_NAME=\"Ubuntu 24.04.5 LTS\"\n")
        File(rootfs, "usr/bin").mkdirs()
        File(rootfs, "usr/bin/big_os_binary").writeBytes(ByteArray(4096) { 0x42 })

        val workspace = File(rootfs, "root/workspace")
        val alphaSrc = File(workspace, "alpha-app/src")
        alphaSrc.mkdirs()
        File(alphaSrc, "main.kt").writeText("fun main() = println(\"hello alpha\")\n")
        File(workspace, "alpha-app/README.md").writeText("# Alpha App\n")

        val beta = File(workspace, "beta-cli")
        beta.mkdirs()
        File(beta, "index.ts").writeText("console.log('beta');\n")
        return rootfs
    }

    // --- PART 1: DATA LOSS PROTECTION ---

    @Test
    fun inventoryComputesRealRootfsSizeProjectCountAndPaths() {
        val rootfs = seedFakeUbuntuRootfsWithProjects()
        val inventory = DataLossProtectionManager.inspectInventory(
            filesDir = tempFilesDir,
            selectedDistro = LinuxDistro.UBUNTU_24_04,
            savedProviderKeysCount = 3,
            chatSessionsCount = 5,
            mcpServersCount = 2,
            pluginsCount = 1,
            freeDeviceBytes = 512L * 1024L * 1024L,
        )

        assertTrue("Expected rootfsBytes > 4096", inventory.totalRootfsBytes > 4096L)
        assertEquals(2, inventory.totalProjectCount)
        assertEquals(listOf("alpha-app", "beta-cli"), inventory.projectNames)
        assertTrue("Expected projectsBytes > 0", inventory.totalProjectsBytes > 0L)
        assertTrue("Projects bytes must be strictly smaller than full rootfs", inventory.totalProjectsBytes < inventory.totalRootfsBytes)
        assertEquals(3, inventory.savedProviderKeysCount)
        assertEquals(5, inventory.chatSessionsCount)
        assertEquals(rootfs.absolutePath, inventory.rootfsPath)
        assertEquals(File(rootfs, "root/workspace").absolutePath, inventory.workspacePath)
    }

    @Test
    fun exportProjectsZipContainsOnlyWorkspaceProjectsAndExcludesRootfsAndSymlinks() {
        val rootfs = seedFakeUbuntuRootfsWithProjects()
        val workspace = File(rootfs, "root/workspace")

        // Create a symlink inside workspace pointing to /etc/os-release (must be skipped safely)
        val escapedSymlink = File(workspace, "alpha-app/escape_link")
        runCatching {
            Files.createSymbolicLink(escapedSymlink.toPath(), File(rootfs, "etc/os-release").toPath())
        }

        val out = ByteArrayOutputStream()
        val result = DataLossProtectionManager.exportProjectsToZipStream(
            workspaces = listOf(LinuxDistro.UBUNTU_24_04.id to workspace),
            outputStream = out,
        )

        assertTrue("ZIP export must succeed: ${result.error}", result.success)
        assertEquals(2, result.projectsExported)
        assertEquals(3, result.filesExported)
        assertTrue("ZIP output must be non-empty", result.zipBytes > 0L)

        // Verify the resulting ZIP opens cleanly on any computer with standard ZipInputStream
        val extracted = LinkedHashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (!entry.isDirectory) {
                    extracted[entry.name] = zis.readBytes().decodeToString()
                }
                zis.closeEntry()
            }
        }

        assertEquals(
            setOf("alpha-app/README.md", "alpha-app/src/main.kt", "beta-cli/index.ts"),
            extracted.keys,
        )
        assertTrue(extracted["alpha-app/src/main.kt"]!!.contains("hello alpha"))
        assertTrue(extracted["beta-cli/index.ts"]!!.contains("beta"))
        assertFalse("Rootfs OS files must NEVER be included in project ZIP", extracted.keys.any { it.contains("usr/") || it.contains("etc/") || it.contains("bin/") })
        assertFalse("Symlink escape entry must NOT be included", extracted.keys.any { it.contains("escape_link") })
    }

    @Test
    fun suspiciousStartupStateDetectsOrphanedFilesAfterClearDataAndIgnoresCleanInstalls() {
        // 1. Clean fresh install -> null
        val freshPersisted = PersistedInstallState(
            isLoaded = true,
            setupComplete = false,
            linuxInstalled = false,
        )
        assertNull(
            DataLossProtectionManager.detectSuspiciousStartupState(tempFilesDir, freshPersisted)
        )

        // 2. Orphaned rootfs/projects present while preferences say uninitialized -> suspicious notice
        seedFakeUbuntuRootfsWithProjects()
        val orphanedNotice = DataLossProtectionManager.detectSuspiciousStartupState(tempFilesDir, freshPersisted)
        assertNotNull(orphanedNotice)
        assertEquals(SuspiciousStartupKind.ORPHANED_FILES_WITH_UNINITIALIZED_STATE, orphanedNotice!!.kind)
        assertEquals(2, orphanedNotice.orphanedProjectsCount)
        assertTrue(orphanedNotice.orphanedBytes > 4096L)
        assertTrue(orphanedNotice.signature.isNotBlank())

        // 3. Normal installed state -> null
        val installedPersisted = PersistedInstallState(
            isLoaded = true,
            setupComplete = true,
            linuxInstalled = true,
            selectedDistro = LinuxDistro.UBUNTU_24_04,
        )
        assertNull(
            DataLossProtectionManager.detectSuspiciousStartupState(tempFilesDir, installedPersisted)
        )

        // 4. Preferences claim installed, yet rootfs was wiped -> missing rootfs notice
        File(tempFilesDir, LinuxDistro.UBUNTU_24_04.rootfsDirName).deleteRecursively()
        val missingNotice = DataLossProtectionManager.detectSuspiciousStartupState(tempFilesDir, installedPersisted)
        assertNotNull(missingNotice)
        assertEquals(SuspiciousStartupKind.MISSING_ROOTFS_WITH_INITIALIZED_STATE, missingNotice!!.kind)
    }

    @Test
    fun dataLossProtectionScreenDisplaysPlainWarningRealNumbersAndExportAction() {
        val inventory = DataLossInventory(
            selectedDistro = LinuxDistro.UBUNTU_24_04,
            rootfsPath = "/data/user/0/com.infinitycode/files/rootfs-ubuntu-24.04",
            workspacePath = "/data/user/0/com.infinitycode/files/rootfs-ubuntu-24.04/root/workspace",
            totalRootfsBytes = 420L * 1024L * 1024L,
            totalProjectCount = 3,
            projectNames = listOf("api-server", "mobile-app", "tools"),
            totalProjectsBytes = 12L * 1024L * 1024L,
            savedProviderKeysCount = 2,
            chatSessionsCount = 7,
            mcpServersCount = 1,
            pluginsCount = 0,
        )

        composeRule.setContent {
            InfinityCodeTheme {
                DataLossProtectionScreen(
                    inventory = inventory,
                    isRefreshing = false,
                    isExporting = false,
                    exportProgressLabel = "",
                    lastExportResult = null,
                    onRefresh = {},
                    onExportProjectsToUri = {},
                    onDismissExportResult = {},
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithTag("data_loss_warning_card").assertIsDisplayed()
        composeRule.onNodeWithTag("data_loss_rootfs_size")
            .assertTextContains(DevicePreflightChecker.formatBytes(inventory.totalRootfsBytes), substring = true)
        composeRule.onNodeWithTag("data_loss_project_count")
            .assertTextContains("3", substring = true)
        composeRule.onNodeWithTag("data_loss_provider_keys_count")
            .assertTextContains("2", substring = true)
        composeRule.onNodeWithTag("data_loss_storage_path")
            .assertTextContains("rootfs-ubuntu-24.04", substring = true)
        composeRule.onNodeWithTag("export_my_projects_button")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun reinstallLinuxAndClearAppDataConfirmationsShowRealNumbers() {
        val distro = LinuxDistro.UBUNTU_24_04
        val rootfsBytes = 350L * 1024L * 1024L
        val projectsBytes = 8L * 1024L * 1024L
        val summary = DistroDataSummary(
            distro = distro,
            rootfsPath = "/files/rootfs-ubuntu-24.04",
            workspacePath = "/files/rootfs-ubuntu-24.04/root/workspace",
            rootfsExists = true,
            rootfsBytes = rootfsBytes,
            projectCount = 4,
            projectNames = listOf("p1", "p2", "p3", "p4"),
            projectsBytes = projectsBytes,
        )
        val snap = DistroEnvironmentSnapshot(
            distro = distro,
            isInstalled = true,
            isSelectedActive = true,
            prettyName = "Ubuntu 24.04 LTS",
            storageUsedBytes = rootfsBytes,
            archiveCacheBytes = 0L,
            shellName = "bash",
            packageManager = "apt",
            hasOpenCodeBinary = true,
            rootfsPath = summary.rootfsPath,
        )

        composeRule.setContent {
            InfinityCodeTheme {
                LinuxEnvironmentScreen(
                    state = LinuxEnvironmentUiState(
                        selectedDistro = distro,
                        distros = listOf(snap),
                        distroDataSummaries = mapOf(distro to summary),
                    ),
                    onBack = {},
                    onRefresh = {},
                    onSelectActiveDistro = {},
                    onStart = {},
                    onStop = {},
                    onRestart = {},
                    onHealthCheck = {},
                    onRepair = {},
                    onPackageUpdate = {},
                    onReinstall = {},
                    onUninstall = {},
                    onSaveEnvVar = { _, _ -> },
                    onDeleteEnvVar = {},
                    onClearLogs = {},
                    onDismissBanner = {},
                )
            }
        }

        composeRule.onNodeWithTag("distro_reinstall_${distro.id}")
            .performScrollTo()
            .performClick()

        composeRule.onNodeWithTag("confirm_reinstall_distro_summary")
            .assertIsDisplayed()
            .assertTextContains(DevicePreflightChecker.formatBytes(rootfsBytes), substring = true)
            .assertTextContains("4 project(s)", substring = true)
            .assertTextContains("/files/rootfs-ubuntu-24.04/root/workspace", substring = true)
    }

    @Test
    fun settingsClearAppDataDialogShowsRealCounts() {
        val inventory = DataLossInventory(
            totalRootfsBytes = 500L * 1024L * 1024L,
            totalProjectCount = 2,
            savedProviderKeysCount = 3,
            chatSessionsCount = 9,
            mcpServersCount = 2,
            pluginsCount = 1,
        )

        composeRule.setContent {
            InfinityCodeTheme {
                SettingsAboutScreen(
                    persistedState = PersistedInstallState(isLoaded = true),
                    sessionState = InstallSessionUiState(),
                    settingsState = SettingsUiState(
                        storage = SettingsStorageBreakdown(linuxRootfsBytes = inventory.totalRootfsBytes),
                        dataLossInventory = inventory,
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
                )
            }
        }

        composeRule.onNodeWithTag("settings_data_loss_protection_button")
            .performScrollTo()
            .assertIsDisplayed()

        composeRule.onNodeWithTag("settings_clear_app_data_button")
            .performScrollTo()
            .performClick()

        composeRule.onNodeWithTag("settings_clear_data_summary")
            .assertIsDisplayed()
            .assertTextContains("9 local chat session(s)", substring = true)
            .assertTextContains("3 saved provider API key(s)", substring = true)
            .assertTextContains("2 MCP server config(s)", substring = true)
    }

    // --- PART 2: FLOATING DIAGNOSTICS OVERLAY ---

    @Test
    fun httpTrackerRecordsLoopbackMethodSanitizedPathAndDurationWithoutBodiesOrSecrets() {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val serverThread = thread(start = true) {
            runCatching {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    // Drain HTTP request headers
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val body = "{\"ok\":true,\"secretResponse\":\"NEVER_LOG_ME\"}"
                    val response = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: application/json\r\n" +
                        "Content-Length: ${body.length}\r\n" +
                        "Connection: close\r\n\r\n$body"
                    socket.getOutputStream().write(response.toByteArray())
                    socket.getOutputStream().flush()
                }
            }
        }

        try {
            val client = OkHttpClient.Builder()
                .addInterceptor(OpenCodeHttpTracker.createInterceptor(onlyLoopback = true))
                .build()

            val request = Request.Builder()
                .url("http://127.0.0.1:$port/session/abc123/message?token=TOP_SECRET_QUERY")
                .header("Authorization", "Basic SUPER_SECRET_AUTH")
                .post("{\"apiKey\":\"SECRET_BODY_VALUE\"}".toRequestBody("application/json".toMediaType()))
                .build()

            client.newCall(request).execute().use { resp ->
                assertEquals(200, resp.code)
            }
        } finally {
            server.close()
            serverThread.join(2000)
        }

        val snap = OpenCodeHttpTracker.state.value
        assertTrue("No calls should remain in flight", snap.inFlight.isEmpty())
        assertEquals(1, snap.recent.size)
        val tracked = snap.recent.first()
        assertEquals("POST", tracked.method)
        assertEquals("/session/abc123/message", tracked.path)
        assertEquals(200, tracked.statusCode)
        assertNotNull(tracked.durationMs)

        val serialized = tracked.toString()
        assertFalse("Query token must be stripped", serialized.contains("TOP_SECRET_QUERY"))
        assertFalse("Auth header must never be stored", serialized.contains("SUPER_SECRET_AUTH"))
        assertFalse("Request body must never be stored", serialized.contains("SECRET_BODY_VALUE"))
        assertFalse("Response body must never be stored", serialized.contains("NEVER_LOG_ME"))
    }

    @Test
    fun floatingDiagnosticsControllerHandlesDeniedPermissionDragCollapseAndReset() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()

        // Starts OFF by default (never persists across reboot/restart)
        assertFalse(FloatingDiagnosticsController.uiState.value.isEnabled)

        // Permission denied -> returns false, never crashes, stores plain explanation
        FloatingDiagnosticsController.permissionCheckOverride = { false }
        val enabledWhenDenied = FloatingDiagnosticsController.enable(context)
        assertFalse(enabledWhenDenied)
        assertFalse(FloatingDiagnosticsController.uiState.value.isEnabled)
        assertNotNull(FloatingDiagnosticsController.uiState.value.permissionDeniedMessage)

        // Permission granted -> attaches cleanly, retains drag position, collapses/expands, dismisses
        FloatingDiagnosticsController.permissionCheckOverride = { true }
        FloatingDiagnosticsController.overlayAttachOverride = { _, _ -> true }
        assertTrue(FloatingDiagnosticsController.enable(context))
        assertTrue(FloatingDiagnosticsController.uiState.value.isEnabled)
        assertNull(FloatingDiagnosticsController.uiState.value.permissionDeniedMessage)

        FloatingDiagnosticsController.updatePosition(180, 420)
        assertEquals(180, FloatingDiagnosticsController.uiState.value.posX)
        assertEquals(420, FloatingDiagnosticsController.uiState.value.posY)

        FloatingDiagnosticsController.toggleCollapsed()
        assertTrue(FloatingDiagnosticsController.uiState.value.isCollapsed)
        assertEquals(180, FloatingDiagnosticsController.uiState.value.posX)

        // Live snapshot reflects real OpenCode health, elapsed startup time, and last exit reason
        val startedAt = System.currentTimeMillis() - 12_000L
        EnvironmentCoordinator.updateRuntimeHealth {
            RuntimeHealthState(
                lifecyclePhase = OpenCodeLifecyclePhase.STARTING,
                startupStartedAtMs = startedAt,
                port = 4096,
            )
        }
        StartupDiagnosticsStore.setExitInfoForTesting(
            ProcessExitSummary(
                reasonCode = 6,
                reasonLabel = "ANR (Application Not Responding)",
                importanceLabel = "FOREGROUND",
                pssKb = 140_000L,
                rssKb = 220_000L,
                timestampMs = System.currentTimeMillis(),
                description = "Input dispatching timed out",
                isAnr = true,
                isLowMemoryKill = false,
                isCrash = false,
            )
        )
        val liveSnap = FloatingDiagnosticsController.buildLiveSnapshot()
        assertEquals(OpenCodeLifecyclePhase.STARTING, liveSnap.health.lifecyclePhase)
        assertTrue((liveSnap.startupElapsedSec ?: 0L) >= 11L)
        assertEquals("ANR (Application Not Responding)", liveSnap.lastExit?.reasonLabel)

        FloatingDiagnosticsController.dismiss()
        assertFalse(FloatingDiagnosticsController.uiState.value.isEnabled)
    }

    @Test
    fun diagnosticsScreenShowsRationaleBeforeOverlayPermissionAndStaysOffWhenDenied() {
        FloatingDiagnosticsController.permissionCheckOverride = { false }

        composeRule.setContent {
            InfinityCodeTheme {
                DiagnosticsScreen(
                    preflight = DevicePreflight(
                        supportedAbis = listOf("arm64-v8a"),
                        isArm64 = true,
                        androidVersion = "14",
                        sdkInt = 34,
                        deviceModel = "Test Device",
                        prootBinaryPath = "/lib/arm64",
                    ),
                    sessionState = InstallSessionUiState(),
                    onRunAllSteps = {},
                    onStop = {},
                    onProbeHealthNow = {},
                    onBuildMarkdownReport = { "" },
                    onBack = {},
                    onLaunchOverlayPermissionSettings = {},
                )
            }
        }

        // Toggle starts OFF
        composeRule.onNodeWithTag("floating_diagnostics_toggle").assertIsOff()

        // Tapping toggle opens plain-language explanation dialog first
        composeRule.onNodeWithTag("floating_diagnostics_toggle").performClick()
        composeRule.onNodeWithTag("overlay_permission_rationale_dialog")
            .assertIsDisplayed()
            .assertTextContains("Display over other apps", substring = true)

        // Declining keeps toggle OFF without crashing and displays clear explanation
        composeRule.onNodeWithTag("overlay_permission_cancel_button").performClick()
        composeRule.onNodeWithTag("floating_diagnostics_toggle").assertIsOff()
        composeRule.onNodeWithTag("overlay_permission_denied_notice").assertIsDisplayed()
    }
}
