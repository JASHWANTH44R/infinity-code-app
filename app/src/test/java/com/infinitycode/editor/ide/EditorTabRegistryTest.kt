package com.infinitycode.editor.ide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorTabRegistryTest {

    private val registry = EditorTabRegistry(maxTabs = 2)

    private fun changed(result: TabsResult): EditorTabsState {
        assertTrue("expected change but was $result", result is TabsResult.Changed)
        return (result as TabsResult.Changed).state
    }

    private fun openedState(): EditorTabsState {
        var state = registry.emptyState()
        state = changed(registry.open(state, "1", "a.kt", "fun a() {}", "kotlin"))
        state = changed(registry.open(state, "2", "b.md", "# b", "markdown"))
        return state
    }

    @Test
    fun openingTheSamePathSelectsInsteadOfDuplicating() {
        var state = openedState()
        state = changed(registry.open(state, "3", "a.kt", "ignored", "kotlin"))
        assertEquals(2, state.buffers.size)
        assertEquals("1", state.activeId)
    }

    @Test
    fun dirtyTrackingFollowsEditsAndSaves() {
        var state = openedState()
        assertFalse(state.buffers.first().isDirty)

        state = changed(registry.edit(state, "1", "fun a() { }"))
        assertTrue(state.buffers.first { it.id == "1" }.isDirty)
        assertEquals(1, state.dirtyCount)

        state = changed(registry.markSaved(state, "1"))
        assertFalse(state.buffers.first { it.id == "1" }.isDirty)
        assertEquals(0, state.dirtyCount)
    }

    @Test
    fun closingADirtyTabRequiresAChoice() {
        var state = changed(registry.select(openedState(), "1"))
        state = changed(registry.edit(state, "1", "changed"))
        assertEquals(CloseDecision.PROMPT_UNSAVED, registry.closeRequest(state, "1"))
        assertEquals("1", state.activeId)

        state = changed(registry.markSaved(state, "1"))
        assertEquals(CloseDecision.CLOSE, registry.closeRequest(state, "1"))
        state = changed(registry.close(state, "1"))
        assertEquals("2", state.activeId)

        // Forced close discards without saving.
        val dirtyAgain = changed(registry.edit(openedState(), "2", "changed"))
        assertEquals(
            TabRejection.NOT_EDITABLE,
            (registry.close(dirtyAgain, "2") as TabsResult.Rejected).reason,
        )
        assertTrue(registry.close(dirtyAgain, "2", force = true) is TabsResult.Changed)
    }

    @Test
    fun reloadFromDiskRefusesToClobberUnsavedEdits() {
        val dirty = changed(registry.edit(openedState(), "1", "mine"))
        assertEquals(
            TabRejection.NOT_EDITABLE,
            (registry.reloadFromDisk(dirty, "1", "theirs") as TabsResult.Rejected).reason,
        )
        val clean = openedState()
        val reloaded = changed(registry.reloadFromDisk(clean, "1", "theirs"))
        assertEquals("theirs", reloaded.buffers.first { it.id == "1" }.content)
    }

    @Test
    fun externalChangeFlagIsTrackedAndClearedOnSave() {
        var state = changed(registry.markExternalChange(openedState(), "1", changed = true))
        assertTrue(state.buffers.first { it.id == "1" }.externalChangeDetected)
        state = changed(registry.markSaved(state, "1"))
        assertFalse(state.buffers.first { it.id == "1" }.externalChangeDetected)
    }

    @Test
    fun readOnlyTabsRejectEdits() {
        var state = registry.emptyState()
        state = changed(registry.open(state, "1", "big.log", "x", "log", isReadOnly = true))
        assertEquals(
            TabRejection.NOT_EDITABLE,
            (registry.edit(state, "1", "y") as TabsResult.Rejected).reason,
        )
        assertFalse(state.buffers.single().isDirty)
    }

    @Test
    fun tabCapAndCloseAllAreEnforced() {
        var state = openedState()
        assertEquals(
            TabRejection.TOO_MANY_TABS,
            (registry.open(state, "3", "c.py", "print(1)", "python") as TabsResult.Rejected).reason,
        )
        state = changed(registry.edit(state, "1", "dirty"))
        assertEquals(
            TabRejection.NOT_EDITABLE,
            (registry.closeAll(state) as TabsResult.Rejected).reason,
        )
        state = changed(registry.closeAll(state, force = true))
        assertTrue(state.buffers.isEmpty())
        assertNull(state.activeId)
        assertEquals(0, state.dirtyCount)
    }

    @Test
    fun emptyPathAndUnknownTabsAreRejected() {
        assertTrue(registry.open(registry.emptyState(), "1", "  ", "x", "plaintext") is TabsResult.Rejected)
        assertEquals(
            TabRejection.UNKNOWN_TAB,
            (registry.select(registry.emptyState(), "zz") as TabsResult.Rejected).reason,
        )
    }
}
