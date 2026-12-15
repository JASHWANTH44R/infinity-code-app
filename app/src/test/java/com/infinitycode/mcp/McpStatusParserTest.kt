package com.infinitycode.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpStatusParserTest {

    @Test
    fun parsesDataArrayWithNestedStatusObjects() {
        val parsed = McpStatusParser.parse(
            """
            {
              "data": [
                {"name": "stitch", "status": {"status": "connected"}},
                {"name": "files", "status": {"status": "failed", "error": "spawn npx: not found"}},
                {"name": "notes", "status": {"status": "disabled"}}
              ]
            }
            """.trimIndent(),
        )

        assertEquals("connected", parsed.getValue("stitch").first)
        assertEquals("failed", parsed.getValue("files").first)
        assertEquals("spawn npx: not found", parsed.getValue("files").second)
        assertEquals("disabled", parsed.getValue("notes").first)
        assertNull(parsed.getValue("notes").second)
    }

    @Test
    fun parsesDataArrayWithPlainStatusStrings() {
        val parsed = McpStatusParser.parse(
            """{"data":[{"name":"weather","status":"needs_auth"},{"name":"search","status":"pending"}]}""",
        )

        assertEquals("needs_auth", parsed.getValue("weather").first)
        assertEquals("pending", parsed.getValue("search").first)
        assertNull(parsed.getValue("weather").second)
    }

    @Test
    fun parsesDataObjectMapAndServerError() {
        val parsed = McpStatusParser.parse(
            """
            {
              "data": {
                "weather": {"status": "failed", "error": "connection refused"},
                "search": "connected"
              }
            }
            """.trimIndent(),
        )

        assertEquals("failed", parsed.getValue("weather").first)
        assertEquals("connection refused", parsed.getValue("weather").second)
        assertEquals("connected", parsed.getValue("search").first)
    }

    @Test
    fun acceptsRootArrayAndServerIdFallback() {
        val parsed = McpStatusParser.parse(
            """[{"id":"weather","state":"connected"},{"name":"search","state":"failed","error":"boom"}]""",
        )

        assertEquals("connected", parsed.getValue("weather").first)
        assertEquals("failed", parsed.getValue("search").first)
        assertEquals("boom", parsed.getValue("search").second)
    }

    @Test
    fun blankNamesAndUnknownShapesAreIgnored() {
        val parsed = McpStatusParser.parse(
            """{"data":[{"name":"","status":"connected"},{"name":"valid","status":"connected"},"oops"]}""",
        )

        assertEquals(setOf("valid"), parsed.keys)
    }

    @Test
    fun invalidJsonAndBlankBodiesReturnEmptyMaps() {
        assertTrue(McpStatusParser.parse("not json").isEmpty())
        assertTrue(McpStatusParser.parse("").isEmpty())
        assertTrue(McpStatusParser.parse("""{"unexpected":true}""").isEmpty())
    }

    @Test
    fun missingStatusIsKeptAsNullSoTheUiFallsBack() {
        val parsed = McpStatusParser.parse("""{"data":[{"name":"weather"}]}""")

        assertEquals(1, parsed.size)
        assertNull(parsed.getValue("weather").first)
        assertNull(parsed.getValue("weather").second)
    }
}