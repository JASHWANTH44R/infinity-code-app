package com.infinitycode.terminal.emulator

import kotlinx.coroutines.delay

/**
 * The "run this command" contract used by installers, REA and agents. Installers/REA currently run
 * through ProotRunner too; this API lets the same work be driven through a live terminal session and
 * capture its output, with identical behaviour for the caller.
 *
 * The command is written, followed by an echo of a unique marker and the shell's `$?`, and the
 * transcript is polled until the marker appears. Everything between is returned as [CommandOutcome].
 */
interface TerminalSessionIo {
    /** Write a raw command line to the session (the implementation appends the newline). */
    fun sendCommand(command: String)

    /** Current terminal transcript (scrollback included). */
    fun transcript(): String

    /** False once the shell has exited, so the runner does not wait for a marker that can never come. */
    fun isAlive(): Boolean = true
}

data class CommandOutcome(
    val exitCode: Int?,
    val output: String,
    val timedOut: Boolean,
)

class TerminalCommandRunner(
    private val io: TerminalSessionIo,
    private val marker: String = "__INFINITY_CMD_DONE__",
) {
    suspend fun run(
        command: String,
        timeoutMs: Long = 120_000,
        pollMs: Long = 80,
        sleep: suspend (Long) -> Unit = { delay(it) },
    ): CommandOutcome {
        val token = "$marker${System.nanoTime().toString(36)}"
        val before = io.transcript()
        io.sendCommand("$command 2>&1; printf '\\n%s%s\\n' $token \$?")

        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!io.isAlive()) break
            val transcript = io.transcript()
            val index = findMarker(transcript, token, before.length.coerceAtMost(transcript.length))
            if (index >= 0) {
                val after = transcript.substring(index + token.length).trimStart()
                val code = after.takeWhile { it.isDigit() || it == '-' }.toIntOrNull()
                val startOffset = before.length.coerceAtMost(index)
                val body = transcript.substring(startOffset, index).let(::stripEcho)
                return CommandOutcome(exitCode = code, output = body.trim(), timedOut = false)
            }
            if (pollMs > 0) sleep(pollMs)
        }
        val tail = io.transcript().let { if (it.length > before.length) it.substring(before.length) else "" }
        return CommandOutcome(exitCode = null, output = stripEcho(tail).trim(), timedOut = true)
    }

    /** Removes the echoed command line so callers get only the program output. */
    private fun stripEcho(text: String): String {
        val lines = text.lines().dropWhile { it.isBlank() }
        if (lines.isEmpty()) return text
        return lines.drop(1).joinToString("\n")
    }

    /**
     * The shell echoes the command line containing the marker, so only accept an occurrence that
     * starts a line and is immediately followed by the exit code (the real `printf` marker).
     */
    private fun findMarker(transcript: String, token: String, fromIndex: Int): Int {
        var index = transcript.indexOf(token, fromIndex)
        while (index >= 0) {
            val startsLine = index > 0 && transcript[index - 1] == '\n'
            val next = transcript.getOrNull(index + token.length)
            val hasCode = next != null && (next.isDigit() || next == '-')
            if (startsLine && hasCode) return index
            index = transcript.indexOf(token, index + token.length)
        }
        return -1
    }
}
