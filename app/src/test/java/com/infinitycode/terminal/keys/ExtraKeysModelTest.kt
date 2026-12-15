package com.infinitycode.terminal.keys

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtraKeysModelTest {

    private fun changed(result: ExtraKeysResult): List<List<ExtraKey>> {
        assertTrue("expected change but was $result", result is ExtraKeysResult.Changed)
        return (result as ExtraKeysResult.Changed).rows
    }

    @Test
    fun defaultLayoutOnlyContainsKnownKeys() {
        val rows = ExtraKeysModel.defaultRows()
        assertTrue(rows.isNotEmpty())
        assertTrue(rows.flatten().all { ExtraKeysModel.isKnown(it.key) })
        assertTrue(rows.flatten().any { it.isModifier })
    }

    @Test
    fun keysResolveToTheirTerminalSequences() {
        assertEquals("\u001b[A", ExtraKeysModel.sequenceOf("up"))
        assertEquals("\u001b[3~", ExtraKeysModel.sequenceOf("DELETE"))
        assertEquals("\u001b", ExtraKeysModel.sequenceOf("ESC"))
        assertNull(ExtraKeysModel.sequenceOf("CTRL"))
        assertEquals("ESC", ExtraKeysModel.normalize("Escape"))
        assertEquals("BKSP", ExtraKeysModel.normalize("backspace"))
    }

    @Test
    fun addRejectsUnknownAndRespectsRowCap() {
        var rows = ExtraKeysModel.defaultRows()
        assertEquals(
            ExtraKeysRejection.UNKNOWN_KEY,
            (ExtraKeysModel.addKey(rows, 0, "NOPE") as ExtraKeysResult.Rejected).reason,
        )
        assertEquals(
            ExtraKeysRejection.EMPTY_KEY,
            (ExtraKeysModel.addKey(rows, 0, "   ") as ExtraKeysResult.Rejected).reason,
        )
        while (rows[0].size < ExtraKeysModel.MAX_KEYS_PER_ROW) {
            rows = changed(ExtraKeysModel.addKey(rows, 0, "TAB"))
        }
        assertEquals(ExtraKeysModel.MAX_KEYS_PER_ROW, rows[0].size)
        assertEquals(
            ExtraKeysRejection.TOO_MANY_KEYS,
            (ExtraKeysModel.addKey(rows, 0, "ESC") as ExtraKeysResult.Rejected).reason,
        )
    }

    @Test
    fun moveAndRemoveReorderTheGrid() {
        val rows = listOf(listOf(ExtraKey("ESC"), ExtraKey("TAB"), ExtraKey("CTRL")))
        val moved = changed(ExtraKeysModel.moveKey(rows, 0, from = 0, to = 2))
        assertEquals(listOf("TAB", "CTRL", "ESC"), moved.single().map { it.key })

        val removed = changed(ExtraKeysModel.removeKey(moved, 0, 1))
        assertEquals(listOf("TAB", "ESC"), removed.single().map { it.key })

        assertEquals(
            ExtraKeysRejection.BAD_INDEX,
            (ExtraKeysModel.moveKey(rows, 0, 5, 0) as ExtraKeysResult.Rejected).reason,
        )
    }

    @Test
    fun relabelValidatesLengthAndFallsBackToTheKeyName() {
        val rows = listOf(listOf(ExtraKey("ESC")))
        assertEquals("ESC", ExtraKeysModel.displayLabel(rows.single().single()))
        val relabeled = changed(ExtraKeysModel.relabel(rows, 0, 0, "Quit"))
        assertEquals("Quit", ExtraKeysModel.displayLabel(relabeled.single().single()))
        assertEquals(
            ExtraKeysRejection.LABEL_TOO_LONG,
            (ExtraKeysModel.relabel(rows, 0, 0, "Toolong") as ExtraKeysResult.Rejected).reason,
        )
        assertEquals("ESC", ExtraKeysModel.displayLabel(changed(ExtraKeysModel.relabel(rows, 0, 0, " ")).single().single()))
    }

    @Test
    fun parseHandlesLabelsAliasesAndSkipsUnknownKeys() {
        val rows = changed(ExtraKeysModel.parse("Quit=escape TAB nope up\nCTRL ALT"))
        assertEquals(2, rows.size)
        assertEquals(listOf("ESC", "TAB", "UP"), rows[0].map { it.key })
        assertEquals("Quit", rows[0][0].label)
        assertEquals(listOf("CTRL", "ALT"), rows[1].map { it.key })

        assertTrue(ExtraKeysModel.parse("totally-bogus") is ExtraKeysResult.Rejected)
        assertTrue(ExtraKeysModel.parse("   ") is ExtraKeysResult.Rejected)
    }

    @Test
    fun exportRoundTrips() {
        val rows = listOf(listOf(ExtraKey("ESC", "Quit"), ExtraKey("TAB"), ExtraKey("CTRL")))
        val text = ExtraKeysModel.export(rows)
        assertEquals("Quit=ESC TAB CTRL", text)
        val parsed = changed(ExtraKeysModel.parse(text))
        assertEquals(rows, parsed)
    }

    @Test
    fun rowsAreCapped() {
        var rows = ExtraKeysModel.defaultRows()
        repeat(ExtraKeysModel.MAX_ROWS - 1) { rows = changed(ExtraKeysModel.addRow(rows)) }
        assertEquals(ExtraKeysModel.MAX_ROWS, rows.size)
        assertEquals(
            ExtraKeysRejection.TOO_MANY_ROWS,
            (ExtraKeysModel.addRow(rows) as ExtraKeysResult.Rejected).reason,
        )
    }

    @Test
    fun modifiersAreNotSequences() {
        assertTrue(ExtraKeysModel.isModifier("ctrl"))
        assertTrue(ExtraKeysModel.isModifier("ALT"))
        assertFalse(ExtraKeysModel.isModifier("TAB"))
    }
}
