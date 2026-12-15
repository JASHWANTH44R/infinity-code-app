package com.infinitycode.terminal.sessions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalSessionRegistryTest {

    private val registry = TerminalSessionRegistry(maxSessions = 3)

    private fun changed(result: SessionResult): TerminalSessionsState {
        assertTrue("expected change but was $result", result is SessionResult.Changed)
        return (result as SessionResult.Changed).state
    }

    @Test
    fun createSelectAndCloseKeepTheRightActiveSession() {
        var state = registry.emptyState()
        state = changed(registry.create(state, id = "a", title = "Build"))
        state = changed(registry.create(state, id = "b", title = "Server"))
        assertEquals("b", state.activeId)
        assertEquals(2, state.runningCount)

        state = changed(registry.select(state, "a"))
        assertEquals("a", state.activeId)
        assertEquals(1, state.backgroundRunningCount)

        state = changed(registry.close(state, "a"))
        assertEquals("b", state.activeId)
        assertEquals(1, state.sessions.size)

        state = changed(registry.close(state, "b"))
        assertTrue(state.isEmpty)
        assertNull(state.activeId)
    }

    @Test
    fun titlesAreValidatedAndDeduplicated() {
        var state = changed(registry.create(registry.emptyState(), id = "a", title = "  Build   app "))
        assertEquals("Build app", state.sessions.single().title)

        assertTrue(registry.create(state, id = "b", title = "   ") is SessionResult.Rejected)
        assertTrue(registry.create(state, id = "b", title = "build app") is SessionResult.Rejected)
        assertEquals(
            SessionRejection.TOO_MANY_SESSIONS,
            (registry.create(
                changed(registry.create(changed(registry.create(state, "b", "One")), "c", "Two")),
                "d",
                "Three",
            ) as SessionResult.Rejected).reason,
        )
    }

    @Test
    fun renameRejectsUnknownAndTooLongTitles() {
        val state = changed(registry.create(registry.emptyState(), id = "a", title = "One"))
        assertEquals(
            SessionRejection.UNKNOWN_SESSION,
            (registry.rename(state, "zz", "Two") as SessionResult.Rejected).reason,
        )
        assertEquals(
            SessionRejection.TITLE_TOO_LONG,
            (registry.rename(state, "a", "x".repeat(41)) as SessionResult.Rejected).reason,
        )
        assertEquals("Two", changed(registry.rename(state, "a", "Two")).sessions.single().title)
    }

    @Test
    fun runningStateAndExitCodeTrackTheProcess() {
        var state = changed(registry.create(registry.emptyState(), id = "a", title = "Job"))
        state = changed(registry.markRunning(state, "a", isRunning = false, exitCode = 130))
        val record = state.sessions.single()
        assertFalse(record.isRunning)
        assertTrue(record.isExited)
        assertEquals(130, record.exitCode)
        assertEquals(0, state.runningCount)

        state = changed(registry.markRunning(state, "a", isRunning = true))
        assertNull(state.sessions.single().exitCode)
    }

    @Test
    fun backgroundSessionsAreKeptAliveAndReattached() {
        var state = changed(registry.create(registry.emptyState(), id = "a", title = "Build"))
        state = changed(registry.create(state, id = "b", title = "Server"))
        state = changed(registry.select(state, "b"))
        assertEquals(1, state.backgroundRunningCount)

        // The process layer still owns both ids after the app returns: both stay running.
        state = registry.reconcileAlive(state, aliveIds = setOf("a", "b"))
        assertEquals(2, state.runningCount)
        assertEquals("b", state.activeId)

        // "a" died while backgrounded: it is marked exited, not silently dropped.
        state = registry.reconcileAlive(state, aliveIds = setOf("b"))
        assertEquals(1, state.runningCount)
        assertTrue(state.sessions.first { it.id == "a" }.isExited)
    }

    @Test
    fun pinnedSessionsCannotBeClosedUntilUnpinned() {
        var state = changed(registry.create(registry.emptyState(), id = "a", title = "Long job"))
        state = changed(registry.setPinned(state, "a", pinned = true))
        assertEquals(
            SessionRejection.PROTECTED,
            (registry.close(state, "a") as SessionResult.Rejected).reason,
        )
        state = changed(registry.setPinned(state, "a", pinned = false))
        assertTrue(registry.close(state, "a") is SessionResult.Changed)
    }

    @Test
    fun defaultTitlesAvoidCollisions() {
        var state = changed(registry.create(registry.emptyState(), id = "a", title = registry.defaultTitle(registry.emptyState())))
        assertEquals("Session 1", state.sessions.single().title)
        state = changed(registry.create(state, id = "b", title = registry.defaultTitle(state)))
        assertEquals("Session 2", state.sessions.last().title)
    }
}
