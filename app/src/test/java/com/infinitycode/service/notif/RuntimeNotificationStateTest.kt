package com.infinitycode.service.notif

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeNotificationStateTest {

    private val english = object : RuntimeNotificationStrings {
        override fun sessions(count: Int) = if (count == 1) "1 session" else "$count sessions"
        override fun wakeLockHeld(base: String) = "$base (wake lock held)"
        override fun statusRunning(port: Int, uptimeMinutes: Long) =
            "OpenCode running on 127.0.0.1:$port · ${uptimeMinutes}m uptime"
        override fun statusStarting(port: Int) = "Starting OpenCode on 127.0.0.1:$port…"
        override fun statusStopped() = "OpenCode stopped"
        override fun statusError() = "OpenCode failed to start — tap to retry or repair"
    }

    private fun input(
        terminalSessions: Int = 0,
        chatSessions: Int = 0,
        wakeLockHeld: Boolean = false,
        status: RuntimeStatus = RuntimeStatus.RUNNING,
        port: Int = 4096,
        uptimeMinutes: Long = 0,
    ) = RuntimeNotificationInput(
        terminalSessions = terminalSessions,
        chatSessions = chatSessions,
        wakeLockHeld = wakeLockHeld,
        status = status,
        port = port,
        uptimeMinutes = uptimeMinutes,
    )

    @Test
    fun sessionText_singularAndPlural() {
        assertEquals("0 sessions", RuntimeNotificationStateBuilder.build(input(0), english).contentText)
        assertEquals("1 session", RuntimeNotificationStateBuilder.build(input(1), english).contentText)
        assertEquals("5 sessions", RuntimeNotificationStateBuilder.build(input(5), english).contentText)
    }

    @Test
    fun eachRunningChatCountsAsASession() {
        val one = RuntimeNotificationStateBuilder.build(input(terminalSessions = 2, chatSessions = 1), english)
        assertEquals(3, one.sessionCount)
        assertEquals("3 sessions", one.contentText)

        val two = RuntimeNotificationStateBuilder.build(input(terminalSessions = 2, chatSessions = 2), english)
        assertEquals(4, two.sessionCount)
        assertEquals("4 sessions", two.contentText)
    }

    @Test
    fun wakeLockHeld_showsSuffixHighPriorityAndReleaseAction() {
        val state = RuntimeNotificationStateBuilder.build(input(1, wakeLockHeld = true), english)
        assertEquals("1 session (wake lock held)", state.contentText)
        assertEquals(RuntimePriority.HIGH, state.priority)
        assertEquals(RuntimeActionKind.RELEASE_WAKE_LOCK, state.actions[1])
        assertTrue(state.wakeLockHeld)
    }

    @Test
    fun wakeLockReleased_showsAcquireActionAndLowPriority() {
        val state = RuntimeNotificationStateBuilder.build(input(1, wakeLockHeld = false), english)
        assertEquals("1 session", state.contentText)
        assertEquals(RuntimePriority.LOW, state.priority)
        assertEquals(RuntimeActionKind.ACQUIRE_WAKE_LOCK, state.actions[1])
        assertFalse(state.wakeLockHeld)
    }

    @Test
    fun statusMapping() {
        assertEquals(
            "OpenCode running on 127.0.0.1:4096 · 12m uptime",
            RuntimeNotificationStateBuilder.build(
                input(status = RuntimeStatus.RUNNING, uptimeMinutes = 12),
                english,
            ).statusLine,
        )
        assertEquals(
            "Starting OpenCode on 127.0.0.1:4096…",
            RuntimeNotificationStateBuilder.build(input(status = RuntimeStatus.STARTING), english).statusLine,
        )
        assertEquals(
            "OpenCode stopped",
            RuntimeNotificationStateBuilder.build(input(status = RuntimeStatus.STOPPED), english).statusLine,
        )
        assertEquals(
            "OpenCode failed to start — tap to retry or repair",
            RuntimeNotificationStateBuilder.build(input(status = RuntimeStatus.ERROR), english).statusLine,
        )
    }

    @Test
    fun stoppedStatusUsesOverrideButRunningStatusIgnoresIt() {
        val stopped = RuntimeNotificationStateBuilder.build(
            input(status = RuntimeStatus.STOPPED).copy(statusOverride = "Installing Linux 42%"),
            english,
        )
        assertEquals("Installing Linux 42%", stopped.statusLine)

        val running = RuntimeNotificationStateBuilder.build(
            input(status = RuntimeStatus.RUNNING).copy(statusOverride = "Installing Linux 42%"),
            english,
        )
        assertTrue(running.statusLine.startsWith("OpenCode running on"))
    }

    @Test
    fun expandedText_hasSessionLineThenStatusLine() {
        val state = RuntimeNotificationStateBuilder.build(
            input(2, wakeLockHeld = true, status = RuntimeStatus.RUNNING, uptimeMinutes = 7),
            english,
        )
        assertEquals(
            "2 sessions (wake lock held)\nOpenCode running on 127.0.0.1:4096 · 7m uptime",
            state.expandedText,
        )
    }

    @Test
    fun togglingWakeLockTwiceReturnsToOriginalState() {
        val original = RuntimeNotificationStateBuilder.build(input(3, wakeLockHeld = false), english)
        val held = RuntimeNotificationStateBuilder.build(input(3, wakeLockHeld = true), english)
        val releasedAgain = RuntimeNotificationStateBuilder.build(input(3, wakeLockHeld = false), english)
        assertEquals(original, releasedAgain)
        assertTrue(held.contentText.endsWith("(wake lock held)"))
    }

    @Test
    fun exitIsTheOnlyActionThatStopsTheService() {
        val state = RuntimeNotificationStateBuilder.build(input(), english)
        assertEquals(
            listOf(RuntimeActionKind.EXIT, RuntimeActionKind.ACQUIRE_WAKE_LOCK, RuntimeActionKind.FLOAT),
            state.actions,
        )
        assertEquals(listOf(RuntimeActionKind.EXIT), state.actions.filter { it.stopsService })

        val held = RuntimeNotificationStateBuilder.build(input(wakeLockHeld = true), english)
        assertEquals(
            listOf(RuntimeActionKind.EXIT, RuntimeActionKind.RELEASE_WAKE_LOCK, RuntimeActionKind.FLOAT),
            held.actions,
        )
        assertEquals(listOf(RuntimeActionKind.EXIT), held.actions.filter { it.stopsService })
    }

    @Test
    fun negativeTerminalCountIsClamped() {
        val state = RuntimeNotificationStateBuilder.build(input(terminalSessions = -3), english)
        assertEquals(0, state.sessionCount)
        assertEquals("0 sessions", state.contentText)
    }
}