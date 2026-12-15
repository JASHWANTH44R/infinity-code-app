package com.infinitycode.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalRenderingAndInputTest {

    @Test
    fun buffer_tracksCursorModesRevisionAndWideCharacters() {
        val buffer = TerminalScreenBuffer(initialCols = 20, initialRows = 6)
        buffer.feed("A中B")
        assertTrue(buffer.getPlainText(includeScrollback = false).contains("A中B"))
        assertTrue(buffer.cursorVisible)
        assertFalse(buffer.applicationCursorKeys)
        assertFalse(buffer.bracketedPaste)

        val revision = buffer.revision
        buffer.feed("\u001b[?1h\u001b[?2004h\u001b[?25l")
        assertTrue(buffer.applicationCursorKeys)
        assertTrue(buffer.bracketedPaste)
        assertFalse(buffer.cursorVisible)
        assertTrue("Any PTY output must advance the render revision", buffer.revision > revision)

        buffer.feed("\u001b[?1l\u001b[?2004l\u001b[?25h")
        assertFalse(buffer.applicationCursorKeys)
        assertFalse(buffer.bracketedPaste)
        assertTrue(buffer.cursorVisible)
        assertTrue(buffer.autoWrap)
        assertFalse(buffer.insertMode)

        buffer.feed("\u001b[?7l\u001b[4h")
        assertFalse(buffer.autoWrap)
        assertTrue(buffer.insertMode)
        buffer.feed("\u001b[?7h\u001b[4l")
        assertTrue(buffer.autoWrap)
        assertFalse(buffer.insertMode)
    }

    @Test
    fun buffer_insertModePreparesFreshSessionAndWideGlyphs() {
        val buffer = TerminalScreenBuffer(initialCols = 20, initialRows = 4)
        buffer.feed("abc\u001b[1G\u001b[4hX")
        assertTrue(
            "Insert mode must shift existing cells right",
            buffer.getPlainText(includeScrollback = false).contains("Xabc"),
        )

        buffer.feed("中")
        val row = buffer.captureViewport(0, 4).lines[0]
        assertEquals("中", row[1].text)
        assertEquals(2, row[1].width)
        assertEquals(0, row[2].width)
        assertEquals("a", row[3].text)

        buffer.feed("\u001b[?1049h")
        assertTrue(buffer.usingAlternateScreen)
        buffer.prepareForNewSession()
        assertFalse(buffer.usingAlternateScreen)
        assertTrue(buffer.autoWrap)
        assertFalse(buffer.insertMode)
    }

    @Test
    fun buffer_rejoinsSoftWrappedLinesForCopyAndSelection() {
        val buffer = TerminalScreenBuffer(initialCols = 10, initialRows = 4)
        buffer.feed("0123456789abcdef")
        val text = buffer.getPlainText(includeScrollback = false)
        assertTrue("Soft-wrapped lines must copy as one line: $text", text.contains("0123456789abcdef"))
        assertEquals("0123456789abcdef", buffer.getTextBetween(0, 0, 1, 6))

        // Autowrap disabled: printing past the right margin overwrites the last column instead of
        // wrapping to a new row.
        buffer.clear()
        buffer.feed("\u001b[?7lABCDEFGHIJKLM")
        val noWrap = buffer.getPlainText(includeScrollback = false)
        assertEquals("ABCDEFGHIM", noWrap)
        assertEquals(0, buffer.scrollbackSize())
    }

    @Test
    fun buffer_capturesOnlyTheVisibleViewportAndExtractsSelections() {
        val buffer = TerminalScreenBuffer(initialCols = 20, initialRows = 4)
        repeat(12) { line ->
            buffer.feed("line-$line\r\n")
        }

        val bottom = buffer.captureViewport(scrollOffset = 0, visibleRows = 4)
        assertEquals(4, bottom.lines.size)
        assertTrue(
            "Bottom viewport must contain the newest line",
            bottom.lines.joinToString("\n") { row -> row.joinToString("") { it.text } }
                .contains("line-11"),
        )

        val history = buffer.captureViewport(scrollOffset = 3, visibleRows = 4)
        assertTrue("Scrolling up must expose older lines", history.startLine < bottom.startLine)

        buffer.clear()
        buffer.feed("hello\r\nworld")
        assertEquals("he", buffer.getTextBetween(0, 0, 0, 2))
        assertEquals("hello\nworld", buffer.getTextBetween(0, 0, 1, 5))
    }

    @Test
    fun inputEncoder_usesApplicationCursorModeControlChordsAndBracketedPaste() {
        assertEquals("\u001b[A", String(TerminalInputEncoder.key(TerminalKey.UP, applicationCursorKeys = false)))
        assertEquals("\u001bOA", String(TerminalInputEncoder.key(TerminalKey.UP, applicationCursorKeys = true)))
        assertEquals("\u001b[Z", String(TerminalInputEncoder.key(TerminalKey.TAB, shift = true)))
        assertEquals("\u007f", String(TerminalInputEncoder.key(TerminalKey.BACKSPACE)))

        assertEquals(0x01, TerminalInputEncoder.text("a", ctrl = true).single().toInt())
        assertEquals(0x0C, TerminalInputEncoder.text("l", ctrl = true).single().toInt())
        assertEquals("\u001bx", String(TerminalInputEncoder.text("x", alt = true)))

        assertEquals(
            "\u001b[200~echo hi\r\u001b[201~",
            String(TerminalInputEncoder.paste("echo hi\r\n", bracketed = true)),
        )
        assertEquals("echo hi\r", String(TerminalInputEncoder.paste("echo hi\r\n", bracketed = false)))
    }

    @Test
    fun utf8Decoder_keepsSplitMultibyteCharactersIntact() {
        val decoder = Utf8StreamDecoder()
        val text = "h\u00e9\ud83d\ude00"
        val bytes = text.toByteArray(Charsets.UTF_8)

        // "h" + the first byte of the two-byte é sequence.
        assertEquals("h", decoder.decode(bytes.copyOfRange(0, 2), 2))
        // Remaining bytes include the second é byte and the full four-byte emoji.
        assertEquals("\u00e9\ud83d\ude00", decoder.decode(bytes.copyOfRange(2, bytes.size), bytes.size - 2))
    }

    @Test
    fun buffer_ignoresControlBytesAndKeepsCursorVisibleAtRightMargin() {
        val buffer = TerminalScreenBuffer(initialCols = 10, initialRows = 3)
        buffer.feed("abc\u007f\u009b")
        assertEquals("DEL and C1 controls must not become cells", "abc", buffer.getPlainText(false))

        buffer.clear()
        buffer.feed("0123456789")
        // A filled row leaves a pending wrap; the block cursor still needs a column to draw in.
        assertEquals(9, buffer.captureViewport(scrollOffset = 0, visibleRows = 3).cursorColumn)

        // The next glyph goes to a fresh row rather than overwriting the last cell.
        buffer.feed("X")
        val viewport = buffer.captureViewport(scrollOffset = 0, visibleRows = 3)
        assertEquals("9", viewport.lines[0][9].text)
        assertEquals("X", viewport.lines[1][0].text)
        // Copy/extraction still follows terminal soft-wrap semantics and joins the two rows.
        assertTrue(buffer.getPlainText(false).contains("0123456789X"))
    }

    @Test
    fun buffer_scrollRegionHomesCursorAtRegionTop() {
        val buffer = TerminalScreenBuffer(initialCols = 10, initialRows = 6)
        buffer.feed("\u001b[3;5r")
        assertEquals(2, buffer.cursorRow)
        assertEquals(0, buffer.cursorCol)
    }

    @Test
    fun buffer_reflowsScrollbackWhenTheViewportShrinks() {
        val buffer = TerminalScreenBuffer(initialCols = 20, initialRows = 8)
        repeat(8) { line -> buffer.feed("row-$line\r\n") }
        val before = buffer.scrollbackSize()
        buffer.resize(newCols = 12, newRows = 5)
        assertEquals(12, buffer.cols)
        assertEquals(5, buffer.rows)
        assertTrue("Shrinking must preserve older rows in scrollback", buffer.scrollbackSize() >= before)
        assertTrue(buffer.getPlainText().contains("row-0"))
    }
}
