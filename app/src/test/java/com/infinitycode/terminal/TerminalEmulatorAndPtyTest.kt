package com.infinitycode.terminal

import com.infinitycode.model.LinuxDistro
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TerminalEmulatorAndPtyTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("infinity-term-test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun emulator_handlesVimNanoAlternateScreen_ansiColors_andRotationResize() {
        val buffer = TerminalScreenBuffer(initialCols = 80, initialRows = 24)
        buffer.feed("user@infinity:~/workspace$ ls\r\n")
        buffer.feed("\u001b[32mmain.py\u001b[0m  \u001b[38;5;39msrc/\u001b[0m\r\n")
        assertFalse(buffer.usingAlternateScreen)
        assertTrue(buffer.getPlainText().contains("main.py"))

        // Enter alternate screen (vim / nano)
        buffer.feed("\u001b[?1049h\u001b[2J\u001b[1;1H")
        assertTrue(buffer.usingAlternateScreen)
        buffer.feed("\u001b[7m  GNU nano 7.2              main.py                      \u001b[0m\r\n")
        buffer.feed("print('hello from nano')")
        assertTrue(buffer.getPlainText(includeScrollback = false).contains("GNU nano"))
        assertFalse(buffer.getPlainText(includeScrollback = false).contains("user@infinity"))

        // Rotate screen: portrait -> landscape -> portrait
        buffer.resize(newCols = 110, newRows = 32)
        assertEquals(110, buffer.cols)
        assertEquals(32, buffer.rows)
        buffer.resize(newCols = 52, newRows = 18)
        assertEquals(52, buffer.cols)
        assertEquals(18, buffer.rows)

        // Exit alternate screen -> restores original shell output cleanly
        buffer.feed("\u001b[?1049l")
        assertFalse(buffer.usingAlternateScreen)
        val restored = buffer.getPlainText()
        assertTrue(restored.contains("user@infinity"))
        assertTrue(restored.contains("main.py"))
    }

    @Test
    fun detector_distinguishesBashAptFromAshApk() {
        val ubuntuRoot = File(tempDir, "ubuntu").apply { mkdirs() }
        File(ubuntuRoot, "bin").mkdirs()
        File(ubuntuRoot, "bin/bash").writeText("#!/bin/sh\n")
        File(ubuntuRoot, "usr/bin").mkdirs()
        File(ubuntuRoot, "usr/bin/apt-get").writeText("#!/bin/sh\n")
        File(ubuntuRoot, "usr/bin/python3").writeText("#!/bin/sh\n")

        val ubuntuEnv = GuestEnvironmentDetector.detect(ubuntuRoot, LinuxDistro.UBUNTU_24_04)
        assertEquals("bash", ubuntuEnv.shellName)
        assertEquals("apt", ubuntuEnv.packageManager)
        assertTrue(ubuntuEnv.hasPython3)

        val alpineRoot = File(tempDir, "alpine").apply { mkdirs() }
        File(alpineRoot, "bin").mkdirs()
        File(alpineRoot, "bin/ash").writeText("#!/bin/sh\n")
        File(alpineRoot, "sbin").mkdirs()
        File(alpineRoot, "sbin/apk").writeText("#!/bin/sh\n")

        val alpineEnv = GuestEnvironmentDetector.detect(alpineRoot, LinuxDistro.ALPINE_EXPERIMENTAL)
        assertEquals("ash", alpineEnv.shellName)
        assertEquals("apk", alpineEnv.packageManager)
        assertFalse(alpineEnv.hasPython3)
    }

    @Test
    fun ptySessions_verifyWorkingDirectory_twoConcurrentTabs_andCtrlCKill() {
        val projectA = File(tempDir, "project-alpha").apply { mkdirs() }
        val projectB = File(tempDir, "project-beta").apply { mkdirs() }

        val hostFactory = TerminalProcessFactory { _, _, workingDir, _, _, _ ->
            ProcessBuilder("/bin/sh").apply {
                directory(File(workingDir))
                redirectErrorStream(false)
            }
        }
        val envInfo = GuestShellEnvironment(
            distro = LinuxDistro.UBUNTU_24_04,
            shellName = "sh",
            shellPath = "/bin/sh",
            packageManager = "apt",
            hasPython3 = false,
            hasScriptUtil = false,
        )

        val tab1 = PtyTerminalSession(
            distro = LinuxDistro.UBUNTU_24_04,
            workingDir = projectA.absolutePath,
            guestEnv = envInfo,
            processFactory = hostFactory,
        )
        val tab2 = PtyTerminalSession(
            distro = LinuxDistro.UBUNTU_24_04,
            workingDir = projectB.absolutePath,
            guestEnv = envInfo,
            processFactory = hostFactory,
        )

        try {
            tab1.start()
            tab2.start()

            // Verify each tab runs in its exact project working directory and emits real stdout + stderr + exit code
            tab1.sendText("pwd\necho stderr-check >&2\nexit 0\n")
            tab2.sendText("pwd\nexit 7\n")

            waitUntil(4_000L) { tab1.state.value.exitCode != null && tab2.state.value.exitCode != null }

            assertEquals(0, tab1.state.value.exitCode)
            assertEquals(7, tab2.state.value.exitCode)
            assertTrue(tab1.getCopyableText().contains("project-alpha"))
            assertTrue(tab1.getCopyableText().contains("stderr-check"))
            assertTrue(tab2.getCopyableText().contains("project-beta"))
            assertFalse(tab1.getCopyableText().contains("project-beta"))
        } finally {
            tab1.dispose()
            tab2.dispose()
        }

        // Test killing a long-running process (Ctrl+C / kill)
        val tab3 = PtyTerminalSession(
            distro = LinuxDistro.UBUNTU_24_04,
            workingDir = projectA.absolutePath,
            guestEnv = envInfo,
            processFactory = hostFactory,
        )
        try {
            tab3.start()
            tab3.sendText("sleep 30\n")
            Thread.sleep(250L)
            assertTrue(tab3.state.value.isRunning)
            tab3.sendCtrlC()
            tab3.killProcess()
            waitUntil(2_000L) { !tab3.state.value.isRunning }
            assertFalse(tab3.state.value.isRunning)
            assertNotNull(tab3.state.value.exitCode)
        } finally {
            tab3.dispose()
        }
    }

    private fun waitUntil(timeoutMs: Long, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(40L)
        }
    }
}
