package com.infinitycode.terminal.sessions

/**
 * Pure state for terminal sessions, independent of Android/Views.
 *
 * The registry is a small state machine: it owns the ordered session list, the active id and the
 * running/exit state. The UI only renders [TerminalSessionsState] and the service only asks for
 * [TerminalSessionsState.runningCount] to update the foreground notification.
 */
data class TerminalSessionRecord(
    val id: String,
    val title: String,
    val isRunning: Boolean = true,
    val exitCode: Int? = null,
    val isPinned: Boolean = false,
    val workingDir: String? = null,
) {
    val isExited: Boolean get() = !isRunning
}

data class TerminalSessionsState(
    val sessions: List<TerminalSessionRecord> = emptyList(),
    val activeId: String? = null,
) {
    val active: TerminalSessionRecord?
        get() = sessions.firstOrNull { it.id == activeId } ?: sessions.firstOrNull()

    val runningCount: Int get() = sessions.count { it.isRunning }

    /** Running sessions other than the active one; these are the ones kept alive in the background. */
    val backgroundRunningCount: Int get() = sessions.count { it.isRunning && it.id != active?.id }

    val isEmpty: Boolean get() = sessions.isEmpty()
}

/** Why a session change was refused; the UI shows a string resource for it. */
enum class SessionRejection { EMPTY_TITLE, TITLE_TOO_LONG, TOO_MANY_SESSIONS, DUPLICATE_TITLE, UNKNOWN_SESSION, PROTECTED }

sealed class SessionResult {
    data class Changed(val state: TerminalSessionsState) : SessionResult()
    data class Rejected(val reason: SessionRejection) : SessionResult()
}

/**
 * Deterministic session registry. Every mutating call returns the new immutable state so it can be
 * unit-tested without a device and driven from a ViewModel.
 */
class TerminalSessionRegistry(private val maxSessions: Int = 12) {

    fun emptyState(): TerminalSessionsState = TerminalSessionsState()

    fun create(
        state: TerminalSessionsState,
        id: String,
        title: String,
        workingDir: String? = null,
    ): SessionResult {
        if (state.sessions.size >= maxSessions) return SessionResult.Rejected(SessionRejection.TOO_MANY_SESSIONS)
        val clean = sanitizeTitle(title) ?: return SessionResult.Rejected(SessionRejection.EMPTY_TITLE)
        if (state.sessions.any { it.title.equals(clean, ignoreCase = true) }) {
            return SessionResult.Rejected(SessionRejection.DUPLICATE_TITLE)
        }
        val record = TerminalSessionRecord(id = id, title = clean, workingDir = workingDir)
        return SessionResult.Changed(state.copy(sessions = state.sessions + record, activeId = id))
    }

    fun select(state: TerminalSessionsState, id: String): SessionResult {
        if (state.sessions.none { it.id == id }) return SessionResult.Rejected(SessionRejection.UNKNOWN_SESSION)
        return SessionResult.Changed(state.copy(activeId = id))
    }

    fun rename(state: TerminalSessionsState, id: String, title: String): SessionResult {
        if (state.sessions.none { it.id == id }) return SessionResult.Rejected(SessionRejection.UNKNOWN_SESSION)
        val clean = sanitizeTitle(title) ?: return SessionResult.Rejected(SessionRejection.EMPTY_TITLE)
        if (clean.length > MAX_TITLE_LENGTH) return SessionResult.Rejected(SessionRejection.TITLE_TOO_LONG)
        if (state.sessions.any { it.id != id && it.title.equals(clean, ignoreCase = true) }) {
            return SessionResult.Rejected(SessionRejection.DUPLICATE_TITLE)
        }
        return SessionResult.Changed(
            state.copy(sessions = state.sessions.map { if (it.id == id) it.copy(title = clean) else it }),
        )
    }

    fun markRunning(
        state: TerminalSessionsState,
        id: String,
        isRunning: Boolean,
        exitCode: Int? = null,
    ): SessionResult {
        if (state.sessions.none { it.id == id }) return SessionResult.Rejected(SessionRejection.UNKNOWN_SESSION)
        return SessionResult.Changed(
            state.copy(
                sessions = state.sessions.map {
                    if (it.id == id) it.copy(isRunning = isRunning, exitCode = if (isRunning) null else exitCode) else it
                },
            ),
        )
    }

    /**
     * Closes a session. Pinned sessions must be unpinned first so a long-running background job is
     * never closed by accident. The active id moves to the previous neighbour, matching tab behaviour.
     */
    fun close(state: TerminalSessionsState, id: String): SessionResult {
        val index = state.sessions.indexOfFirst { it.id == id }
        if (index < 0) return SessionResult.Rejected(SessionRejection.UNKNOWN_SESSION)
        if (state.sessions[index].isPinned) return SessionResult.Rejected(SessionRejection.PROTECTED)
        val remaining = state.sessions.filterNot { it.id == id }
        val nextActive = when {
            state.activeId != id -> state.activeId
            remaining.isEmpty() -> null
            else -> remaining[(index - 1).coerceAtLeast(0)].id
        }
        return SessionResult.Changed(state.copy(sessions = remaining, activeId = nextActive))
    }

    fun setPinned(state: TerminalSessionsState, id: String, pinned: Boolean): SessionResult {
        if (state.sessions.none { it.id == id }) return SessionResult.Rejected(SessionRejection.UNKNOWN_SESSION)
        return SessionResult.Changed(
            state.copy(sessions = state.sessions.map { if (it.id == id) it.copy(isPinned = pinned) else it }),
        )
    }

    /**
     * Reconciles the registry with the set of ids the process layer still owns after the app returns
     * from the background: sessions still alive stay running, everything else is marked exited so the
     * user can see which session died and why. The active id falls back to a surviving session.
     */
    fun reconcileAlive(state: TerminalSessionsState, aliveIds: Set<String>): TerminalSessionsState {
        val sessions = state.sessions.map {
            val alive = it.id in aliveIds
            it.copy(isRunning = alive, exitCode = if (alive) null else it.exitCode)
        }
        val active = state.activeId?.takeIf { id -> sessions.any { it.id == id } } ?: sessions.firstOrNull()?.id
        return state.copy(sessions = sessions, activeId = active)
    }

    fun defaultTitle(existing: TerminalSessionsState): String {
        var n = existing.sessions.size + 1
        val used = existing.sessions.map { it.title.lowercase() }.toSet()
        while ("session $n" in used) n++
        return "Session $n"
    }

    companion object {
        const val MAX_TITLE_LENGTH = 40

        fun sanitizeTitle(title: String): String? {
            val clean = title.trim().replace(Regex("\\s+"), " ")
            return clean.ifBlank { null }
        }
    }
}
