package com.infinitycode.terminal

/**
 * ANSI SGR attributes. Colours are stored as palette indexes (0..255) or 24-bit RGB values so the
 * emulator itself stays theme-neutral; the renderer maps them through the active terminal palette.
 */
data class TerminalCellStyle(
    val fgIndex: Int? = null,
    val bgIndex: Int? = null,
    val fgRgb: Int? = null,
    val bgRgb: Int? = null,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val inverse: Boolean = false,
)

/**
 * A single terminal cell.
 *
 * [text] can contain a surrogate pair or a base character plus combining marks. Wide characters
 * occupy this cell plus a following [width] == 0 continuation cell, exactly like a real terminal.
 */
data class TerminalCell(
    val text: String = " ",
    val style: TerminalCellStyle = TerminalCellStyle(),
    val width: Int = 1,
    /** True when this cell is the last one before a soft auto-wrap; copying joins the lines. */
    val wrapped: Boolean = false,
)

/**
 * Immutable slice of the terminal used by the custom renderer. Rows are copied on capture so the
 * IO thread can keep parsing while the UI draws.
 */
data class TerminalViewport(
    val columns: Int,
    val rows: Int,
    val totalLines: Int,
    val startLine: Int,
    val cursorLine: Int,
    val cursorColumn: Int,
    val cursorVisible: Boolean,
    val usingAlternateScreen: Boolean,
    val lines: List<Array<TerminalCell>>,
)

/**
 * Pure-Kotlin VT100 / xterm-256color terminal screen buffer with:
 * - ANSI 16 / 256 / 24-bit SGR colours, bold, italic, underline, inverse
 * - Wide (CJK / emoji) characters and combining marks
 * - Cursor addressing (`CSI H/f`, `CSI A/B/C/D`, `CSI G`, `CSI d`)
 * - Erase display (`CSI J`) & erase line (`CSI K`)
 * - Scroll regions (`CSI r`), insert/delete lines (`CSI L/M`)
 * - Alternate screen buffer (`CSI ?1049h/l`, `CSI ?47h/l`) for full-screen `vim` / `nano`
 * - Cursor visibility, application-cursor-keys and bracketed-paste modes
 * - 2,000-line scrollback ring buffer & dynamic resize on screen rotation
 * - Optional OSC 9999 sideband callback (used by the PTY supervisor to deliver real exit codes)
 */
