package com.infinitycode.terminal

import android.util.Log
import androidx.compose.ui.text.AnnotatedString
import com.infinitycode.engine.ProotRunner
import com.infinitycode.model.LinuxDistro
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class GuestShellEnvironment(
    val distro: LinuxDistro,
    val shellName: String,
    val shellPath: String,
    val packageManager: String,
    val hasPython3: Boolean,
    val hasScriptUtil: Boolean,
    val python3Path: String = "/usr/bin/python3",
    val scriptPath: String = "/usr/bin/script",
) {
    val ptyModeLabel: String
        get() = when {
            hasPython3 -> "Kernel PTY (python3)"
            hasScriptUtil -> "PTY (script)"
            else -> "Pipe shell (install python3 for full PTY)"
        }
}

data class TerminalTabState(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "Terminal",
    val distro: LinuxDistro = LinuxDistro.UBUNTU_24_04,
    val workingDir: String = "/root/workspace",
    val shellName: String = "sh",
    val packageManager: String = "apt",
    val ptyMode: String = "Initializing…",
    val cols: Int = 80,
    val rows: Int = 24,
    val isRunning: Boolean = false,
    val usingAlternateScreen: Boolean = false,
    val exitCode: Int? = null,
    /**
     * Kept for previews and legacy Compose fallbacks. Live terminal tabs expose [buffer] plus
     * [revision] so the canvas renderer can read the scrollback without copying every cell.
     */
    val renderedLines: List<AnnotatedString> = emptyList(),
    val buffer: TerminalScreenBuffer? = null,
    val revision: Long = 0L,
    val cursorLine: Int = 0,
    val cursorColumn: Int = 0,
    val scrollbackLineCount: Int = 0,
    val applicationCursorKeys: Boolean = false,
    val bracketedPaste: Boolean = false,
    val errorBanner: String? = null,
)

/**
 * Detects real guest shell (`bash` vs `ash`) and package manager (`apt` vs `apk`) inside an
 * extracted Linux rootfs directory.
 */
object GuestEnvironmentDetector {

    fun detect(rootfsDir: File, distro: LinuxDistro): GuestShellEnvironment {
        val hasBash = File(rootfsDir, "bin/bash").exists() || File(rootfsDir, "usr/bin/bash").exists()
        val hasAsh = File(rootfsDir, "bin/ash").exists()
        val shellPath = when {
            hasBash && File(rootfsDir, "bin/bash").exists() -> "/bin/bash"
            hasBash -> "/usr/bin/bash"
            hasAsh -> "/bin/ash"
            else -> "/bin/sh"
        }
        val shellName = when {
            hasBash -> "bash"
            hasAsh -> "ash"
            else -> distro.shellName
        }

        val hasApt = File(rootfsDir, "usr/bin/apt-get").exists() || File(rootfsDir, "usr/bin/apt").exists()
        val hasApk = File(rootfsDir, "sbin/apk").exists() || File(rootfsDir, "usr/sbin/apk").exists()
        val pkgManager = when {
            hasApt -> "apt"
            hasApk -> "apk"
            else -> distro.packageManager
        }

        val python3Path = when {
            File(rootfsDir, "usr/bin/python3").exists() -> "/usr/bin/python3"
            File(rootfsDir, "bin/python3").exists() -> "/bin/python3"
            else -> "/usr/bin/python3"
        }
        val hasPython3 = File(rootfsDir, "usr/bin/python3").exists() || File(rootfsDir, "bin/python3").exists()

        val scriptPath = when {
            File(rootfsDir, "usr/bin/script").exists() -> "/usr/bin/script"
            File(rootfsDir, "bin/script").exists() -> "/bin/script"
            else -> "/usr/bin/script"
        }
        val hasScript = File(rootfsDir, "usr/bin/script").exists() || File(rootfsDir, "bin/script").exists()

        return GuestShellEnvironment(
            distro = distro,
            shellName = shellName,
            shellPath = shellPath,
            packageManager = pkgManager,
            hasPython3 = hasPython3,
            hasScriptUtil = hasScript,
            python3Path = python3Path,
            scriptPath = scriptPath,
        )
    }

