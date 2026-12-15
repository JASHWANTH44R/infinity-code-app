package com.infinitycode.terminal.emulator

import android.view.KeyEvent
import android.view.MotionEvent
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import com.termux.view.TermuxSessionBridge

/**
 * [TerminalViewClient] for the vendored AntiGem Termux view: sticky Ctrl/Alt state comes
 * from Infinity's extra-keys state, copy-mode drives the selection toolbar, and a tap
 * re-shows the soft keyboard.
 */
class TermuxBridgeViewClient(
    private val viewRef: () -> TerminalView?,
    private val readControl: () -> Boolean,
    private val readAlt: () -> Boolean,
    private val onCopyModeChanged: (Boolean) -> Unit,
    private val onSingleTapUp: () -> Unit,
) : TerminalViewClient {

    override fun onScale(scale: Float): Float = scale

    override fun onSingleTapUp(e: MotionEvent?) {
        onSingleTapUp()
    }

    override fun shouldBackButtonBeMappedToEscape(): Boolean = false

    override fun shouldEnforceCharBasedInput(): Boolean = false

    override fun shouldUseCtrlSpaceWorkaround(): Boolean = true

    override fun isTerminalViewSelected(): Boolean = viewRef()?.hasFocus() == true

    override fun copyModeChanged(copyMode: Boolean) {
        onCopyModeChanged(copyMode)
    }

    override fun onKeyDown(keyCode: Int, e: KeyEvent?, session: TermuxSessionBridge?): Boolean = false

    override fun onKeyUp(keyCode: Int, e: KeyEvent?): Boolean = false

    override fun onLongPress(event: MotionEvent?): Boolean = false

    override fun readControlKey(): Boolean = readControl()

    override fun readAltKey(): Boolean = readAlt()

    override fun readShiftKey(): Boolean = false

    override fun readFnKey(): Boolean = false

    override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TermuxSessionBridge?): Boolean = false

    override fun onEmulatorSet() = Unit

    override fun logError(tag: String?, message: String?) = Unit

    override fun logWarn(tag: String?, message: String?) = Unit

    override fun logInfo(tag: String?, message: String?) = Unit

    override fun logDebug(tag: String?, message: String?) = Unit

    override fun logVerbose(tag: String?, message: String?) = Unit

    override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) = Unit

    override fun logStackTrace(tag: String?, e: Exception?) = Unit
}
