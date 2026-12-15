package com.infinitycode.mcp.local

import android.content.Context
import com.infinitycode.automation.AutomationToolCallResult
import com.infinitycode.automation.AutomationToolSchema
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.engine.ProotRunner
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Terminal preset: runs a shell command inside the unprivileged PRoot Linux environment and
 * returns its exit code and output. This is the same execution path OpenCode itself uses; nothing
 * runs on the Android host.
 */
class TerminalToolset(context: Context) : LocalMcpToolset {

    private val appContext = context.applicationContext
    private val prefsRepo = InstallPreferencesRepository(appContext)
    private val proot = ProotRunner(appContext)

    override val path: String = "/terminal"
    override val serverName: String = "terminal_mcp"
    override val instructions: String =
        "Run shell commands inside the Linux environment. Commands run in the unprivileged PRoot " +
            "rootfs; use working_dir for a specific folder and timeout_seconds for long builds."

    override fun tools(): List<AutomationToolSchema> = listOf(
        AutomationToolSchema(
            name = TOOL_RUN,
            description = "Run a shell command inside the Linux environment and return its output.",
            inputSchema = McpSchemas.objectSchema(
                properties = mapOf(
                    "command" to McpSchemas.string("Shell command to run, for example `ls -la /root/workspace`."),
                    "working_dir" to McpSchemas.string("Guest working directory (default /root/workspace)."),
                    "timeout_seconds" to McpSchemas.integer(
                        "How long to wait before killing the command (1–300, default 60).",
                        minimum = 1,
                        maximum = 300,
                    ),
                ),
                required = listOf("command"),
            ),
        ),
        AutomationToolSchema(
            name = TOOL_STATUS,
            description = "Report the Linux distribution and whether the terminal environment is ready.",
            inputSchema = McpSchemas.objectSchema(emptyMap()),
        ),
    )

    override suspend fun execute(toolName: String, arguments: JSONObject): AutomationToolCallResult =
        when (toolName) {
            TOOL_RUN -> runCommand(arguments)
            TOOL_STATUS -> status()
            else -> mcpFail("Unknown terminal tool '$toolName'.")
        }

    private suspend fun status(): AutomationToolCallResult {
        val prefs = prefsRepo.getSnapshot()
        val rootfs = proot.rootfsDir(prefs.selectedDistro)
        return mcpJson(
            JSONObject()
                .put("distro", prefs.selectedDistro.id)
                .put("distro_name", prefs.selectedDistro.displayName)
                .put("linux_installed", prefs.linuxInstalled)
                .put("rootfs_present", rootfs.exists())
                .put("proot_present", proot.prootBinary.exists())
                .put("default_working_dir", "/root/workspace"),
        )
    }

    private suspend fun runCommand(arguments: JSONObject): AutomationToolCallResult = withContext(Dispatchers.IO) {
        val command = arguments.optString("command", "").trim()
        if (command.isEmpty()) return@withContext mcpFail("Missing required 'command'.")
        val prefs = prefsRepo.getSnapshot()
        if (!prefs.linuxInstalled) return@withContext mcpFail("Linux environment is not installed.")
        val rootfs = proot.rootfsDir(prefs.selectedDistro)
        if (!rootfs.exists()) return@withContext mcpFail("Linux rootfs is missing.")

        val timeoutSeconds = arguments.optInt("timeout_seconds", 60).coerceIn(1, 300)
        val workingDir = arguments.optString("working_dir", "/root/workspace").trim().ifBlank { "/root/workspace" }

        val process = try {
            proot.buildProcessBuilder(
                distro = prefs.selectedDistro,
                guestCommand = listOf("/bin/sh", "-lc", command),
                workingDirectory = workingDir,
            ).start()
        } catch (t: Throwable) {
            return@withContext mcpFail("Could not start the command: ${t.message ?: t.javaClass.simpleName}")
        }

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

            val finished = process.waitFor(timeoutSeconds.toLong(), TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                kotlinx.coroutines.withTimeoutOrNull(2_000) { pump.join() }
                return@coroutineScope mcpFail(
                    "Command timed out after ${timeoutSeconds}s and was killed.\n" +
                        output.toString().take(4_000),
                )
            }
            kotlinx.coroutines.withTimeoutOrNull(5_000) { pump.join() }
            mcpJson(
                JSONObject()
                    .put("exit_code", process.exitValue())
                    .put("timed_out", false)
                    .put("output", output.toString().take(MAX_OUTPUT_CHARS)),
            )
        }
    }

    private companion object {
        const val TOOL_RUN = "terminal_run_command"
        const val TOOL_STATUS = "terminal_get_status"
        const val MAX_OUTPUT_CHARS = 32_000
    }
}