    /**
     * Inline Python 3 PTY supervisor:
     * - Allocates a genuine Linux kernel PTY (`pty.openpty()`) so `isatty()==1`, `vim`/`nano` work,
     *   and raw `\x03` triggers real kernel `SIGINT` on the foreground process group.
     * - Explicitly configures `termios` (`ISIG`, `VINTR = \x03`) so Ctrl+C works reliably across kernels.
     * - Handles in-band resize control packets (`\x1b]9999;resize;ROWS;COLS\x07`) via `TIOCSWINSZ` + `SIGWINCH`
     *   without delaying `Esc` or ANSI arrow sequences.
     * - Reports real child exit code via `\x1b]9999;exit;CODE\x07`.
     */
    const val PYTHON_PTY_SUPERVISOR = """
import fcntl, os, pty, select, signal, struct, sys, termios

shell = sys.argv[1] if len(sys.argv) > 1 else "/bin/sh"
init_rows = int(sys.argv[2]) if len(sys.argv) > 2 else 24
init_cols = int(sys.argv[3]) if len(sys.argv) > 3 else 80

master_fd, slave_fd = pty.openpty()
fcntl.ioctl(slave_fd, termios.TIOCSWINSZ, struct.pack("HHHH", init_rows, init_cols, 0, 0))
try:
    attrs = termios.tcgetattr(slave_fd)
    attrs[3] = attrs[3] | termios.ISIG | termios.ICANON | termios.ECHO
    attrs[6][termios.VINTR] = b"\x03"
    termios.tcsetattr(slave_fd, termios.TCSANOW, attrs)
except Exception:
    pass

pid = os.fork()
if pid == 0:
    os.close(master_fd)
    os.setsid()
    try:
        fcntl.ioctl(slave_fd, termios.TIOCSCTTY, 0)
    except Exception:
        pass
    os.dup2(slave_fd, 0)
    os.dup2(slave_fd, 1)
    os.dup2(slave_fd, 2)
    if slave_fd > 2:
        os.close(slave_fd)
    os.environ["TERM"] = "xterm-256color"
    os.environ["COLORTERM"] = "truecolor"
    os.environ["HOME"] = "/root"
    os.environ["USER"] = "root"
    os.environ["SHELL"] = shell
    os.execvp(shell, [shell, "-i"])
    os._exit(127)

os.close(slave_fd)
in_buf = b""
OSC_PREFIX = b"\x1b]9999;resize;"

while True:
    try:
        rlist, _, _ = select.select([master_fd, 0], [], [], 0.15)
    except Exception:
        break
    if master_fd in rlist:
        try:
            data = os.read(master_fd, 4096)
            if not data:
                break
            os.write(1, data)
        except OSError:
            break
    if 0 in rlist:
        try:
            chunk = os.read(0, 4096)
            if not chunk:
                break
            in_buf += chunk
            while OSC_PREFIX in in_buf:
                idx = in_buf.index(OSC_PREFIX)
                if idx > 0:
                    os.write(master_fd, in_buf[:idx])
                rest = in_buf[idx + len(OSC_PREFIX):]
                bell = rest.find(b"\x07")
                if bell < 0:
                    in_buf = in_buf[idx:]
                    break
                spec = rest[:bell].decode("ascii", "ignore").split(";")
                if len(spec) == 2 and spec[0].isdigit() and spec[1].isdigit():
                    r, c = int(spec[0]), int(spec[1])
                    fcntl.ioctl(master_fd, termios.TIOCSWINSZ, struct.pack("HHHH", r, c, 0, 0))
                    try:
                        os.killpg(os.getpgid(pid), signal.SIGWINCH)
                    except Exception:
                        pass
                in_buf = rest[bell + 1:]
            if in_buf:
                osc_start = in_buf.find(b"\x1b]")
                if osc_start >= 0:
                    tail = in_buf[osc_start:]
                    if OSC_PREFIX.startswith(tail) or tail.startswith(OSC_PREFIX):
                        if osc_start > 0:
                            os.write(master_fd, in_buf[:osc_start])
                            in_buf = tail
                    else:
                        os.write(master_fd, in_buf)
                        in_buf = b""
                else:
                    os.write(master_fd, in_buf)
                    in_buf = b""
        except OSError:
            break

_, status = os.waitpid(pid, 0)
code = os.waitstatus_to_exitcode(status) if hasattr(os, "waitstatus_to_exitcode") else (status >> 8)
os.write(1, ("\x1b]9999;exit;" + str(code) + "\x07").encode("ascii"))
sys.exit(code)
"""
}

