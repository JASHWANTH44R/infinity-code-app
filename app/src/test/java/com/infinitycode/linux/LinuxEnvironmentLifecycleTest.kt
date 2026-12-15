package com.infinitycode.linux

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.infinitycode.engine.DistroEnvironmentSnapshot
import com.infinitycode.engine.InsufficientStorageException
import com.infinitycode.engine.LinuxEnvironmentManager
import com.infinitycode.engine.RecoveryDecision
import com.infinitycode.engine.StorageOverviewSnapshot
import com.infinitycode.model.LinuxDistro
import com.infinitycode.model.RuntimeHealthState
import com.infinitycode.ui.screens.LinuxEnvironmentScreen
import com.infinitycode.ui.theme.InfinityCodeTheme
import com.infinitycode.viewmodel.LinuxEnvironmentUiState
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LinuxEnvironmentLifecycleTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var filesDir: File
    private lateinit var cacheDir: File

    @Before
    fun setUp() {
        val root = Files.createTempDirectory("infinity-linux-env-test").toFile()
        filesDir = File(root, "files").apply { mkdirs() }
        cacheDir = File(root, "cache").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        filesDir.parentFile?.deleteRecursively()
    }

    @Test
    fun processDeathRecovery_decidesAdoptRestartOrStayStopped() {
        // 1. Daemon survived process death -> adopt without killing active sessions
        assertEquals(
            RecoveryDecision.ADOPT_EXISTING_DAEMON,
            LinuxEnvironmentManager.decideProcessDeathRecovery(
                desiredRunning = true,
                linuxInstalled = true,
                openCodeInstalled = true,
                loopbackDaemonHealthy = true,
            ),
        )

        // 2. User wanted runtime running, OS killed daemon with process -> restart cleanly
        assertEquals(
            RecoveryDecision.RESTART_DESIRED_DAEMON,
            LinuxEnvironmentManager.decideProcessDeathRecovery(
                desiredRunning = true,
                linuxInstalled = true,
                openCodeInstalled = true,
                loopbackDaemonHealthy = false,
            ),
        )

        // 3. User explicitly stopped runtime -> stay stopped after restart
        assertEquals(
            RecoveryDecision.STAY_STOPPED,
            LinuxEnvironmentManager.decideProcessDeathRecovery(
                desiredRunning = false,
                linuxInstalled = true,
                openCodeInstalled = true,
                loopbackDaemonHealthy = false,
            ),
        )
    }

    @Test
    fun repair_restoresDnsAndAptConfig_whilePreservingWorkspaceProjects() {
        val rootfs = File(filesDir, LinuxDistro.UBUNTU_24_04.rootfsDirName).apply { mkdirs() }
        File(rootfs, "bin").mkdirs()
        File(rootfs, "bin/bash").writeText("#!/bin/sh\n")
        val userProjectFile = File(rootfs, "root/workspace/my-app/main.py").apply {
            parentFile?.mkdirs()
            writeText("print('precious user code')\n")
        }
        val stalePart = File(cacheDir, "downloads/${LinuxDistro.UBUNTU_24_04.archiveFileNameFor(com.infinitycode.model.DeviceArch.fromSupportedAbis(android.os.Build.SUPPORTED_ABIS.toList()))}.part").apply {
            parentFile?.mkdirs()
            writeText("partial")
        }

        val outcome = LinuxEnvironmentManager.repairRootfsInPlace(
            filesDir = filesDir,
            cacheDir = cacheDir,
            distro = LinuxDistro.UBUNTU_24_04,
            freeBytesOverride = 2_000L * 1024L * 1024L,
        )

        assertEquals(1, outcome.preservedWorkspaceFiles)
        assertTrue(userProjectFile.exists())
        assertEquals("print('precious user code')\n", userProjectFile.readText())
        assertTrue(File(rootfs, "etc/resolv.conf").readText().contains("1.1.1.1"))
        assertTrue(File(rootfs, "etc/apt/apt.conf.d/99infinity-proot.conf").exists())
        assertFalse(stalePart.exists())
    }

    @Test
    fun reinstallAndUninstall_wipeDistroAndReportStorageAccurately() {
        val rootfs = File(filesDir, LinuxDistro.UBUNTU_24_04.rootfsDirName).apply { mkdirs() }
        File(rootfs, "bin").mkdirs()
        File(rootfs, "bin/bash").writeText("#!/bin/sh\n")
        File(rootfs, "etc").mkdirs()
        File(rootfs, "etc/os-release").writeText("PRETTY_NAME=\"Ubuntu 24.04.5 LTS\"\n")
        File(rootfs, "payload.bin").writeBytes(ByteArray(32_768))

        val (beforeDistros, beforeStorage) = LinuxEnvironmentManager.inspectAll(
            filesDir = filesDir,
            cacheDir = cacheDir,
            selectedDistro = LinuxDistro.UBUNTU_24_04,
            freeBytesOverride = 4_000L * 1024L * 1024L,
        )
        val ubuntuBefore = beforeDistros.first { it.distro == LinuxDistro.UBUNTU_24_04 }
        assertTrue(ubuntuBefore.isInstalled)
        assertEquals("Ubuntu 24.04.5 LTS", ubuntuBefore.prettyName)
        assertTrue(beforeStorage.totalDistrosUsedBytes >= 32_768L)

        // Wipe (uninstall / clean reinstall prep)
        LinuxEnvironmentManager.wipeDistroFiles(filesDir, cacheDir, LinuxDistro.UBUNTU_24_04)
        val (afterDistros, afterStorage) = LinuxEnvironmentManager.inspectAll(
            filesDir = filesDir,
            cacheDir = cacheDir,
            selectedDistro = LinuxDistro.UBUNTU_24_04,
            freeBytesOverride = 4_000L * 1024L * 1024L,
        )
        assertFalse(afterDistros.first { it.distro == LinuxDistro.UBUNTU_24_04 }.isInstalled)
        assertEquals(0L, afterStorage.totalDistrosUsedBytes)
    }

    @Test
    fun lowStorage_blocksRepairAndPackageUpdateCleanly() {
        val rootfs = File(filesDir, LinuxDistro.UBUNTU_24_04.rootfsDirName).apply { mkdirs() }
        File(rootfs, "bin").mkdirs()
        File(rootfs, "bin/sh").writeText("#!/bin/sh\n")

        try {
            LinuxEnvironmentManager.repairRootfsInPlace(
                filesDir = filesDir,
                cacheDir = cacheDir,
                distro = LinuxDistro.UBUNTU_24_04,
                freeBytesOverride = 12L * 1024L * 1024L, // Only 12 MB free!
            )
            fail("Expected InsufficientStorageException on low storage")
        } catch (e: InsufficientStorageException) {
            assertTrue(e.message.orEmpty().contains("Low storage"))
        }

        val (_, lowStorageOverview) = LinuxEnvironmentManager.inspectAll(
            filesDir = filesDir,
            cacheDir = cacheDir,
            selectedDistro = LinuxDistro.UBUNTU_24_04,
            freeBytesOverride = 100L * 1024L * 1024L,
        )
        assertTrue(lowStorageOverview.isLowStorageForSelected)
    }

    @Test
    fun envVarValidation_blocksReservedAndInvalidNames() {
        assertNull(LinuxEnvironmentManager.validateEnvVarKey("NODE_ENV"))
        assertNull(LinuxEnvironmentManager.validateEnvVarKey("PYTHONUNBUFFERED"))
        assertNotNull(LinuxEnvironmentManager.validateEnvVarKey("123_INVALID"))
        assertNotNull(LinuxEnvironmentManager.validateEnvVarKey("LD_LIBRARY_PATH"))
        assertNotNull(LinuxEnvironmentManager.validateEnvVarKey("PROOT_LOADER"))
        assertNotNull(LinuxEnvironmentManager.validateEnvVarKey("OPENCODE_SERVER_PASSWORD"))
    }

    @Test
    fun linuxEnvironmentScreen_showsLowStorageWarning_stopRestartAndDataLossConfirm() {
        var stopped = false
        var restarted = false
        var reinstalled = false

        val uiState = LinuxEnvironmentUiState(
            selectedDistro = LinuxDistro.UBUNTU_24_04,
            distros = listOf(
                DistroEnvironmentSnapshot(
                    distro = LinuxDistro.UBUNTU_24_04,
                    isInstalled = true,
                    isSelectedActive = true,
                    prettyName = "Ubuntu 24.04.5 LTS",
                    storageUsedBytes = 420L * 1024L * 1024L,
                    archiveCacheBytes = 0L,
                    shellName = "bash",
                    packageManager = "apt",
                    hasOpenCodeBinary = true,
                    rootfsPath = "/data/files/rootfs-ubuntu-24.04",
                )
            ),
            storage = StorageOverviewSnapshot(
                freeBytes = 250L * 1024L * 1024L,
                totalDistrosUsedBytes = 420L * 1024L * 1024L,
                isLowStorageForSelected = true,
                requiredBytesForSelected = LinuxDistro.UBUNTU_24_04.minFreeBytes,
            ),
            runtimeHealth = RuntimeHealthState(
                isServiceRunning = true,
                isServerAlive = true,
                lastHttpCode = 200,
                recoveredAfterProcessDeath = true,
            ),
            runtimeDesiredRunning = true,
        )

        composeRule.setContent {
            InfinityCodeTheme {
                LinuxEnvironmentScreen(
                    state = uiState,
                    onBack = {},
                    onRefresh = {},
                    onSelectActiveDistro = {},
                    onStart = {},
                    onStop = { stopped = true },
                    onRestart = { restarted = true },
                    onHealthCheck = {},
                    onRepair = {},
                    onPackageUpdate = {},
                    onReinstall = { reinstalled = true },
                    onUninstall = {},
                    onSaveEnvVar = { _, _ -> },
                    onDeleteEnvVar = {},
                    onClearLogs = {},
                    onDismissBanner = {},
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("linux_env_low_storage_warning").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("linux_env_stop_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("linux_env_restart_button").performScrollTo().performClick()
        assertTrue(stopped)
        assertTrue(restarted)

        // Clicking Reinstall MUST show data-loss warning dialog before proceeding
        composeRule.onNodeWithTag("distro_reinstall_ubuntu-24.04").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("DATA LOSS WARNING", substring = true).assertIsDisplayed()
        assertFalse(reinstalled)
        composeRule.onNodeWithTag("confirm_reinstall_distro_button").performClick()
        assertTrue(reinstalled)
    }
}
