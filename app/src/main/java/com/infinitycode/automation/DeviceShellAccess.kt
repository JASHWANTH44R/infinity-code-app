package com.infinitycode.automation

import android.content.Context
import com.infinitycode.automation.shizuku.ShizukuShell
import com.infinitycode.engine.DeviceAccessDetector
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Executes a shell command on the Android host through the access the user enabled.
 *
 * Transports, in order of preference: Shizuku (shell user, no root needed), then root (`su -c`).
 * Wireless-ADB pairing is detected in ADB Connect but not wired into this entry point yet.
 */
object DeviceShellAccess {

    enum class Mode(val id: String, val label: String) {
        SHIZUKU("shizuku", "Shizuku"),
        ROOT("root", "Root"),
        NONE("none", "Unavailable"),
    }

    data class ShellResult(
        val exitCode: Int,
        val output: String,
    )

    fun mode(context: Context): Mode {
        ShizukuShell.refresh()
        return when {
            ShizukuShell.status.value.ready -> Mode.SHIZUKU
            DeviceAccessDetector.detect(context).rootAvailable -> Mode.ROOT
            else -> Mode.NONE
        }
    }

    fun describe(context: Context): String = when (mode(context)) {
        Mode.SHIZUKU -> "Shizuku (${ShizukuShell.status.value.userLabel})"
        Mode.ROOT -> "Root (su)"
        Mode.NONE -> "No shell access available"
    }

    suspend fun run(
        context: Context,
        command: String,
        timeoutSeconds: Int = 30,
    ): Result<ShellResult> = when (mode(context)) {
        Mode.SHIZUKU -> runShizuku(command, timeoutSeconds)
        Mode.ROOT -> runRoot(command, timeoutSeconds)
        Mode.NONE -> Result.failure(
            IllegalStateException(
                "No shell access is available. Turn on Shizuku or use a rooted device in Settings > ADB Connect.",
            ),
        )
    }

    private suspend fun runShizuku(command: String, timeoutSeconds: Int): Result<ShellResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val running = ShizukuShell.start(command)
                coroutineScope {
                    val output = StringBuilder()
                    val pump = launch(Dispatchers.IO) {
                        runCatching {
                            running.output.bufferedReader(Charsets.UTF_8).use { reader ->
                                val buffer = CharArray(4096)
                                while (true) {
                                    val read = reader.read(buffer)
                                    if (read < 0) break
                                    if (output.length < MAX_OUTPUT_CHARS) {
                                        output.append(buffer, 0, minOf(read, MAX_OUTPUT_CHARS - output.length))
                                    }
                                }
                            }
                        }
                    }

                    val seconds = timeoutSeconds.coerceIn(1, 300)
                    val exit = withTimeoutOrNull(seconds * 1_000L) {
                        withContext(Dispatchers.IO) { running.waitFor() }
                    }
                    if (exit == null) {
                        running.kill()
                        withTimeoutOrNull(2_000) { pump.join() }
                        throw IllegalStateException(
                            "Shell command timed out after ${seconds}s.\n${output.toString().take(2_000)}",
                        )
                    }
                    withTimeoutOrNull(5_000) { pump.join() }
                    ShellResult(exitCode = exit, output = output.toString())
                }
            }
        }

    private suspend fun runRoot(command: String, timeoutSeconds: Int): Result<ShellResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                val process = ProcessBuilder("su", "-c", command)
                    .redirectErrorStream(true)
                    .start()

                coroutineScope {
                    val output = StringBuilder()
                    val pump = launch(Dispatchers.IO) {
                        runCatching {
                            process.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                                val buffer = CharArray(4096)
                                while (true) {
                                    val read = reader.read(buffer)
                                    if (read < 0) break
                                    if (output.length < MAX_OUTPUT_CHARS) {
                                        output.append(buffer, 0, minOf(read, MAX_OUTPUT_CHARS - output.length))
                                    }
                                }
                            }
                        }
                    }

                    val seconds = timeoutSeconds.coerceIn(1, 300)
                    val finished = process.waitFor(seconds.toLong(), TimeUnit.SECONDS)
                    if (!finished) {
                        process.destroyForcibly()
                        withTimeoutOrNull(2_000) { pump.join() }
                        throw IllegalStateException(
                            "Shell command timed out after ${seconds}s.\n${output.toString().take(2_000)}",
                        )
                    }
                    withTimeoutOrNull(5_000) { pump.join() }
                    ShellResult(exitCode = process.exitValue(), output = output.toString())
                }
            }
        }

    private const val MAX_OUTPUT_CHARS = 32_000
}