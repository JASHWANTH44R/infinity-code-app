package com.infinitycode.rea

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CraftToolsetArgsTest {

    @Test
    fun versionSevenHelpHasNoToolsetSelectionFlag() {
        val help = """
            Run the MCP server on stdin/stdout

            Usage: craft-anything-cli mcp [OPTIONS]

            Options:
                  --all-tools                List every tool instead of the Essentials plus enabled toolsets
                  --restricted               Run in restricted mode for shared hosts
                  --allow-web                Turn on web tools in restricted mode
                  --allow-capture            Turn on capture tools in restricted mode
                  --inbox <INBOX>            A folder where questions and approvals are posted
              -h, --help                     Print help
        """.trimIndent()

        assertNull(CraftToolsetArgs.toolsetFlag(help))
        assertEquals(emptyList<String>(), CraftToolsetArgs.arguments(null, listOf("native", "android")))
    }

    @Test
    fun aFutureExplicitFlagIsDetectedAndUsed() {
        val help = """
            Options:
                  --toolsets <TOOLSETS>    Comma-separated toolsets to expose
              -h, --help                   Print help
        """.trimIndent()

        assertEquals("--toolsets", CraftToolsetArgs.toolsetFlag(help))
        assertEquals(
            listOf("--toolsets", "native,android"),
            CraftToolsetArgs.arguments("--toolsets", listOf(" native ", "android", "native", "")),
        )
    }

    @Test
    fun advisoryTextNamesTheSelectedToolsetsWithoutInventingAFlag() {
        val text = CraftToolsetArgs.advisory(listOf("native", "android"))

        assertEquals(true, text.contains("native, android"))
        assertEquals(true, text.contains("enable_toolset"))
        assertEquals(true, text.contains("no toolset flag"))
    }

    @Test
    fun emptyAdvisoryTextStillExplainsTheMetaTools() {
        val text = CraftToolsetArgs.advisory(emptyList())

        assertEquals(true, text.contains("list_toolsets"))
        assertEquals(true, text.contains("enable_toolset"))
    }
}
