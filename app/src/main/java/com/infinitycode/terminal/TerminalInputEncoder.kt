package com.infinitycode.terminal

/**
 * Terminal key names the on-screen key row and hardware keyboard both understand.
 */
enum class TerminalKey {
    ESC,
    TAB,
    ENTER,
    BACKSPACE,
    DELETE,
    INSERT,
    UP,
    DOWN,
    LEFT,
    RIGHT,
    HOME,
    END,
    PAGE_UP,
    PAGE_DOWN,
    F1,
    F2,
    F3,
    F4,
    F5,
    F6,
    F7,
    F8,
    F9,
    F10,
    F11,
    F12,
}

/**
 * Converts editor actions into the exact byte sequences a real xterm-compatible terminal sends.
 *
 * Keeping this pure makes cursor-key application mode, bracketed paste and control chords
 * testable without an Android device.
 */
object TerminalInputEncoder {

    private const val ESC = "\u001b"

    fun key(
        key: TerminalKey,
        applicationCursorKeys: Boolean = false,
        shift: Boolean = false,
    ): ByteArray {
        val sequence = when (key) {
            TerminalKey.ESC -> ESC
            TerminalKey.TAB -> if (shift) "$ESC[Z" else "\t"
            TerminalKey.ENTER -> "\r"
            TerminalKey.BACKSPACE -> "\u007f"
            TerminalKey.DELETE -> "$ESC[3~"
            TerminalKey.INSERT -> "$ESC[2~"
            TerminalKey.UP -> cursorKey("A", applicationCursorKeys)
            TerminalKey.DOWN -> cursorKey("B", applicationCursorKeys)
            TerminalKey.RIGHT -> cursorKey("C", applicationCursorKeys)
            TerminalKey.LEFT -> cursorKey("D", applicationCursorKeys)
            TerminalKey.HOME -> if (applicationCursorKeys) "${ESC}OH" else "$ESC[H"
            TerminalKey.END -> if (applicationCursorKeys) "${ESC}OF" else "$ESC[F"
            TerminalKey.PAGE_UP -> "$ESC[5~"
            TerminalKey.PAGE_DOWN -> "$ESC[6~"
            TerminalKey.F1 -> "${ESC}OP"
            TerminalKey.F2 -> "${ESC}OQ"
            TerminalKey.F3 -> "${ESC}OR"
            TerminalKey.F4 -> "${ESC}OS"
            TerminalKey.F5 -> "$ESC[15~"
            TerminalKey.F6 -> "$ESC[17~"
            TerminalKey.F7 -> "$ESC[18~"
            TerminalKey.F8 -> "$ESC[19~"
            TerminalKey.F9 -> "$ESC[20~"
            TerminalKey.F10 -> "$ESC[21~"
            TerminalKey.F11 -> "$ESC[23~"
            TerminalKey.F12 -> "$ESC[24~"
        }
        return sequence.toByteArray(Charsets.UTF_8)
    }

    fun text(value: String, ctrl: Boolean = false, alt: Boolean = false): ByteArray {
        if (value.isEmpty()) return ByteArray(0)
        if (ctrl && value.length == 1) {
            val control = controlByte(value[0])
            if (control != null) {
                val payload = if (alt) byteArrayOf(0x1B, control) else byteArrayOf(control)
                return payload
            }
        }
        val payload = if (alt) "$ESC$value" else value
        return payload.toByteArray(Charsets.UTF_8)
    }

    fun paste(value: String, bracketed: Boolean): ByteArray {
        if (value.isEmpty()) return ByteArray(0)
        val normalized = value.replace("\r\n", "\r")
        return if (bracketed) {
            ("$ESC[200~$normalized$ESC[201~").toByteArray(Charsets.UTF_8)
        } else {
            normalized.toByteArray(Charsets.UTF_8)
        }
    }

    private fun cursorKey(direction: String, applicationCursorKeys: Boolean): String =
        if (applicationCursorKeys) "${ESC}O$direction" else "$ESC[$direction"

    private fun controlByte(ch: Char): Byte? {
        val code = ch.code
        return when {
            ch in 'a'..'z' -> (code - 'a'.code + 1).toByte()
            ch in 'A'..'Z' -> (code - 'A'.code + 1).toByte()
            ch == '@' || ch == ' ' || ch == '2' -> 0
            ch == '[' || ch == '3' -> 27
            ch == '\\' || ch == '4' -> 28
            ch == ']' || ch == '5' -> 29
            ch == '^' || ch == '6' -> 30
            ch == '_' || ch == '/' || ch == '7' -> 31
            ch == '?' || ch == '8' -> 127
            else -> null
        }
    }
}
