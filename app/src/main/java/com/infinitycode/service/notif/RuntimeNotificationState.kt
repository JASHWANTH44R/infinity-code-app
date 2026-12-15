package com.infinitycode.service.notif

/**
 * Pure, Android-free state for the foreground-service notification.
 *
 * The service builds its notification only from this state; all strings are supplied by
 * [RuntimeNotificationStrings] so the same logic is unit-testable on the plain JVM.
 */

/** What the OpenCode runtime is doing right now (expanded second line). */
enum class RuntimeStatus {
    RUNNING,
    STARTING,
    STOPPED,
    ERROR,
}

/** One notification action. Only [EXIT] stops the service. */
enum class RuntimeActionKind(val stopsService: Boolean) {
    EXIT(stopsService = true),
    ACQUIRE_WAKE_LOCK(stopsService = false),
    RELEASE_WAKE_LOCK(stopsService = false),
    FLOAT(stopsService = false),
}

enum class RuntimePriority {
    LOW,
    HIGH,
}

data class RuntimeNotificationInput(
    /** Number of open terminal tabs. */
    val terminalSessions: Int,
    /** True while an agent/chat is streaming (counts as one extra session). */
    val chatWorking: Boolean,
    val wakeLockHeld: Boolean,
    val status: RuntimeStatus,
    val port: Int,
    val uptimeMinutes: Long,
    /** Installation/progress text shown only while no OpenCode runtime status exists. */
    val statusOverride: String? = null,
)

data class RuntimeNotificationState(
    val sessionCount: Int,
    /** Collapsed content text: "N sessions" plus the wake-lock suffix when held. */
    val contentText: String,
    /** Expanded second line: the OpenCode status. */
    val statusLine: String,
    /** Big-text body: content text on the first line, status on the second. */
    val expandedText: String,
    val priority: RuntimePriority,
    val wakeLockHeld: Boolean,
    /** Ordered: Exit, wake-lock toggle, Float. */
    val actions: List<RuntimeActionKind>,
)

/** All user-facing strings, resolved from Android resources in the service. */
interface RuntimeNotificationStrings {
    fun sessions(count: Int): String
    fun wakeLockHeld(base: String): String
    fun statusRunning(port: Int, uptimeMinutes: Long): String
    fun statusStarting(port: Int): String
    fun statusStopped(): String
    fun statusError(): String
}

object RuntimeNotificationStateBuilder {

    fun build(
        input: RuntimeNotificationInput,
        strings: RuntimeNotificationStrings,
    ): RuntimeNotificationState {
        val sessionCount = input.terminalSessions.coerceAtLeast(0) + if (input.chatWorking) 1 else 0
        val sessions = strings.sessions(sessionCount)
        val contentText = if (input.wakeLockHeld) strings.wakeLockHeld(sessions) else sessions
        val derivedStatusLine = when (input.status) {
            RuntimeStatus.RUNNING -> strings.statusRunning(
                port = input.port,
                uptimeMinutes = input.uptimeMinutes.coerceAtLeast(0L),
            )
            RuntimeStatus.STARTING -> strings.statusStarting(input.port)
            RuntimeStatus.STOPPED -> strings.statusStopped()
            RuntimeStatus.ERROR -> strings.statusError()
        }
        // While OpenCode is running/starting/failing its own status wins; otherwise a transient
        // installation/progress line (e.g. "Installing Linux 42%") fills the second line.
        val statusLine = when (input.status) {
            RuntimeStatus.RUNNING, RuntimeStatus.STARTING, RuntimeStatus.ERROR -> derivedStatusLine
            RuntimeStatus.STOPPED -> input.statusOverride ?: derivedStatusLine
        }
        val toggle = if (input.wakeLockHeld) {
            RuntimeActionKind.RELEASE_WAKE_LOCK
        } else {
            RuntimeActionKind.ACQUIRE_WAKE_LOCK
        }
        return RuntimeNotificationState(
            sessionCount = sessionCount,
            contentText = contentText,
            statusLine = statusLine,
            expandedText = "$contentText\n$statusLine",
            priority = if (input.wakeLockHeld) RuntimePriority.HIGH else RuntimePriority.LOW,
            wakeLockHeld = input.wakeLockHeld,
            actions = listOf(RuntimeActionKind.EXIT, toggle, RuntimeActionKind.FLOAT),
        )
    }
}