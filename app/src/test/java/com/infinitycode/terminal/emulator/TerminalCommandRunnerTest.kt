package com.infinitycode.terminal.emulator

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalCommandRunnerTest {

    private class FakeIo(
        private val output: String,
        private val exitCode: Int,
        private val alive: Boolean = true,
        private val respond: Boolean = true,
    ) : TerminalSessionIo {
        private val buffer = StringBuilder()
        var sent: String? = null

        override fun sendCommand(command: String) {
            sent = command
            if (!respond) return
            val token = command.substringAfter("printf '\\n%s%s\\n' ").substringBefore(' ')
            buffer.append("\n$command\n")
            if (output.isNotEmpty()) buffer.append(output).append('\n')
            buffer.append(token).append(exitCode).append('\n')
        }

        override fun transcript(): String = buffer.toString()
        override fun isAlive(): Boolean = alive
    }

    @Test
    fun capturesOutputAndExitCode() = runBlocking {
        val io = FakeIo(output = "hello\nworld", exitCode = 0)
        val outcome = TerminalCommandRunner(io).run("echo hi", pollMs = 0, sleep = {})
        assertEquals(0, outcome.exitCode)
        assertEquals("hello\nworld", outcome.output)
        assertFalse(outcome.timedOut)
        assertTrue(io.sent!!.startsWith("echo hi 2>&1;"))
    }

    @Test
    fun reportsNonZeroExitCode() = runBlocking {
        val io = FakeIo(output = "boom", exitCode = 2)
        val outcome = TerminalCommandRunner(io).run("false", pollMs = 0, sleep = {})
        assertEquals(2, outcome.exitCode)
        assertEquals("boom", outcome.output)
    }

    @Test
    fun timesOutWhenTheShellNeverAnswers() = runBlocking {
        val io = FakeIo(output = "", exitCode = 0, respond = false)
        val outcome = TerminalCommandRunner(io).run("sleep 999", timeoutMs = 1, pollMs = 0, sleep = {})
        assertTrue(outcome.timedOut)
        assertNull(outcome.exitCode)
    }

    @Test
    fun stopsWaitingWhenTheSessionIsGone() = runBlocking {
        val io = FakeIo(output = "", exitCode = 0, alive = false, respond = false)
        val outcome = TerminalCommandRunner(io).run("anything", pollMs = 0, sleep = {})
        assertTrue(outcome.timedOut)
    }
}
