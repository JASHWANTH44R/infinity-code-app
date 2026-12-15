package com.infinitycode.mcp

import com.infinitycode.mcp.local.LocalNotesStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalNotesStoreTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun store(): LocalNotesStore = LocalNotesStore(File(temp.root, "notes.json"))

    @Test
    fun createListAndGetRoundTrip() {
        val store = store()
        val created = store.create("Shopping", "milk\neggs")

        val listed = store.list()
        assertEquals(1, listed.size)
        assertEquals(created.id, listed.first().id)
        assertEquals("Shopping", listed.first().title)
        assertEquals("milk\neggs", store.get(created.id)!!.text)
    }

    @Test
    fun updateReplacesOnlyProvidedFields() {
        val store = store()
        val note = store.create("Title", "body")

        val updated = store.update(note.id, title = "New title", text = null)!!
        assertEquals("New title", updated.title)
        assertEquals("body", updated.text)

        val bodyOnly = store.update(note.id, title = null, text = "new body")!!
        assertEquals("New title", bodyOnly.title)
        assertEquals("new body", bodyOnly.text)
    }

    @Test
    fun appendAddsANewLine() {
        val store = store()
        val note = store.create("Log", "first")

        val appended = store.append(note.id, "second")!!
        assertEquals("first\nsecond", appended.text)
    }

    @Test
    fun deleteRemovesTheNote() {
        val store = store()
        val note = store.create("Temp", "x")

        assertTrue(store.delete(note.id))
        assertTrue(store.list().isEmpty())
        assertFalse(store.delete(note.id))
        assertNull(store.get(note.id))
    }

    @Test
    fun missingAndBlankTitlesGetAFallback() {
        val store = store()
        val note = store.create("   ", "text")
        assertEquals("Untitled", note.title)
    }

    @Test
    fun notesSurviveANewStoreInstanceOverTheSameFile() {
        val file = File(temp.root, "notes.json")
        LocalNotesStore(file).create("Persisted", "value")

        val reopened = LocalNotesStore(file).list()
        assertEquals(1, reopened.size)
        assertEquals("Persisted", reopened.first().title)
        assertNotNull(reopened.first().id)
    }

    @Test
    fun corruptFileIsTreatedAsEmpty() {
        val file = File(temp.root, "notes.json").apply {
            parentFile?.mkdirs()
            writeText("not json")
        }
        assertTrue(LocalNotesStore(file).list().isEmpty())
    }
}