package com.infinitycode.terminal.emulator

import android.util.Log
import com.termux.terminal.TerminalBuffer
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalOutput
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient

/**
 * Bridges Infinity Code's own PTY process (our PRoot supervisor) to Termux's Apache-2.0
 * [TerminalEmulator]. Termux's own [TerminalSession] is not used because it is final and spawns the
 * shell through its native JNI; we only want the emulation and rendering classes.
 *
 * - bytes from the PTY go in through [feed];
 * - bytes the emulator wants to send (key responses, mouse, OSC replies) go out through [onWrite];
 * - the emulator is resized with [resize] and rendered elsewhere with TerminalRenderer.
 */
class TermuxEmulatorBridge(
    columns: Int,
    rows: Int,
    cellWidthPixels: Int,
    cellHeightPixels: Int,
    transcriptRows: Int = 2000,
    private val onWrite: (ByteArray, Int, Int) -> Unit,
    private val onTitle: (String) -> Unit = {},
    private val onBell: () -> Unit = {},
    private val onClipboardCopy: (String) -> Unit = {},
    private val onClipboardPasteRequest: () -> String? = { null },
    private val onScreenUpdate: () -> Unit = {},
    private val onCursorStateChange: (Boolean) -> Unit = {},
) {
    private var cursorStyle: Int? = null

    /** Bumped on every screen update so the Android view can redraw without polling. */
    val revision = kotlinx.coroutines.flow.MutableStateFlow(0L)

    private fun notifyScreenUpdate() {
        revision.value = revision.value + 1
        onScreenUpdate()
    }

    val output = object : TerminalOutput() {
        override fun write(data: ByteArray, offset: Int, count: Int) = onWrite(data, offset, count)
        override fun titleChanged(title: String, iconName: String) = onTitle(title.orEmpty())
        override fun onCopyTextToClipboard(text: String) {
            if (text.isNotEmpty()) onClipboardCopy(text)
        }

        override fun onPasteTextFromClipboard() {
            onClipboardPasteRequest()?.let { text ->
                if (text.isNotEmpty()) {
                    val bytes = text.toByteArray(Charsets.UTF_8)
                    onWrite(bytes, 0, bytes.size)
                }
            }
        }

        override fun onBell() = this@TermuxEmulatorBridge.onBell()
        override fun onColorsChanged() = notifyScreenUpdate()
    }

    private val client = object : TerminalSessionClient {
        override fun onTextChanged(session: TerminalSession?) = notifyScreenUpdate()
        override fun onTitleChanged(session: TerminalSession?) = notifyScreenUpdate()
        override fun onSessionFinished(session: TerminalSession?) = Unit
        override fun onCopyTextToClipboard(session: TerminalSession?, text: String?) {
            if (!text.isNullOrEmpty()) onClipboardCopy(text)
        }

        override fun onPasteTextFromClipboard(session: TerminalSession?) {
            output.onPasteTextFromClipboard()
        }

        override fun onBell(session: TerminalSession?) = this@TermuxEmulatorBridge.onBell()
        override fun onColorsChanged(session: TerminalSession?) = notifyScreenUpdate()
        override fun onTerminalCursorStateChange(state: Boolean) = onCursorStateChange(state)
        override fun getTerminalCursorStyle(): Int? = cursorStyle
        override fun logError(tag: String?, message: String?) { Log.e(TAG, "$tag: $message") }
        override fun logWarn(tag: String?, message: String?) { Log.w(TAG, "$tag: $message") }
        override fun logInfo(tag: String?, message: String?) { Log.i(TAG, "$tag: $message") }
        override fun logDebug(tag: String?, message: String?) { Log.d(TAG, "$tag: $message") }
        override fun logVerbose(tag: String?, message: String?) { Log.v(TAG, "$tag: $message") }
        override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {
            Log.e(TAG, "$tag: $message", e)
        }

        override fun logStackTrace(tag: String?, e: Exception?) {
            Log.e(TAG, tag, e)
        }
    }

    val emulator: TerminalEmulator = TerminalEmulator(
        output,
        columns.coerceAtLeast(2),
        rows.coerceAtLeast(2),
        cellWidthPixels,
        cellHeightPixels,
        transcriptRows,
        client,
    )

    var columns: Int = emulator.mColumns
        private set
    var rows: Int = emulator.mRows
        private set

    fun feed(data: ByteArray, count: Int = data.size) {
        emulator.append(data, count)
        notifyScreenUpdate()
    }

    fun feed(text: String) = feed(text.toByteArray(Charsets.UTF_8))

    /** Resizes the emulator; returns true when the grid actually changed. */
    fun resize(columns: Int, rows: Int, cellWidthPixels: Int, cellHeightPixels: Int): Boolean {
        val clampedCols = columns.coerceIn(2, 512)
        val clampedRows = rows.coerceIn(2, 512)
        if (clampedCols == this.columns && clampedRows == this.rows) {
            this.columns = clampedCols
            this.rows = clampedRows
            return false
        }
        emulator.resize(clampedCols, clampedRows, cellWidthPixels, cellHeightPixels)
        this.columns = emulator.mColumns
        this.rows = emulator.mRows
        return true
    }

    fun setCursorStyle(style: Int?) {
        cursorStyle = style
        emulator.setCursorStyle()
    }

    /**
     * Applies our theme palette to Termux's 256-colour table: the named ANSI 0-15 entries, a
     * generated 6x6x6 colour cube and grey ramp, then the default foreground/background/cursor
     * indices (256-258) Termux's renderer looks up.
     */
    fun applyPalette(ansi: List<Int>, foreground: Int, background: Int, cursor: Int) {
        val colors = emulator.mColors.mCurrentColors
        if (colors.size < 259) return
        for (i in 0 until 16) {
            colors[i] = ansi.getOrNull(i) ?: colors[i]
        }
        for (i in 16..231) {
            val n = i - 16
            val r = (n / 36) * 51
            val g = ((n % 36) / 6) * 51
            val b = (n % 6) * 51
            colors[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        for (i in 232..255) {
            val gray = 8 + (i - 232) * 10
            colors[i] = (0xFF shl 24) or (gray shl 16) or (gray shl 8) or gray
        }
        colors[256] = foreground
        colors[257] = background
        colors[258] = cursor
        notifyScreenUpdate()
    }

    val screen: TerminalBuffer get() = emulator.screen

    fun title(): String = emulator.title.orEmpty()

    fun isAlternateBufferActive(): Boolean = emulator.isAlternateBufferActive

    fun transcriptText(): String = emulator.screen.transcriptText.orEmpty()

    fun selectedText(x1: Int, y1: Int, x2: Int, y2: Int): String =
        emulator.screen.getSelectedText(x1, y1, x2, y2).orEmpty()

    fun clearTranscript() {
        emulator.screen.clearTranscript()
        notifyScreenUpdate()
    }

    private companion object {
        const val TAG = "InfinityTerminal"
    }
}
