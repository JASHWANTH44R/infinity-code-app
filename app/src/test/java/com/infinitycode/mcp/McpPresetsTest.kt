package com.infinitycode.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpPresetsTest {

    @Test
    fun presetsHaveTheSpecifiedOrderAndNames() {
        val all = McpPresets.all()
        assertEquals(
            listOf(
                "plugin_developer", "browser", "terminal", "android", "notes", "theme",
                "language", "stitch", "rea", "rea_engine", "craft_anything", "plugin", "custom",
            ),
            all.map { it.id },
        )
        assertEquals(
            listOf(
                "plugin_developer_mcp",
                "browser_mcp",
                "terminal_mcp",
                "android_automation_mcp",
                "notes_mcp",
                "theme_mcp",
                "language_mcp",
                "stitch",
                "rea_mcp",
                "rea",
                "craft-anything",
                null,
                null,
            ),
            all.map { it.serverName },
        )
        assertEquals(McpPresetKind.CUSTOM, all.last().kind)
        assertEquals(McpPresetKind.PLUGIN_PICKER, all[all.lastIndex - 1].kind)
    }

    @Test
    fun loopbackDraftForTerminalUsesPortPathAndDeviceHeader() {
        val terminal = McpPresets.all().first { it.id == "terminal" }
        val draft = McpPresets.draftFor(terminal, 4096, "device-1")!!

        assertTrue(draft.remote)
        assertEquals("terminal_mcp", draft.name)
        assertEquals("http://127.0.0.1:4096/terminal", draft.url)
        assertEquals("X-Device-Id: device-1", draft.headers)
        assertEquals("", draft.command)
        assertEquals("", draft.env)
        assertTrue(draft.isNew)
        assertTrue(McpLogic.isValidDraft(draft))
    }

    @Test
    fun loopbackDraftsUseTheirOwnPath() {
        val expected = mapOf(
            "plugin_developer" to "/plugin_developer",
            "browser" to "/browser",
            "terminal" to "/terminal",
            "android" to "/android",
            "notes" to "/notes",
            "theme" to "/theme",
            "language" to "/language",
            "rea" to "/rea",
        )
        val all = McpPresets.all()
        expected.forEach { (id, path) ->
            val preset = all.first { it.id == id }
            val draft = McpPresets.draftFor(preset, 5000, "key")!!
            assertEquals("http://127.0.0.1:5000$path", draft.url)
            assertEquals("X-Device-Id: key", draft.headers)
        }
    }

    @Test
    fun blankDeviceKeyOmitsTheHeader() {
        val browser = McpPresets.all().first { it.id == "browser" }
        val draft = McpPresets.draftFor(browser, 5000, "   ")!!
        assertEquals("", draft.headers)
        assertEquals("http://127.0.0.1:5000/browser", draft.url)
    }

    @Test
    fun stitchDraftCarriesUrlAndHeaderHint() {
        val stitch = McpPresets.all().first { it.id == "stitch" }
        val draft = McpPresets.draftFor(stitch, 4096, "device-1")!!
        assertTrue(draft.remote)
        assertEquals("stitch", draft.name)
        assertEquals("https://stitch.googleapis.com/mcp", draft.url)
        assertEquals("X-Goog-Api-Key: ", draft.headers)
    }

    @Test
    fun pluginReturnsNullAndCustomReturnsEmptyDraft() {
        val all = McpPresets.all()
        assertNull(McpPresets.draftFor(all.first { it.id == "plugin" }, 4096, "device-1"))
        assertNull(McpPresets.draftFor(all.first { it.id == "rea_engine" }, 4096, "device-1"))
        assertNull(McpPresets.draftFor(all.first { it.id == "craft_anything" }, 4096, "device-1"))
        assertEquals(McpDraft(), McpPresets.draftFor(all.first { it.id == "custom" }, 4096, "device-1"))
    }

    @Test
    fun isAddedOnlyForNamedPresetsWhoseServerExists() {
        val all = McpPresets.all()
        val servers = listOf(
            McpServer(
                name = "terminal_mcp",
                saved = true,
                config = null,
                statusRaw = "connected",
                error = null,
            ),
        )

        assertTrue(McpPresets.isAdded(all.first { it.id == "terminal" }, servers))
        assertFalse(McpPresets.isAdded(all.first { it.id == "browser" }, servers))
        assertFalse(McpPresets.isAdded(all.first { it.id == "custom" }, servers))
        assertFalse(McpPresets.isAdded(all.first { it.id == "plugin" }, servers))

        // Pickers stay "not added" even if a server happens to be called "plugin".
        assertFalse(
            McpPresets.isAdded(
                all.first { it.id == "plugin" },
                listOf(McpServer("plugin", true, null, null, null)),
            ),
        )
    }
}