class TerminalScreenBuffer(
    initialCols: Int = 80,
    initialRows: Int = 24,
    private val maxScrollback: Int = 2_000,
    private val onControlOsc: (String) -> Unit = {},
) {
    var cols: Int = initialCols.coerceIn(8, 300)
        private set
    var rows: Int = initialRows.coerceIn(2, 200)
        private set

    var cursorRow: Int = 0
        private set
    var cursorCol: Int = 0
        private set
    var usingAlternateScreen: Boolean = false
        private set
    var windowTitle: String = ""
        private set
    var cursorVisible: Boolean = true
        private set
    var applicationCursorKeys: Boolean = false
        private set
    var bracketedPaste: Boolean = false
        private set
    var autoWrap: Boolean = true
        private set
    var insertMode: Boolean = false
        private set

    /**
     * Monotonically increasing content revision. UI layers watch this value instead of copying the
     * entire scrollback on every PTY read.
     */
    @Volatile
    var revision: Long = 0L
        private set

    private var grid: Array<Array<TerminalCell>> = createEmptyGrid(rows, cols)
    private val scrollback = ArrayDeque<Array<TerminalCell>>()

    // Saved primary screen state when switching into alternate screen (vim/nano)
    private var savedPrimaryGrid: Array<Array<TerminalCell>>? = null
    private var savedPrimaryCursorRow: Int = 0
    private var savedPrimaryCursorCol: Int = 0
    private var savedCursorRow: Int = 0
    private var savedCursorCol: Int = 0
    private var savedStyle: TerminalCellStyle = TerminalCellStyle()
    private var scrollTop: Int = 0
    private var scrollBottom: Int = rows - 1

    private var currentStyle = TerminalCellStyle()

    private enum class ParseState {
        NORMAL,
        ESC,
        ESC_CHARSET,
        CSI,
        OSC,
        OSC_ESC,
    }

    private var parseState = ParseState.NORMAL
    private val seqBuffer = StringBuilder()

    @Synchronized
    fun feed(text: String) {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val charCount = Character.charCount(cp)
            processCodePoint(cp, text, i, charCount)
            i += charCount
        }
        revision++
    }

    /**
     * Restores modes a fresh shell expects after a restart. Output from the previous session is
     * preserved, but a killed full-screen app can no longer leave the new shell hidden on the
     * alternate screen.
     */
    @Synchronized
    fun prepareForNewSession() {
        if (usingAlternateScreen) leaveAlternateScreen()
        currentStyle = TerminalCellStyle()
        cursorVisible = true
        applicationCursorKeys = false
        bracketedPaste = false
        autoWrap = true
        insertMode = false
        scrollTop = 0
        scrollBottom = rows - 1
        revision++
    }

    @Synchronized
    fun clear() {
        grid = createEmptyGrid(rows, cols)
        if (!usingAlternateScreen) {
            scrollback.clear()
        }
        cursorRow = 0
        cursorCol = 0
        scrollTop = 0
        scrollBottom = rows - 1
        revision++
    }

    @Synchronized
    fun resize(newCols: Int, newRows: Int) {
        val targetCols = newCols.coerceIn(8, 300)
        val targetRows = newRows.coerceIn(2, 200)
        if (targetCols == cols && targetRows == rows) return

        val resized = createEmptyGrid(targetRows, targetCols)
        val copyRows = minOf(rows, targetRows)
        // If shrinking vertically on primary screen, push top overflow lines into scrollback
        val overflow = if (!usingAlternateScreen && rows > targetRows) rows - targetRows else 0
        for (r in 0 until overflow) {
            pushScrollback(grid[r])
        }
        for (r in 0 until copyRows) {
            val srcRow = grid[r + overflow]
            val copyCols = minOf(srcRow.size, targetCols)
            for (c in 0 until copyCols) {
                resized[r][c] = srcRow[c]
            }
        }
        grid = resized
        cols = targetCols
        rows = targetRows
        cursorRow = (cursorRow - overflow).coerceIn(0, rows - 1)
        cursorCol = cursorCol.coerceIn(0, cols - 1)
        scrollTop = 0
        scrollBottom = rows - 1
        revision++
    }

    /**
     * Captures only the visible slice (plus a shallow copy of each row) for the renderer.
     */
    @Synchronized
    fun captureViewport(scrollOffset: Int, visibleRows: Int): TerminalViewport {
        val allRows = allRows()
        val total = allRows.size
        val viewRows = visibleRows.coerceIn(1, 240)
        val maxOffset = (total - viewRows).coerceAtLeast(0)
        val offset = scrollOffset.coerceIn(0, maxOffset)
        val start = (total - viewRows - offset).coerceAtLeast(0)
        val end = (start + viewRows).coerceAtMost(total)
        val copied = ArrayList<Array<TerminalCell>>(end - start)
        for (index in start until end) {
            copied.add(allRows[index].copyOf())
        }
        val absoluteCursor = (if (usingAlternateScreen) 0 else scrollback.size) + cursorRow
        return TerminalViewport(
            columns = cols,
            rows = rows,
            totalLines = total,
            startLine = start,
            cursorLine = absoluteCursor,
            // A full row leaves cursorCol at [cols] as a pending-wrap marker; keep the block
            // cursor on the final cell so it never disappears at the right margin.
            cursorColumn = cursorCol.coerceIn(0, cols - 1),
            cursorVisible = cursorVisible,
            usingAlternateScreen = usingAlternateScreen,
            lines = copied,
        )
    }

    @Synchronized
    fun getPlainText(includeScrollback: Boolean = true): String {
        val rows = ArrayList<Array<TerminalCell>>()
        if (includeScrollback && !usingAlternateScreen) {
            scrollback.forEach { rows.add(it) }
        }
        grid.forEach { rows.add(it) }

        // Trim trailing blank rows below the cursor.
        var last = rows.lastIndex
        while (last >= 0 && rowToPlainText(rows[last]).isEmpty()) last--
        if (last < 0) return ""

        val out = StringBuilder()
        for (index in 0..last) {
            val row = rows[index]
            out.append(rowToPlainText(row))
            // Re-join lines that the terminal soft-wrapped so copied commands and paths stay
            // contiguous instead of gaining a newline at the pane width.
            if (index < last && !isSoftWrapped(row)) out.append('\n')
        }
        return out.toString()
    }

    /** Plain text for the most recent [maxLines] lines, used by local-dev-server detection. */
    @Synchronized
    fun getPlainTextLines(maxLines: Int = 200): List<String> {
        val allRows = allRows()
        if (allRows.isEmpty()) return emptyList()
        val start = (allRows.size - maxLines.coerceAtLeast(1)).coerceAtLeast(0)
        val lines = ArrayList<String>(maxLines)
        val current = StringBuilder()
        for (index in start until allRows.size) {
            val row = allRows[index]
            current.append(rowToPlainText(row))
            // Re-join soft-wrapped rows so a URL split at the pane edge is still detected.
            if (!isSoftWrapped(row)) {
                lines.add(current.toString())
                current.setLength(0)
            }
        }
        if (current.isNotEmpty()) lines.add(current.toString())
        return lines
    }

    /**
     * Extracts text between two absolute line/column positions (inclusive start, exclusive end).
     */
    @Synchronized
    fun getTextBetween(
        startLine: Int,
        startColumn: Int,
        endLine: Int,
        endColumn: Int,
    ): String {
        val allRows = allRows()
        if (allRows.isEmpty()) return ""
        var fromLine = startLine.coerceIn(0, allRows.lastIndex)
        var fromCol = startColumn.coerceAtLeast(0)
        var toLine = endLine.coerceIn(0, allRows.lastIndex)
        var toCol = endColumn.coerceAtLeast(0)
        if (toLine < fromLine || (toLine == fromLine && toCol < fromCol)) {
            val tmpLine = fromLine
            val tmpCol = fromCol
            fromLine = toLine
            fromCol = toCol
            toLine = tmpLine
            toCol = tmpCol
        }
        if (fromLine == toLine && fromCol == toCol) return ""

        val out = StringBuilder()
        for (line in fromLine..toLine) {
            val row = allRows[line]
            val first = if (line == fromLine) fromCol.coerceIn(0, row.size) else 0
            val lastExclusive = if (line == toLine) toCol.coerceIn(0, row.size) else row.size
            val piece = StringBuilder()
            for (col in first until lastExclusive) {
                val cell = row[col]
                if (cell.width != 0) piece.append(cell.text)
            }
            out.append(piece.toString().trimEnd())
            val wraps = line < toLine && lastExclusive == row.size && isSoftWrapped(row)
            if (line < toLine && !wraps) out.append('\n')
        }
        return out.toString()
    }

    @Synchronized
    fun scrollbackSize(): Int = scrollback.size

    @Synchronized
    fun absoluteLineCount(): Int = if (usingAlternateScreen) rows else scrollback.size + rows

    private fun allRows(): List<Array<TerminalCell>> {
        if (usingAlternateScreen) return grid.asList()
        val combined = ArrayList<Array<TerminalCell>>(scrollback.size + grid.size)
        combined.addAll(scrollback)
        combined.addAll(grid)
        return combined
    }

    private fun rowToPlainText(row: Array<TerminalCell>): String {
        val text = StringBuilder(row.size)
        for (cell in row) {
            if (cell.width != 0) text.append(cell.text)
        }
        return text.toString().trimEnd()
    }

    private fun isSoftWrapped(row: Array<TerminalCell>): Boolean =
        row.lastOrNull()?.wrapped == true

    private fun processCodePoint(cp: Int, source: String, index: Int, charCount: Int) {
        when (parseState) {
            ParseState.NORMAL -> {
                when (cp) {
                    0x1B -> {
                        parseState = ParseState.ESC
                        seqBuffer.setLength(0)
                    }
                    '\r'.code -> cursorCol = 0
                    '\n'.code -> lineFeed()
                    0x08 -> if (cursorCol > 0) cursorCol--
                    '\t'.code -> {
                        val nextTab = ((cursorCol / 8) + 1) * 8
                        cursorCol = nextTab.coerceAtMost(cols - 1)
                    }
                    0x07 -> Unit // BEL
                    // DEL and C1 controls are not printable; storing them would corrupt the cell
                    // and leak invisible characters into copied text.
                    in 0x7F..0x9F -> Unit
                    else -> if (cp >= 32) {
                        putText(cellTextFor(cp, source, index, charCount), codePointWidth(cp))
                    }
                }
            }
            ParseState.ESC -> {
                when (cp) {
                    '['.code -> {
                        parseState = ParseState.CSI
                        seqBuffer.setLength(0)
                    }
                    ']'.code -> {
                        parseState = ParseState.OSC
                        seqBuffer.setLength(0)
                    }
                    '('.code, ')'.code, '*'.code, '+'.code -> {
                        parseState = ParseState.ESC_CHARSET
                    }
                    '7'.code -> { // Save cursor (DECSC)
                        savedCursorRow = cursorRow
                        savedCursorCol = cursorCol
                        savedStyle = currentStyle
                        parseState = ParseState.NORMAL
                    }
                    '8'.code -> { // Restore cursor (DECRC)
                        cursorRow = savedCursorRow.coerceIn(0, rows - 1)
                        cursorCol = savedCursorCol.coerceIn(0, cols - 1)
                        currentStyle = savedStyle
                        parseState = ParseState.NORMAL
                    }
                    'M'.code -> { // Reverse index
                        if (cursorRow == scrollTop) {
                            scrollDownRegion(1)
                        } else if (cursorRow > 0) {
                            cursorRow--
                        }
                        parseState = ParseState.NORMAL
                    }
                    'c'.code -> { // Full reset (RIS)
                        currentStyle = TerminalCellStyle()
                        clear()
                        cursorVisible = true
                        applicationCursorKeys = false
                        bracketedPaste = false
                        parseState = ParseState.NORMAL
                    }
                    else -> parseState = ParseState.NORMAL
                }
            }
            ParseState.ESC_CHARSET -> parseState = ParseState.NORMAL
            ParseState.CSI -> {
                if (cp in 0x40..0x7E) {
                    handleCsi(seqBuffer.toString(), cp.toChar())
                    parseState = ParseState.NORMAL
                } else if (seqBuffer.length < 64) {
                    seqBuffer.append(cp.toChar())
                }
            }
            ParseState.OSC -> {
                when (cp) {
                    0x07 -> {
                        handleOsc(seqBuffer.toString())
                        parseState = ParseState.NORMAL
                    }
                    0x1B -> parseState = ParseState.OSC_ESC
                    else -> if (seqBuffer.length < 512) seqBuffer.append(cp.toChar())
                }
            }
            ParseState.OSC_ESC -> {
                if (cp == '\\'.code) {
                    handleOsc(seqBuffer.toString())
                }
                parseState = ParseState.NORMAL
            }
        }
    }

    private fun putText(text: String, width: Int) {
        if (cursorRow !in grid.indices) return
        if (width <= 0) {
            appendCombining(text)
            return
        }
        if (!autoWrap && cursorCol >= cols) {
            cursorCol = cols - 1
        }
        if (autoWrap && (cursorCol >= cols || (width == 2 && cursorCol == cols - 1))) {
            // Remember that the next row continues this one. Copy/extraction re-joins soft-wrapped
            // lines, while the renderer still paints them on separate rows.
            if (cols > 0) {
                grid[cursorRow][cols - 1] = grid[cursorRow][cols - 1].copy(wrapped = true)
            }
            cursorCol = 0
            lineFeed()
        }
        val effectiveWidth = if (width == 2 && cursorCol == cols - 1) 1 else width
        if (insertMode && effectiveWidth > 0) {
            for (c in cols - 1 downTo cursorCol + effectiveWidth) {
                grid[cursorRow][c] = grid[cursorRow][c - effectiveWidth]
            }
            for (c in cursorCol until (cursorCol + effectiveWidth).coerceAtMost(cols)) {
                grid[cursorRow][c] = TerminalCell()
            }
        }
        grid[cursorRow][cursorCol] = TerminalCell(text, currentStyle, effectiveWidth)
        if (effectiveWidth == 2 && cursorCol + 1 < cols) {
            grid[cursorRow][cursorCol + 1] = TerminalCell("", currentStyle, 0)
        }
        cursorCol = (cursorCol + effectiveWidth).coerceAtMost(cols)
    }

    private fun appendCombining(text: String) {
        var col = (cursorCol - 1).coerceAtLeast(0)
        // A combining mark after a wide glyph sits on the glyph cell, not on its continuation.
        while (col > 0 && grid[cursorRow][col].width == 0) col--
        if (cursorCol > 0) {
            val prev = grid[cursorRow][col]
            if (prev.width != 0) {
                grid[cursorRow][col] = prev.copy(text = prev.text + text)
                return
            }
        }
        val targetCol = cursorCol.coerceIn(0, (cols - 1).coerceAtLeast(0))
        grid[cursorRow][targetCol] = TerminalCell(text, currentStyle, 0)
    }

    private fun lineFeed() {
        if (cursorRow >= scrollBottom) {
            scrollUpRegion(1)
        } else {
            cursorRow = (cursorRow + 1).coerceAtMost(rows - 1)
        }
    }

    private fun scrollUpRegion(count: Int) {
        repeat(count.coerceAtLeast(1)) {
            if (!usingAlternateScreen && scrollTop == 0) {
                pushScrollback(grid[0])
            }
            for (r in scrollTop until scrollBottom) {
                grid[r] = grid[r + 1]
            }
            grid[scrollBottom] = newEmptyRow()
        }
    }

    private fun scrollDownRegion(count: Int) {
        repeat(count.coerceAtLeast(1)) {
            for (r in scrollBottom downTo scrollTop + 1) {
                grid[r] = grid[r - 1]
            }
            grid[scrollTop] = newEmptyRow()
        }
    }

    private fun pushScrollback(row: Array<TerminalCell>) {
        if (scrollback.size >= maxScrollback) {
            scrollback.removeFirst()
        }
        scrollback.addLast(row.copyOf())
    }

    private fun handleOsc(payload: String) {
        val sep = payload.indexOf(';')
        if (sep < 0) return
        val code = payload.substring(0, sep)
        val value = payload.substring(sep + 1)
        when (code) {
            "0", "2" -> windowTitle = value
            "9999" -> onControlOsc(value)
        }
    }

    private fun handleCsi(rawParams: String, cmd: Char) {
        val isPrivate = rawParams.startsWith("?")
        val clean = if (isPrivate) rawParams.drop(1) else rawParams
        val params = if (clean.isEmpty()) {
            emptyList()
        } else {
            clean.split(';').map { it.toIntOrNull() ?: 0 }
        }

        if (isPrivate) {
            val mode = params.firstOrNull() ?: 0
            when (cmd) {
                'h' -> when (mode) {
                    25 -> cursorVisible = true
                    1 -> applicationCursorKeys = true
                    7 -> autoWrap = true
                    2004 -> bracketedPaste = true
                    1049, 47, 1047 -> enterAlternateScreen()
                }
                'l' -> when (mode) {
                    25 -> cursorVisible = false
                    1 -> applicationCursorKeys = false
                    7 -> autoWrap = false
                    2004 -> bracketedPaste = false
                    1049, 47, 1047 -> leaveAlternateScreen()
                }
            }
            return
        }

        val p1 = params.getOrElse(0) { 0 }
        val p2 = params.getOrElse(1) { 0 }

        when (cmd) {
            'h' -> if (p1 == 4) insertMode = true
            'l' -> if (p1 == 4) insertMode = false
            'A' -> cursorRow = (cursorRow - p1.coerceAtLeast(1)).coerceAtLeast(0)
            'B' -> cursorRow = (cursorRow + p1.coerceAtLeast(1)).coerceAtMost(rows - 1)
            'C' -> cursorCol = (cursorCol + p1.coerceAtLeast(1)).coerceAtMost(cols - 1)
            'D' -> cursorCol = (cursorCol - p1.coerceAtLeast(1)).coerceAtLeast(0)
            'G' -> cursorCol = (p1.coerceAtLeast(1) - 1).coerceIn(0, cols - 1)
            'd' -> cursorRow = (p1.coerceAtLeast(1) - 1).coerceIn(0, rows - 1)
            'H', 'f' -> {
                cursorRow = (p1.coerceAtLeast(1) - 1).coerceIn(0, rows - 1)
                cursorCol = (p2.coerceAtLeast(1) - 1).coerceIn(0, cols - 1)
            }
            'J' -> eraseDisplay(p1)
            'K' -> eraseLine(p1)
            'L' -> scrollDownRegion(p1.coerceAtLeast(1))
            'M' -> scrollUpRegion(p1.coerceAtLeast(1))
            'r' -> {
                val top = (p1.coerceAtLeast(1) - 1).coerceIn(0, rows - 1)
                val bottom = if (p2 == 0) rows - 1 else (p2 - 1).coerceIn(top, rows - 1)
                scrollTop = top
                scrollBottom = bottom
                // DECSTBM homes the cursor at the top of the newly-defined region, not row 0.
                cursorRow = top
                cursorCol = 0
            }
            's' -> {
                savedCursorRow = cursorRow
                savedCursorCol = cursorCol
                savedStyle = currentStyle
            }
            'u' -> {
                cursorRow = savedCursorRow.coerceIn(0, rows - 1)
                cursorCol = savedCursorCol.coerceIn(0, cols - 1)
                currentStyle = savedStyle
            }
            'm' -> applySgr(if (params.isEmpty()) listOf(0) else params)
        }
    }

    private fun enterAlternateScreen() {
        if (usingAlternateScreen) return
        savedPrimaryGrid = Array(rows) { r -> grid[r].copyOf() }
        savedPrimaryCursorRow = cursorRow
        savedPrimaryCursorCol = cursorCol
        usingAlternateScreen = true
        grid = createEmptyGrid(rows, cols)
        cursorRow = 0
        cursorCol = 0
        scrollTop = 0
        scrollBottom = rows - 1
    }

    private fun leaveAlternateScreen() {
        if (!usingAlternateScreen) return
        usingAlternateScreen = false
        val saved = savedPrimaryGrid
        if (saved != null) {
            grid = createEmptyGrid(rows, cols)
            val copyR = minOf(saved.size, rows)
            for (r in 0 until copyR) {
                val copyC = minOf(saved[r].size, cols)
                for (c in 0 until copyC) {
                    grid[r][c] = saved[r][c]
                }
            }
        } else {
            grid = createEmptyGrid(rows, cols)
        }
        savedPrimaryGrid = null
        cursorRow = savedPrimaryCursorRow.coerceIn(0, rows - 1)
        cursorCol = savedPrimaryCursorCol.coerceIn(0, cols - 1)
        scrollTop = 0
        scrollBottom = rows - 1
    }

    private fun eraseDisplay(mode: Int) {
        when (mode) {
            0 -> { // Cursor to end
                for (c in cursorCol until cols) grid[cursorRow][c] = TerminalCell()
                for (r in cursorRow + 1 until rows) grid[r] = newEmptyRow()
            }
            1 -> { // Beginning to cursor
                for (r in 0 until cursorRow) grid[r] = newEmptyRow()
                for (c in 0..cursorCol.coerceAtMost(cols - 1)) grid[cursorRow][c] = TerminalCell()
            }
            2, 3 -> { // Entire screen (+ scrollback if 3)
                grid = createEmptyGrid(rows, cols)
                if (mode == 3 && !usingAlternateScreen) scrollback.clear()
            }
        }
    }

    private fun eraseLine(mode: Int) {
        when (mode) {
            0 -> for (c in cursorCol until cols) grid[cursorRow][c] = TerminalCell()
            1 -> for (c in 0..cursorCol.coerceAtMost(cols - 1)) grid[cursorRow][c] = TerminalCell()
            2 -> grid[cursorRow] = newEmptyRow()
        }
    }

    private fun applySgr(codes: List<Int>) {
        var i = 0
        while (i < codes.size) {
            when (val code = codes[i]) {
                0 -> currentStyle = TerminalCellStyle()
                1 -> currentStyle = currentStyle.copy(bold = true)
                3 -> currentStyle = currentStyle.copy(italic = true)
                4 -> currentStyle = currentStyle.copy(underline = true)
                7 -> currentStyle = currentStyle.copy(inverse = true)
                22 -> currentStyle = currentStyle.copy(bold = false)
                23 -> currentStyle = currentStyle.copy(italic = false)
                24 -> currentStyle = currentStyle.copy(underline = false)
                27 -> currentStyle = currentStyle.copy(inverse = false)
                in 30..37 -> currentStyle = currentStyle.copy(
                    fgIndex = code - 30,
                    fgRgb = null,
                )
                39 -> currentStyle = currentStyle.copy(fgIndex = null, fgRgb = null)
                in 40..47 -> currentStyle = currentStyle.copy(
                    bgIndex = code - 40,
                    bgRgb = null,
                )
                49 -> currentStyle = currentStyle.copy(bgIndex = null, bgRgb = null)
                in 90..97 -> currentStyle = currentStyle.copy(
                    fgIndex = 8 + (code - 90),
                    fgRgb = null,
                )
                in 100..107 -> currentStyle = currentStyle.copy(
                    bgIndex = 8 + (code - 100),
                    bgRgb = null,
                )
                38 -> {
                    val parsed = parseExtendedColor(codes, i + 1)
                    if (parsed != null) {
                        currentStyle = if (parsed.color.index != null) {
                            currentStyle.copy(fgIndex = parsed.color.index, fgRgb = null)
                        } else {
                            currentStyle.copy(fgIndex = null, fgRgb = parsed.color.rgb)
                        }
                        i = parsed.lastCodeIndex
                    }
                }
                48 -> {
                    val parsed = parseExtendedColor(codes, i + 1)
                    if (parsed != null) {
                        currentStyle = if (parsed.color.index != null) {
                            currentStyle.copy(bgIndex = parsed.color.index, bgRgb = null)
                        } else {
                            currentStyle.copy(bgIndex = null, bgRgb = parsed.color.rgb)
                        }
                        i = parsed.lastCodeIndex
                    }
                }
            }
            i++
        }
    }

    private data class ExtendedColor(val index: Int? = null, val rgb: Int? = null)
    private data class ParsedExtendedColor(val color: ExtendedColor, val lastCodeIndex: Int)

    private fun parseExtendedColor(codes: List<Int>, startIndex: Int): ParsedExtendedColor? {
        if (startIndex >= codes.size) return null
        return when (codes[startIndex]) {
            5 -> {
                if (startIndex + 1 >= codes.size) return null
                val idx = codes[startIndex + 1].coerceIn(0, 255)
                ParsedExtendedColor(ExtendedColor(index = idx), startIndex + 1)
            }
            2 -> {
                if (startIndex + 3 >= codes.size) return null
                val r = codes[startIndex + 1].coerceIn(0, 255)
                val g = codes[startIndex + 2].coerceIn(0, 255)
                val b = codes[startIndex + 3].coerceIn(0, 255)
                val rgb = (r shl 16) or (g shl 8) or b
                ParsedExtendedColor(ExtendedColor(rgb = rgb), startIndex + 3)
            }
            else -> null
        }
    }

    /**
     * Reuses interned single-character strings for printable ASCII (the overwhelming majority of
     * shell output) instead of allocating a substring per cell. Control and escape sequences never
     * reach this method, so dumb terminals pumping large logs no longer churn the GC.
     */
    private fun cellTextFor(cp: Int, source: String, index: Int, charCount: Int): String =
        if (cp in 32..126) ASCII_TEXT[cp - 32] else source.substring(index, index + charCount)

    companion object {
        private val ASCII_TEXT: Array<String> = Array(95) { (it + 32).toChar().toString() }

        fun codePointWidth(cp: Int): Int {
            if (cp == 0) return 0
            if (cp < 32 || cp in 0x7F..0x9F) return 0
            // Zero-width joiners, variation selectors and emoji skin-tone modifiers belong to the
            // preceding glyph rather than consuming their own cell.
            if (cp == 0x200C || cp == 0x200D || cp in 0xFE00..0xFE0F || cp in 0x1F3FB..0x1F3FF) {
                return 0
            }
            val type = Character.getType(cp)
            if (type == Character.NON_SPACING_MARK.toInt() ||
                type == Character.ENCLOSING_MARK.toInt() ||
                type == Character.COMBINING_SPACING_MARK.toInt()
            ) {
                return 0
            }
            return if (isWide(cp)) 2 else 1
        }

        private fun isWide(cp: Int): Boolean = when {
            cp in 0x1100..0x115F -> true
            cp in 0x2329..0x232A -> true
            cp in 0x2E80..0xA4CF && cp != 0x303F -> true
            cp in 0xAC00..0xD7A3 -> true
            cp in 0xF900..0xFAFF -> true
            cp in 0xFE10..0xFE19 -> true
            cp in 0xFE30..0xFE6F -> true
            cp in 0xFF00..0xFF60 -> true
            cp in 0xFFE0..0xFFE6 -> true
            cp in 0x1F300..0x1FAFF -> true
            cp in 0x20000..0x3FFFD -> true
            else -> false
        }

        private fun newEmptyRow(cols: Int): Array<TerminalCell> =
            Array(cols) { TerminalCell() }

        private fun createEmptyGrid(rows: Int, cols: Int): Array<Array<TerminalCell>> =
            Array(rows) { newEmptyRow(cols) }
    }

    private fun newEmptyRow(): Array<TerminalCell> = Array(cols) { TerminalCell() }
}
