package com.infinitycode.rea

import com.infinitycode.mcp.McpStatus
import com.infinitycode.mcp.OpenCodeMcpRepository
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReaMcpSyncTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var configDir: File
    private lateinit var configFile: File

    @Before
    fun setUp() {
        configDir = File(temp.root, "config")
        configFile = File(configDir, "opencode.json")
    }

    private fun repository() = OpenCodeMcpRepository(configFile)

    private fun parse(): JsonObject = Json.parseToJsonElement(configFile.readText()) as JsonObject

    private fun entry(name: String): JsonObject =
        ((parse()["mcp"] as JsonObject)["servers"] as JsonObject)[name] as JsonObject

    private fun writeConfig(text: String) {
        configDir.mkdirs()
        configFile.writeText(text)
    }

    private fun env(profile: String = "off") = mapOf(
        "REA_MCP_TOOL_FAMILIES" to "android,artifact",
        "REA_MCP_OUTPUT_SCHEMA_PROFILE" to profile,
        "REA_MCP_MAX_RESPONSE_BYTES" to "10485760",
    )

    private fun desired(rea: Boolean, craft: Boolean, profile: String = "off") =
        ReaMcpReconciler.desired(rea, craft, env(profile))

    @Test
    fun installedEnginesAreAddedOnceAndTheSecondPassIsANoop() {
        val repo = repository()
        val first = ReaMcpSync.reconcile(repo, desired(true, true), emptyMap()).getOrThrow()

        assertEquals(setOf("rea", "craft-anything"), first.changes.map { it.name }.toSet())
        assertTrue(first.changes.all { it.enabled })
        assertEquals(listOf("rea", "mcp"), (entry("rea")["command"] as JsonArray).map { it.jsonPrimitive.content })
        assertEquals(
            "off",
            ((entry("rea")["environment"] as JsonObject)["REA_MCP_OUTPUT_SCHEMA_PROFILE"]?.jsonPrimitive?.content),
        )
        assertEquals(listOf("craft-anything-cli", "mcp"), (entry("craft-anything")["command"] as JsonArray).map { it.jsonPrimitive.content })
        assertEquals(setOf("rea", "craft-anything"), repo.managedNames().getOrThrow())

        val before = configFile.readBytes()
        val second = ReaMcpSync.reconcile(repo, desired(true, true), first.fingerprints).getOrThrow()
        assertTrue(second.changes.isEmpty())
        assertTrue(before.contentEquals(configFile.readBytes()))
    }

    @Test
    fun aDisabledEntryIsNeverReEnabledByReinstallOrResync() {
        val repo = repository()
        val first = ReaMcpSync.reconcile(repo, desired(true, false), emptyMap()).getOrThrow()
        assertTrue(repo.setEnabled("rea", false).isSuccess)

        val second = ReaMcpSync.reconcile(repo, desired(true, false), first.fingerprints).getOrThrow()
        assertTrue(second.changes.isEmpty())
        assertEquals(McpStatus.DISABLED, repo.listServers().getOrThrow().first { it.name == "rea" }.status)

        val third = ReaMcpSync.reconcile(repo, desired(false, false), first.fingerprints).getOrThrow()
        assertTrue(third.changes.isEmpty())
        assertTrue(entry("rea")["disabled"]?.jsonPrimitive?.boolean == true)
    }

    @Test
    fun aUserEditedEntryIsNotOverwrittenAndIsReported() {
        val repo = repository()
        val first = ReaMcpSync.reconcile(repo, desired(true, false), emptyMap()).getOrThrow()

        writeConfig(
            """
            {
              "mcp": {
                "servers": {
                  "rea": {
                    "type": "local",
                    "command": ["my-own", "rea"]
                  }
                }
              }
            }
            """.trimIndent(),
        )
        val before = configFile.readBytes()

        val second = ReaMcpSync.reconcile(repo, desired(true, false), first.fingerprints).getOrThrow()

        assertTrue(second.changes.isEmpty())
        assertEquals(listOf("rea"), second.userEdited)
        assertTrue(before.contentEquals(configFile.readBytes()))
    }

    @Test
    fun aUserOwnedEntryIsNeverTouched() {
        writeConfig(
            """{"mcp":{"servers":{"rea":{"type":"local","command":["theirs"]}}}}""",
        )
        val before = configFile.readBytes()

        val outcome = ReaMcpSync.reconcile(repository(), desired(true, false), emptyMap()).getOrThrow()

        assertEquals(listOf("rea"), outcome.userEdited)
        assertTrue(before.contentEquals(configFile.readBytes()))
    }

    @Test
    fun uninstallingDisablesTheEntryButKeepsIt() {
        val repo = repository()
        val first = ReaMcpSync.reconcile(repo, desired(true, false), emptyMap()).getOrThrow()

        val outcome = ReaMcpSync.reconcile(repo, desired(false, false), first.fingerprints).getOrThrow()

        assertEquals(listOf("rea"), outcome.changes.map { it.name })
        assertFalse(outcome.changes.single().enabled)
        assertTrue(entry("rea")["disabled"]?.jsonPrimitive?.boolean == true)
        assertEquals(setOf("rea"), repo.managedNames().getOrThrow())
    }

    @Test
    fun nothingIsAddedWhileTheEngineIsNotInstalled() {
        val outcome = ReaMcpSync.reconcile(repository(), desired(false, false), emptyMap()).getOrThrow()

        assertTrue(outcome.changes.isEmpty())
        assertFalse(configFile.exists())
    }

    @Test
    fun otherKeysAndMcpEntriesKeepTheirOrder() {
        writeConfig(
            """
            {
              "${'$'}schema": "https://opencode.ai/config.json",
              "model": "provider/model",
              "mcp": {
                "servers": {
                  "zeta": {"type": "remote", "url": "https://zeta.example/mcp"},
                  "userServer": {"type": "remote", "url": "https://user.example/mcp"}
                },
                "timeout": {"startup": 5000}
              }
            }
            """.trimIndent(),
        )
        val before = parse()

        ReaMcpSync.reconcile(repository(), desired(true, true), emptyMap()).getOrThrow()
        val after = parse()

        assertEquals(before.keys.toList(), after.keys.toList())
        assertEquals(before["model"], after["model"])
        val servers = (after["mcp"] as JsonObject)["servers"] as JsonObject
        assertEquals(listOf("zeta", "userServer", "rea", "craft-anything"), servers.keys.toList())
        assertEquals(
            (before["mcp"] as JsonObject)["timeout"],
            (after["mcp"] as JsonObject)["timeout"],
        )
    }

    @Test
    fun corruptConfigIsRefusedAndLeftByteForByte() {
        writeConfig("{ not json")
        val before = configFile.readBytes()

        val result = ReaMcpSync.reconcile(repository(), desired(true, true), emptyMap())

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("could not be read"))
        assertTrue(before.contentEquals(configFile.readBytes()))
    }

    @Test
    fun aProfileChangeUpdatesTheEnvironmentButKeepsTheUserChoice() {
        val repo = repository()
        val first = ReaMcpSync.reconcile(repo, desired(true, false, "off"), emptyMap()).getOrThrow()

        val updated = ReaMcpSync.reconcile(repo, desired(true, false, "compact"), first.fingerprints).getOrThrow()

        assertEquals(listOf("rea"), updated.changes.map { it.name })
        assertEquals(
            "compact",
            ((entry("rea")["environment"] as JsonObject)["REA_MCP_OUTPUT_SCHEMA_PROFILE"]?.jsonPrimitive?.content),
        )
    }
}
