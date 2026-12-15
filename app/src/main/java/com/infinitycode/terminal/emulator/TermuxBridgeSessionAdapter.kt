package com.infinitycode.terminal.emulator

import com.termux.terminal.TerminalEmulator
import com.termux.view.TermuxSessionBridge
import java.nio.charset.StandardCharsets

/**
 * Adapts Infinity Code's [TermuxEmulatorBridge] (fed by the PRoot PTY) to the vendored
 * AntiGem Termux [com.termux.view.TerminalView] session surface, so the Termux view can
 * drive our emulator without a JNI TerminalSession process.
 */
class TermuxBridgeSessionAdapter(
    private val bridge: TermuxEmulatorBridge,
) : TermuxSessionBridge {

    @Volatile
    var cellWidthPx: Int = 1

    @Volatile
    var cellHeightPx: Int = 1

    override fun getEmulator(): TerminalEmulator = bridge.emulator

    override fun write(text: String) {
        if (text.isEmpty()) return
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        bridge.output.write(bytes, 0, bytes.size)
    }

    override fun writeCodePoint(prependEscape: Boolean, codePoint: Int) {
        val sb = StringBuilder()
        if (prependEscape) sb.append('')
        sb.appendCodePoint(codePoint)
        write(sb.toString())
    }

    override fun updateSize(columns: Int, rows: Int) {
        bridge.resize(columns, rows, cellWidthPx, cellHeightPx)
    }

    override fun onPasteTextFromClipboard() {
        bridge.output.onPasteTextFromClipboard()
    }

    override fun onCopyTextToClipboard(text: String) {
        bridge.output.onCopyTextToClipboard(text)
    }
}
