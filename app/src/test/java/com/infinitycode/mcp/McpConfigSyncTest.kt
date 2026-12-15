package com.infinitycode.mcp

import com.infinitycode.automation.AutomationMcpCatalog
import com.infinitycode.data.db.McpServerEntity
import com.infinitycode.data.db.McpTransport
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class McpConfigSyncTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var configDir: File
    private lateinit var configFile: File
    private lateinit var repository: OpenCodeMcpRepository

    private val builtinName = AutomationMcpCatalog.BUILTIN_SERVER_NAME
    private val builtinUrl = "http://127.0.0.1:4097/mcp"

    @Before
    fun setUp() {
        configDir = File(temp.root, "config")
        configFile = File(configDir, "opencode.json")
        repository = OpenCodeMcpRepository(configFile)
    }

    private fun server(
        id: String = AutomationMcpCatalog.BUILTIN_SERVER_ID,
        name: String = builtinName,
        transport: McpTransport = McpTransport.HTTP,
        enabled: Boolean = true,
        consented: Boolean = true,
        command: String = "",
        argsJson: String = "[]",
        endpointUrl: String = builtinUrl,
    ): McpServerEntity = McpServerEntity(
        id = id,
        name = name,
        transportId = transport.id,
        enabled = enabled,
        command = command,
        argsJson = argsJson,
        endpointUrl = endpointUrl,
        consentApproved = consented,
        createdAtMs = 1L,
        updatedAtMs = 1L,
    )

    private fun writeConfig(text: String) {
        configDir.mkdirs()
        configFile.writeText(text)
    }

    private fun parse(): JsonObject =
        Json.parseToJsonElement(configFile.readText()) as JsonObject

    private fun entry(name: String): JsonObject =
        ((parse()["mcp"] as JsonObject)["servers"] as JsonObject)[name] as JsonObject

    private fun sidecar(): File = File(configDir, "infinity-mcp.json")

    private fun sync(servers: List<McpServerEntity>): Result<Unit> =
        McpConfigSync.sync(repository, servers, builtinUrl, "token-123")

    @Test
    fun syncAddsMissingBuiltinAndIsIdempotent() {
        assertTrue(sync(listOf(server())).isSuccess)

        val entry = entry(builtinName)
        assertEquals("remote", entry["type"]!!.jsonPrimitive.content)
        assertEquals(builtinUrl, entry["url"]!!.jsonPrimitive.content)
        assertEquals(
            "Bearer token-123",
            (entry["headers"] as JsonObject)["Authorization"]!!.jsonPrimitive.content,
        )
        assertFalse(entry.containsKey("disabled"))
        assertEquals(setOf(builtinName), repository.managedNames().getOrThrow())

        val firstConfig = configFile.readBytes()
        val firstSidecar = sidecar().readBytes()
        assertTrue(sync(listOf(server())).isSuccess)
        assertArrayEquals(firstConfig, configFile.readBytes())
        assertArrayEquals(firstSidecar, sidecar().readBytes())
        assertEquals(setOf(builtinName), repository.managedNames().getOrThrow())
    }

    @Test
    fun syncDoesNotReEnableAServerDisabledInTheRepository() {
        assertTrue(sync(listOf(server())).isSuccess)
        assertTrue(repository.setEnabled(builtinName, false).isSuccess)
        assertTrue(entry(builtinName)["disabled"]!!.jsonPrimitive.boolean)

        assertTrue(sync(listOf(server())).isSuccess)
        assertTrue(entry(builtinName)["disabled"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun syncDoesNotOverwriteAUserEditedEntry() {
        writeConfig(
            """{"mcp":{"servers":{"$builtinName":{"type":"remote","url":"https://user-edited.example/mcp"}}}}""",
        )
        val before = configFile.readBytes()

        assertTrue(sync(listOf(server())).isSuccess)

        assertArrayEquals(before, configFile.readBytes())
        assertFalse(sidecar().exists())
    }

    @Test
    fun flatLegacyEntryIsLeftUntouched() {
        writeConfig(
            """{"mcp":{"legacy":{"type":"remote","url":"https://legacy.example/mcp","enabled":true}}}""",
        )
        val before = configFile.readBytes()

        assertTrue(
            sync(listOf(server(id = "mcp_legacy", name = "legacy", endpointUrl = "https://new.example/mcp"))).isSuccess,
        )

        assertArrayEquals(before, configFile.readBytes())
        assertFalse(sidecar().exists())
    }

    @Test
    fun disabledNewServerWritesNothing() {
        assertTrue(sync(listOf(server(enabled = false))).isSuccess)

        assertFalse(configFile.exists())
        assertFalse(configDir.exists())
        assertFalse(sidecar().exists())
    }

    @Test
    fun syncDisablesManagedEntryWhenTheDatabaseServerTurnsOff() {
        assertTrue(sync(listOf(server())).isSuccess)
        assertFalse(entry(builtinName).containsKey("disabled"))

        assertTrue(sync(listOf(server(enabled = false))).isSuccess)
        assertTrue(entry(builtinName)["disabled"]!!.jsonPrimitive.boolean)
        assertEquals(setOf(builtinName), repository.managedNames().getOrThrow())
    }

    @Test
    fun removeServerDeletesOnlyManagedEntries() {
        assertTrue(sync(listOf(server())).isSuccess)
        assertTrue(McpConfigSync.removeServer(repository, server()).isSuccess)
        assertTrue((parse()["mcp"] as JsonObject).isEmpty())
        assertTrue(repository.managedNames().getOrThrow().isEmpty())

        writeConfig(
            """{"mcp":{"servers":{"user":{"type":"remote","url":"https://user.example/mcp"}}}}""",
        )
        val before = configFile.readBytes()
        assertEquals(
            Result.success(Unit),
            McpConfigSync.removeServer(repository, server(id = "mcp_user", name = "user")),
        )
        assertArrayEquals(before, configFile.readBytes())
    }

    @Test
    fun syncKeepsAServerSavedByTheRepositoryButMissingFromTheDatabase() {
        assertTrue(
            repository.upsert(
                McpDraft(name = "saved1", remote = true, url = "https://saved.example/mcp"),
            ).isSuccess,
        )
        val before = configFile.readBytes()

        assertTrue(sync(emptyList()).isSuccess)

        assertArrayEquals(before, configFile.readBytes())
        assertTrue(repository.managedNames().getOrThrow().contains("saved1"))
    }

    @Test
    fun stdioServerBecomesLocalCommandArray() {
        val local = server(
            id = "mcp_local",
            name = "Local One",
            transport = McpTransport.STDIO,
            command = "run",
            argsJson = """["--path","/tmp/a b"]""",
            endpointUrl = "",
        )

        assertTrue(sync(listOf(local)).isSuccess)

        val entry = entry("local-one")
        assertEquals("local", entry["type"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("run", "--path", "/tmp/a b"),
            (entry["command"] as JsonArray).map { it.jsonPrimitive.content },
        )
        assertFalse(entry.containsKey("url"))
    }

    @Test
    fun oneInvalidServerDoesNotBlockLaterServers() {
        val invalid = server(id = "mcp_bad", name = "bad", endpointUrl = "not-a-url")
        val valid = server(id = "mcp_good", name = "good-server", endpointUrl = "https://good.example/mcp")

        val result = sync(listOf(invalid, valid))

        assertTrue(result.isFailure)
        assertEquals("https://good.example/mcp", entry("good-server")["url"]!!.jsonPrimitive.content)
        assertEquals(setOf("good-server"), repository.managedNames().getOrThrow())
    }

    @Test
    fun explicitToggleReenablesAManagedEntry() {
        assertTrue(sync(listOf(server())).isSuccess)
        assertTrue(repository.setEnabled(builtinName, false).isSuccess)

        assertTrue(McpConfigSync.setEnabled(repository, server(), true).isSuccess)

        assertFalse(entry(builtinName)["disabled"]!!.jsonPrimitive.boolean)
    }
}
