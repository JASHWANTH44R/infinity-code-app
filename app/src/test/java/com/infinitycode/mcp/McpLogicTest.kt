package com.infinitycode.mcp

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpLogicTest {

    // 1. parsePairs

    @Test
    fun parsePairsSkipsBlankLinesAndLinesWithoutSeparator() {
        val text = """
            |
            |Authorization: Bearer a:b
            |X-Key :   value with spaces
            |not a pair
            |   
        """.trimMargin()

        assertEquals(
            mapOf(
                "Authorization" to "Bearer a:b",
                "X-Key" to "value with spaces",
            ),
            McpLogic.parsePairs(text, ':'),
        )
    }

    @Test
    fun parsePairsKeepsEverythingAfterTheFirstSeparator() {
        assertEquals(
            mapOf("Authorization" to "Bearer a:b"),
            McpLogic.parsePairs("Authorization: Bearer a:b", ':'),
        )
    }

    @Test
    fun parsePairsLastDuplicateWins() {
        assertEquals(
            mapOf("A" to "2"),
            McpLogic.parsePairs("A: 1\nA: 2", ':'),
        )
    }

    // 2. splitCommand

    @Test
    fun splitCommandSplitsPlainWords() {
        assertEquals(listOf("git", "commit", "-m", "fix"), McpLogic.splitCommand("git commit -m fix"))
    }

    @Test
    fun splitCommandHonoursDoubleAndSingleQuotes() {
        assertEquals(listOf("open", "my file.txt"), McpLogic.splitCommand("open \"my file.txt\""))
        assertEquals(listOf("echo", "hello world"), McpLogic.splitCommand("echo 'hello world'"))
        assertEquals(
            listOf("cmd", "a b", "c d"),
            McpLogic.splitCommand("cmd \"a b\" 'c d'"),
        )
    }

    @Test
    fun splitCommandCollapsesExtraWhitespace() {
        assertEquals(listOf("a", "b", "c"), McpLogic.splitCommand("  a   b\tc  "))
    }

    @Test
    fun splitCommandReturnsEmptyListForEmptyInput() {
        assertEquals(emptyList<String>(), McpLogic.splitCommand(""))
        assertEquals(emptyList<String>(), McpLogic.splitCommand("   \t\n"))
    }

    @Test
    fun splitCommandUnbalancedQuoteConsumesRestOfInput() {
        // Documented behaviour: the quote is removed and the remainder becomes one word.
        assertEquals(
            listOf("cmd", "unterminated value"),
            McpLogic.splitCommand("cmd \"unterminated value"),
        )
        assertEquals(
            listOf("cmd", "unterminated value"),
            McpLogic.splitCommand("cmd 'unterminated value"),
        )
    }

    // 3. joinCommand round trip

    @Test
    fun joinCommandQuotesPartsWithSpaces() {
        assertEquals("cmd plain", McpLogic.joinCommand(listOf("cmd", "plain")))
        val parts = listOf("cp", "/tmp/my file.txt", "out/other file.txt")
        assertEquals("cp \"/tmp/my file.txt\" \"out/other file.txt\"", McpLogic.joinCommand(parts))
        assertEquals(parts, McpLogic.splitCommand(McpLogic.joinCommand(parts)))
    }

    // 4. isValidName

    @Test
    fun isValidNameAcceptsValidNames() {
        assertTrue(McpLogic.isValidName("a"))
        assertTrue(McpLogic.isValidName("my_server-1"))
        assertTrue(McpLogic.isValidName("a".repeat(64)))
        assertTrue(McpLogic.isValidName("  trimmed  "))
    }

    @Test
    fun isValidNameRejectsInvalidNames() {
        assertFalse(McpLogic.isValidName(""))
        assertFalse(McpLogic.isValidName("_a"))
        assertFalse(McpLogic.isValidName("-a"))
        assertFalse(McpLogic.isValidName("a b"))
        assertFalse(McpLogic.isValidName("a".repeat(65)))
        assertFalse(McpLogic.isValidName("naïve"))
        assertFalse(McpLogic.isValidName("a.b"))
    }

    // 5. isValidDraft

    @Test
    fun isValidDraftChecksTransportTargets() {
        assertFalse(McpLogic.isValidDraft(McpDraft(name = "r", remote = true, url = "ftp://example.com")))
        assertTrue(McpLogic.isValidDraft(McpDraft(name = "r", remote = true, url = "https://example.com")))
        assertTrue(McpLogic.isValidDraft(McpDraft(name = "r", remote = true, url = "  http://example.com  ")))
        assertFalse(McpLogic.isValidDraft(McpDraft(name = "r", remote = false, command = "   ")))
        assertTrue(McpLogic.isValidDraft(McpDraft(name = "r", remote = false, command = "run --flag")))
        assertFalse(McpLogic.isValidDraft(McpDraft(name = "bad name", remote = false, command = "run")))
    }

    // 6. statusOf

    @Test
    fun statusOfMapsEveryStatus() {
        assertEquals(McpStatus.CONNECTED, McpLogic.statusOf("connected"))
        assertEquals(McpStatus.FAILED, McpLogic.statusOf("failed"))
        assertEquals(McpStatus.DISABLED, McpLogic.statusOf("disabled"))
        assertEquals(McpStatus.NEEDS_AUTH, McpLogic.statusOf("needs_auth"))
        assertEquals(McpStatus.NEEDS_AUTH, McpLogic.statusOf("needs_client_registration"))
        assertEquals(McpStatus.PENDING, McpLogic.statusOf("pending"))
        assertEquals(McpStatus.NOT_STARTED, McpLogic.statusOf(null))
        assertEquals(McpStatus.OTHER, McpLogic.statusOf("exploded"))
        assertEquals(McpStatus.OTHER, McpLogic.statusOf(""))
    }

    // 7. toConfigJson / draftFromConfig round trip

    @Test
    fun remoteDraftRoundTripsAndOmitsEmptyHeaders() {
        val draft = McpDraft(
            name = "remote1",
            remote = true,
            url = " https://example.com/mcp ",
            headers = "Authorization: Bearer a:b\nX-Trace: one two",
        )

        val config = McpLogic.toConfigJson(draft)
        assertEquals("remote", config["type"]?.jsonPrimitive?.content)
        assertEquals("https://example.com/mcp", config["url"]?.jsonPrimitive?.content)
        val headers = config["headers"] as JsonObject
        assertEquals("Bearer a:b", headers["Authorization"]?.jsonPrimitive?.content)
        assertEquals("one two", headers["X-Trace"]?.jsonPrimitive?.content)

        val back = McpLogic.draftFromConfig("remote1", config)
        assertFalse(back.isNew)
        assertTrue(back.remote)
        assertEquals("remote1", back.name)
        assertEquals("https://example.com/mcp", back.url)
        assertEquals("Authorization: Bearer a:b\nX-Trace: one two", back.headers)
        assertEquals("", back.command)
        assertEquals("", back.env)

        val noHeaders = McpLogic.toConfigJson(McpDraft(name = "r2", remote = true, url = "http://example.com"))
        assertNull(noHeaders["headers"])
    }

    @Test
    fun localDraftRoundTripsAndOmitsEmptyEnvironment() {
        val draft = McpDraft(
            name = "local1",
            remote = false,
            command = "run --path \"/tmp/a b\"",
            env = "TOKEN=abc\nDEBUG=true",
        )

        val config = McpLogic.toConfigJson(draft)
        assertEquals("local", config["type"]?.jsonPrimitive?.content)
        val command = config["command"] as JsonArray
        assertEquals(
            listOf("run", "--path", "/tmp/a b"),
            command.map { it.jsonPrimitive.content },
        )
        val environment = config["environment"] as JsonObject
        assertEquals("abc", environment["TOKEN"]?.jsonPrimitive?.content)
        assertEquals("true", environment["DEBUG"]?.jsonPrimitive?.content)

        val back = McpLogic.draftFromConfig("local1", config)
        assertFalse(back.remote)
        assertEquals("local1", back.name)
        assertEquals("run --path \"/tmp/a b\"", back.command)
        assertEquals("TOKEN=abc\nDEBUG=true", back.env)
        assertEquals("", back.url)
        assertFalse(back.isNew)

        val noEnvironment = McpLogic.toConfigJson(McpDraft(name = "l2", remote = false, command = "x"))
        assertNull(noEnvironment["environment"])
    }

    // 8. draftFromConfig tolerates an empty object

    @Test
    fun draftFromConfigWithEmptyObjectDoesNotThrow() {
        assertEquals(
            McpDraft(name = "empty", remote = true, isNew = false),
            McpLogic.draftFromConfig("empty", JsonObject(emptyMap())),
        )
    }

    // 9. mergeServers

    @Test
    fun mergeServersUnionsAllSourcesAndSortsByName() {
        val saved = mapOf(
            "savedOnly" to JsonObject(emptyMap()),
            "all" to JsonObject(emptyMap()),
        )
        val live = mapOf<String, Pair<String?, String?>>(
            "liveOnly" to (null to null),
            "all" to ("failed" to "boom"),
        )
        val off = setOf("offOnly", "all")

        val merged = McpLogic.mergeServers(saved, live, off)
        assertEquals(listOf("all", "liveOnly", "offOnly", "savedOnly"), merged.map { it.name })

        val all = merged.first { it.name == "all" }
        assertTrue(all.saved)
        assertEquals("disabled", all.statusRaw)
        assertNull(all.error)
        assertEquals(McpStatus.DISABLED, all.status)

        val offOnly = merged.first { it.name == "offOnly" }
        assertFalse(offOnly.saved)
        assertEquals("disabled", offOnly.statusRaw)
        assertNull(offOnly.error)

        val liveOnly = merged.first { it.name == "liveOnly" }
        assertFalse(liveOnly.saved)
        assertNull(liveOnly.statusRaw)
        assertNull(liveOnly.error)
        assertEquals(McpStatus.NOT_STARTED, liveOnly.status)

        val savedOnly = merged.first { it.name == "savedOnly" }
        assertTrue(savedOnly.saved)
        assertEquals(JsonObject(emptyMap()), savedOnly.config)
    }

    @Test
    fun mergeServersKeepsLiveStatusAndError() {
        val merged = McpLogic.mergeServers(
            saved = emptyMap(),
            live = mapOf("x" to ("failed" to "boom")),
            off = emptySet(),
        )

        assertEquals(1, merged.size)
        assertEquals("x", merged.single().name)
        assertEquals("failed", merged.single().statusRaw)
        assertEquals("boom", merged.single().error)
        assertEquals(McpStatus.FAILED, merged.single().status)
    }

    @Test
    fun mergeServersDropsBlankNames() {
        val merged = McpLogic.mergeServers(
            saved = mapOf("" to JsonObject(emptyMap())),
            live = mapOf("  " to (null to null)),
            off = setOf(""),
        )
        assertTrue(merged.isEmpty())
    }
}