fun interface TerminalProcessFactory {
    fun create(
        distro: LinuxDistro,
        guestEnv: GuestShellEnvironment,
        workingDir: String,
        cols: Int,
        rows: Int,
        extraEnv: Map<String, String>,
    ): ProcessBuilder
}

/**
 * Interactive PTY-backed terminal tab session with real stdout, real stderr, real exit codes,
 * resize (`TIOCSWINSZ`), and Ctrl+C / raw key forwarding.
 */
class PtyTerminalSession(
    val id: String = UUID.randomUUID().toString(),
    private val distro: LinuxDistro,
    private val workingDir: String,
    private val guestEnv: GuestShellEnvironment,
    private val extraEnv: Map<String, String> = emptyMap(),
    initialCols: Int = 80,
    initialRows: Int = 24,
    private val processFactory: TerminalProcessFactory,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var reportedChildExitCode: Int? = null
    private val stdoutDecoder = Utf8StreamDecoder()
    private val stderrDecoder = Utf8StreamDecoder()
    private val rawSinkLock = Any()
    private var drainingWrites = false

    /**
     * Optional raw-byte tap used by the Termux-emulator terminal UI. The old canvas renderer keeps
     * using [screenBuffer]; when a raw sink is set the same bytes are also forwarded to it so the
     * Termux emulator sees the verbatim stream (including alternate screen and links).
     */
    @Volatile
    var rawSink: ((ByteArray, Int) -> Unit)? = null

    val screenBuffer = TerminalScreenBuffer(
        initialCols = initialCols,
        initialRows = initialRows,
        onControlOsc = { payload ->
            if (payload.startsWith("exit;")) {
                reportedChildExitCode = payload.removePrefix("exit;").toIntOrNull()
            }
        },
    )

    private val _state = MutableStateFlow(
        TerminalTabState(
            id = id,
            title = "${guestEnv.shellName} · ${workingDir.substringAfterLast('/').ifBlank { "/" }}",
            distro = distro,
            workingDir = workingDir,
            shellName = guestEnv.shellName,
            packageManager = guestEnv.packageManager,
            ptyMode = guestEnv.ptyModeLabel,
            cols = screenBuffer.cols,
            rows = screenBuffer.rows,
            buffer = screenBuffer,
        )
    )
    val state: StateFlow<TerminalTabState> = _state.asStateFlow()

    private var process: Process? = null
    @Volatile
    private var stdinStream: OutputStream? = null
    private val writeLock = Any()
    private val pendingWrites = ArrayDeque<ByteArray>()
    private var sessionJob: Job? = null

    fun start() {
        stopProcessOnly()
        synchronized(writeLock) {
            pendingWrites.clear()
        }
        reportedChildExitCode = null
        stdoutDecoder.reset()
        stderrDecoder.reset()
        screenBuffer.prepareForNewSession()
        val banner = "\u001b[36m[${distro.displayName} · ${guestEnv.shellName} · ${guestEnv.packageManager} · ${guestEnv.ptyModeLabel}]\u001b[0m\r\n" +
            "\u001b[90mcwd: $workingDir\u001b[0m\r\n"
        screenBuffer.feed(banner)
        val bannerBytes = banner.toByteArray(Charsets.UTF_8)
        rawSink?.invoke(bannerBytes, bannerBytes.size)
        publishSnapshot(isRunning = true, exitCode = null, error = null)

        sessionJob = scope.launch {
            try {
                val pb = processFactory.create(
                    distro = distro,
                    guestEnv = guestEnv,
                    workingDir = workingDir,
                    cols = screenBuffer.cols,
                    rows = screenBuffer.rows,
                    extraEnv = extraEnv,
                )
                val proc = pb.start()
                process = proc
                val out = proc.outputStream
                synchronized(writeLock) {
                    stdinStream = out
                    while (pendingWrites.isNotEmpty()) {
                        val queued = pendingWrites.removeFirst()
                        runCatching {
                            out.write(queued)
                            out.flush()
                        }
                    }
                }

                val stdoutJob = launch {
                    pumpStream(proc.inputStream, isStderr = false)
                }
                val stderrJob = launch {
                    pumpStream(proc.errorStream, isStderr = true)
                }

                stdoutJob.join()
                stderrJob.join()
                val rawExit = proc.waitFor()
                val finalExit = reportedChildExitCode ?: rawExit
                val color = if (finalExit == 0) "\u001b[32m" else "\u001b[31m"
                screenBuffer.feed("\r\n${color}[process exited with code $finalExit]\u001b[0m\r\n")
                publishSnapshot(isRunning = false, exitCode = finalExit, error = null)
            } catch (t: Throwable) {
                val msg = t.message ?: t.javaClass.simpleName
                screenBuffer.feed("\r\n\u001b[31m[terminal error: $msg]\u001b[0m\r\n")
                publishSnapshot(isRunning = false, exitCode = -1, error = msg)
            }
        }
    }

    /** Log without ever letting a logging failure (e.g. stub android.jar in plain JUnit) kill the pump. */
    private fun logPumpFailure(message: String, error: Throwable?) {
        runCatching {
            if (error != null) Log.e(TAG, message, error) else Log.i(TAG, message)
        }
    }

    private fun pumpStream(stream: InputStream, isStderr: Boolean) {
        val buf = ByteArray(4096)
        try {
            while (scope.isActive) {
                val n = stream.read(buf)
                if (n <= 0) break
                // Raw tap first: the Termux emulator must receive the bytes even if the legacy
                // screen-buffer parser ever chokes on an unusual sequence. Each consumer is
                // isolated so one failure can never kill the pump (the old silent catch here
                // left terminals frozen at their banner while the shell stayed alive).
                runCatching {
                    synchronized(rawSinkLock) {
                        rawSink?.invoke(buf, n)
                    }
                }.onFailure { logPumpFailure("rawSink failed; continuing pump", it) }
                val decoder = if (isStderr) stderrDecoder else stdoutDecoder
                val text = runCatching { decoder.decode(buf, n) }
                    .getOrElse { String(buf, 0, n, Charsets.UTF_8) }
                runCatching { screenBuffer.feed(text) }
                    .onFailure { logPumpFailure("screenBuffer.feed failed; continuing pump", it) }
                publishSnapshot(isRunning = process?.isAlive == true, exitCode = null, error = null)
            }
            logPumpFailure("terminal pump ended (stderr=$isStderr, processAlive=${process?.isAlive == true})", null)
        } catch (t: Throwable) {
            // Stream closed on process termination (or a genuine read failure: log it).
            logPumpFailure("terminal pump stopped (stderr=$isStderr): ${t.message}", null)
        }
    }

    fun sendBytes(bytes: ByteArray) {
        val shouldDrain: Boolean
        synchronized(writeLock) {
            if (pendingWrites.size < 512) {
                pendingWrites.addLast(bytes)
            }
            shouldDrain = !drainingWrites
            if (shouldDrain) drainingWrites = true
        }
        if (!shouldDrain) return
        scope.launch {
            while (true) {
                val next: ByteArray?
                val out: java.io.OutputStream?
                synchronized(writeLock) {
                    out = stdinStream
                    if (out == null || pendingWrites.isEmpty()) {
                        drainingWrites = false
                        next = null
                    } else {
                        next = pendingWrites.removeFirst()
                    }
                }
                if (next == null || out == null) break
                runCatching {
                    out.write(next)
                    out.flush()
                }
            }
        }
    }

    fun sendText(text: String) {
        sendBytes(text.toByteArray(Charsets.UTF_8))
    }

    /** User-visible session title (sessions drawer / tab). */
    fun rename(newTitle: String) {
        val clean = newTitle.trim().take(40)
        if (clean.isEmpty()) return
        _state.update { it.copy(title = clean) }
    }

    fun sendCtrlC() {
        sendBytes(byteArrayOf(0x03))
    }

    fun resize(cols: Int, rows: Int) {
        val clampedCols = cols.coerceIn(20, 240)
        val clampedRows = rows.coerceIn(6, 120)
        if (clampedCols == screenBuffer.cols && clampedRows == screenBuffer.rows) return
        screenBuffer.resize(clampedCols, clampedRows)
        if (guestEnv.hasPython3 && process?.isAlive == true) {
            // Send live TIOCSWINSZ resize packet to our Python PTY supervisor.
            sendText("\u001b]9999;resize;$clampedRows;$clampedCols\u0007")
        }
        publishSnapshot(
            isRunning = process?.isAlive == true,
            exitCode = _state.value.exitCode,
            error = _state.value.errorBanner,
        )
    }

    fun clear() {
        screenBuffer.clear()
        publishSnapshot(
            isRunning = process?.isAlive == true,
            exitCode = _state.value.exitCode,
            error = null,
        )
    }

    fun killProcess() {
        val proc = process
        if (proc != null && proc.isAlive) {
            proc.destroyForcibly()
            screenBuffer.feed("\r\n\u001b[33m[process killed by user]\u001b[0m\r\n")
            publishSnapshot(isRunning = false, exitCode = 137, error = null)
        }
    }

    fun getCopyableText(): String = screenBuffer.getPlainText(includeScrollback = true)

    fun dispose() {
        stopProcessOnly()
        scope.cancel()
    }

    private fun stopProcessOnly() {
        sessionJob?.cancel()
        sessionJob = null
        runCatching { stdinStream?.close() }
        stdinStream = null
        runCatching { process?.destroyForcibly() }
        process = null
    }

    private fun publishSnapshot(isRunning: Boolean, exitCode: Int?, error: String?) {
        _state.update { current ->
            current.copy(
                cols = screenBuffer.cols,
                rows = screenBuffer.rows,
                isRunning = isRunning,
                usingAlternateScreen = screenBuffer.usingAlternateScreen,
                exitCode = exitCode ?: if (isRunning) null else current.exitCode,
                buffer = screenBuffer,
                revision = screenBuffer.revision,
                cursorLine = screenBuffer.cursorRow,
                cursorColumn = screenBuffer.cursorCol,
                scrollbackLineCount = screenBuffer.scrollbackSize(),
                applicationCursorKeys = screenBuffer.applicationCursorKeys,
                bracketedPaste = screenBuffer.bracketedPaste,
                errorBanner = error,
            )
        }
    }

    companion object {
        private const val TAG = "InfinityTerminal"

        fun defaultProotProcessFactory(prootRunner: ProotRunner): TerminalProcessFactory =
            TerminalProcessFactory { distro, guestEnv, workingDir, cols, rows, extraEnv ->
                val guestCommand = when {
                    guestEnv.hasPython3 -> listOf(
                        guestEnv.python3Path,
                        "-u",
                        "-c",
                        GuestEnvironmentDetector.PYTHON_PTY_SUPERVISOR,
                        guestEnv.shellPath,
                        rows.toString(),
                        cols.toString(),
                    )
                    guestEnv.hasScriptUtil -> listOf(
                        guestEnv.scriptPath,
                        "-qefc",
                        "${guestEnv.shellPath} -i",
                        "/dev/null",
                    )
                    else -> listOf(guestEnv.shellPath, "-i")
                }
                val envWithSize = extraEnv + mapOf(
                    "COLUMNS" to cols.toString(),
                    "LINES" to rows.toString(),
                    "TERM" to "xterm-256color",
                    "COLORTERM" to "truecolor",
                    "PS1" to "\\u@infinity:\\w\\$ ",
                )
                prootRunner.buildProcessBuilder(
                    distro = distro,
                    guestCommand = guestCommand,
                    extraEnv = envWithSize,
                    workingDirectory = workingDir,
                    mergeStderr = false,
                )
            }
    }
}
