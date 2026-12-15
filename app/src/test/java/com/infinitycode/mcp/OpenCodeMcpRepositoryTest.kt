package com.infinitycode.mcp

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OpenCodeMcpRepositoryTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var configDir: File
    private lateinit var configFile: File
    private var changed = 0

    @Before
    fun setUp() {
        configDir = File(temp.root, "config")
        configFile = File(configDir, "opencode.json")
        changed = 0
    }

    private fun repository(): OpenCodeMcpRepository =
        OpenCodeMcpRepository(configFile) { changed++ }

    private fun writeConfig(text: String) {
        configDir.mkdirs()
        configFile.writeText(text)
    }

    private fun parseConfig(): JsonObject =
        Json.parseToJsonElement(configFile.readText()) as JsonObject

    private fun servers(root: JsonObject = parseConfig()): JsonObject =
        (root["mcp"] as JsonObject)["servers"] as JsonObject

    private fun entry(name: String, root: JsonObject = parseConfig()): JsonObject =
        servers(root)[name] as JsonObject

    private fun managedSidecar(): JsonObject =
        Json.parseToJsonElement(File(configDir, "infinity-mcp.json").readText()) as JsonObject

    // 1. Missing file

    @Test
    fun listServersOnMissingFileReturnsEmptyAndCreatesNothing() {
        val listed = repository().listServers()

        assertTrue(listed.isSuccess)
        assertTrue(listed.getOrThrow().isEmpty())
        assertFalse(configFile.exists())
        assertFalse(configDir.exists())
        assertFalse(File(configDir, "infinity-mcp.json").exists())
    }

    // 2. Remote upsert

    @Test
    fun upsertRemoteCreatesParentsFileEntryAndManagedName() {
        val repo = repository()
        val result = repo.upsert(
            McpDraft(
                name = "remote1",
                remote = true,
                url = "https://example.com/mcp",
                headers = "Authorization: Bearer token",
            ),
        )

        assertTrue(result.isSuccess)
        assertTrue(configDir.isDirectory)
        val remote = entry("remote1")
        assertEquals("remote", remote["type"]?.jsonPrimitive?.content)
        assertEquals("https://example.com/mcp", remote["url"]?.jsonPrimitive?.content)
        assertEquals(
            "Bearer token",
            (remote["headers"] as JsonObject)["Authorization"]?.jsonPrimitive?.content,
        )
        assertFalse(remote.containsKey("enabled"))
        assertFalse(remote.containsKey("disabled"))

        val text = configFile.readText()
        assertTrue(text.startsWith("{\n  \"mcp\""))
        assertTrue(text.endsWith("\n"))
        assertFalse(text.endsWith("\n\n"))

        assertEquals(
            listOf("remote1"),
            (managedSidecar()["managed"] as JsonArray).map { it.jsonPrimitive.content },
        )
        assertEquals(setOf("remote1"), repo.managedNames().getOrThrow())
    }

    @Test
    fun repeatedUpsertDoesNotDuplicateManagedName() {
        val repo = repository()
        assertTrue(repo.upsert(McpDraft(name = "one", remote = true, url = "https://one.example/mcp")).isSuccess)
        assertTrue(repo.upsert(McpDraft(name = "one", remote = true, url = "https://two.example/mcp")).isSuccess)

        assertEquals(
            listOf("one"),
            (managedSidecar()["managed"] as JsonArray).map { it.jsonPrimitive.content },
        )
    }

    // 3. Local upsert

    @Test
    fun upsertLocalWritesCommandArrayAndEnvironment() {
        val draft = McpDraft(
            name = "local1",
            remote = false,
            command = "run --path \"/tmp/a b\"",
            env = "TOKEN=abc\nDEBUG=true",
        )

        assertTrue(repository().upsert(draft).isSuccess)
        val local = entry("local1")
        assertEquals("local", local["type"]?.jsonPrimitive?.content)
        assertEquals(
            listOf("run", "--path", "/tmp/a b"),
            (local["command"] as JsonArray).map { it.jsonPrimitive.content },
        )
        val environment = local["environment"] as JsonObject
        assertEquals("abc", environment["TOKEN"]?.jsonPrimitive?.content)
        assertEquals("true", environment["DEBUG"]?.jsonPrimitive?.content)
        assertFalse(local.containsKey("url"))
    }

    // 4. Preservation

    @Test
    fun existingTopLevelAndOtherMcpEntriesSurviveAllWritesInOrder() {
        writeConfig(
            """
            {
              "${'$'}schema": "https://opencode.ai/config.json",
              "model": "provider/model",
              "provider": {
                "p": {"name": "P"}
              },
              "mcp": {
                "servers": {
                  "userServer": {"type": "remote", "url": "https://user.example/mcp"},
                  "untouched": {"type": "local", "command": ["echo"]}
                }
              }
            }
            """.trimIndent(),
        )
        val initial = parseConfig()
        val initialProvider = initial["provider"]
        val initialUntouched = servers(initial)["untouched"]

        val repo = repository()
        assertTrue(repo.upsert(McpDraft(name = "managed1", remote = true, url = "https://managed.example/mcp")).isSuccess)
        assertTrue(repo.setEnabled("userServer", false).isSuccess)
        assertTrue(repo.remove("managed1").isSuccess)

        val after = parseConfig()
        assertEquals(listOf("${'$'}schema", "model", "provider", "mcp"), after.keys.toList())
        assertEquals(initial["model"], after["model"])
        assertEquals(initialProvider, after["provider"])
        assertEquals(initialUntouched, servers(after)["untouched"])

        val user = servers(after)["userServer"] as JsonObject
        assertEquals("remote", user["type"]?.jsonPrimitive?.content)
        assertEquals("https://user.example/mcp", user["url"]?.jsonPrimitive?.content)
        assertTrue(user["disabled"]?.jsonPrimitive?.boolean == true)
        assertFalse(servers(after).containsKey("managed1"))
    }

    // 5. Replacing a disabled managed server keeps it disabled

    @Test
    fun replacingManagedServerKeepsDisabledState() {
        val repo = repository()
        assertTrue(repo.upsert(McpDraft(name = "srv", remote = true, url = "https://one.example/mcp")).isSuccess)
        assertTrue(repo.setEnabled("srv", false).isSuccess)
        assertTrue(
            repo.upsert(
                McpDraft(
                    name = "srv",
                    remote = true,
                    url = "https://two.example/mcp",
                    headers = "X-Test: yes",
                ),
            ).isSuccess,
        )

        val srv = entry("srv")
        assertEquals("https://two.example/mcp", srv["url"]?.jsonPrimitive?.content)
        assertEquals("yes", (srv["headers"] as JsonObject)["X-Test"]?.jsonPrimitive?.content)
        assertTrue(srv["disabled"]?.jsonPrimitive?.boolean == true)
    }

    // 6. Editing a user-owned server is refused

    @Test
    fun upsertUserOwnedFailsAndLeavesFileUntouched() {
        writeConfig("""{"mcp":{"servers":{"userServer":{"type":"remote","url":"https://user.example/mcp"}}}}""")
        val before = configFile.readBytes()

        val repo = repository()
        val result = repo.upsert(
            McpDraft(name = "userServer", remote = true, url = "https://other.example/mcp"),
        )

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is IllegalStateException)
        assertEquals("not managed", result.exceptionOrNull()?.message)
        assertArrayEquals(before, configFile.readBytes())
        assertFalse(File(configDir, "infinity-mcp.json").exists())
        assertEquals(0, changed)
    }

    // 7. setEnabled on a user-owned server

    @Test
    fun setEnabledWorksOnUserOwnedAndUsesDisabledFlag() {
        writeConfig("""{"mcp":{"servers":{"userServer":{"type":"remote","url":"https://user.example/mcp"}}}}""")
        val repo = repository()

        assertTrue(repo.setEnabled("userServer", false).isSuccess)
        assertTrue(entry("userServer")["disabled"]?.jsonPrimitive?.boolean == true)
        assertEquals(McpStatus.DISABLED, repo.listServers().getOrThrow().single().status)

        assertTrue(repo.setEnabled("userServer", true).isSuccess)
        assertTrue(entry("userServer")["disabled"]?.jsonPrimitive?.boolean == false)
        assertEquals(McpStatus.NOT_STARTED, repo.listServers().getOrThrow().single().status)
        assertFalse(entry("userServer").containsKey("enabled"))
    }

    // 8. Unknown names

    @Test
    fun setEnabledAndRemoveUnknownNameFail() {
        val repo = repository()

        val setResult = repo.setEnabled("missing", false)
        assertTrue(setResult.isFailure)
        assertTrue(setResult.exceptionOrNull() is NoSuchElementException)
        assertEquals("missing", setResult.exceptionOrNull()?.message)

        val removeResult = repo.remove("missing")
        assertTrue(removeResult.isFailure)
        assertTrue(removeResult.exceptionOrNull() is NoSuchElementException)
        assertEquals("missing", removeResult.exceptionOrNull()?.message)

        assertFalse(configFile.exists())
        assertEquals(0, changed)
    }

    // 9. Remove

    @Test
    fun removeDeletesManagedEntryAndManagedNameButRefusesUserOwned() {
        writeConfig("""{"mcp":{"servers":{"userServer":{"type":"remote","url":"https://user.example/mcp"}}}}""")
        val repo = repository()
        assertTrue(repo.upsert(McpDraft(name = "managed1", remote = true, url = "https://managed.example/mcp")).isSuccess)

        assertTrue(repo.remove("managed1").isSuccess)
        assertFalse(servers().containsKey("managed1"))
        assertEquals(setOf("userServer"), servers().keys)
        assertTrue(repo.managedNames().getOrThrow().isEmpty())

        val userRemove = repo.remove("userServer")
        assertTrue(userRemove.isFailure)
        assertTrue(userRemove.exceptionOrNull() is IllegalStateException)
        assertEquals("not managed", userRemove.exceptionOrNull()?.message)
    }

    @Test
    fun removingLastManagedServerLeavesEmptyMcpObject() {
        val repo = repository()
        assertTrue(repo.upsert(McpDraft(name = "only", remote = true, url = "https://only.example/mcp")).isSuccess)
        assertTrue(repo.remove("only").isSuccess)

        assertEquals(JsonObject(emptyMap()), parseConfig()["mcp"])
        assertTrue(repo.managedNames().getOrThrow().isEmpty())
    }

    // 10. Invalid drafts

    @Test
    fun invalidDraftsFailWithoutWriting() {
        val repo = repository()
        val drafts = listOf(
            McpDraft(name = "bad name", remote = true, url = "https://example.com"),
            McpDraft(name = "ok", remote = true, url = "ftp://example.com"),
            McpDraft(name = "ok", remote = false, command = "   "),
        )

        drafts.forEach { draft ->
            val result = repo.upsert(draft)
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull() is IllegalArgumentException)
            assertEquals("invalid server", result.exceptionOrNull()?.message)
        }

        assertFalse(configFile.exists())
        assertFalse(configDir.exists())
        assertEquals(0, changed)
    }

    // 11. Corrupt config

    @Test
    fun corruptConfigMakesEveryWriteFailAndLeavesNoArtifacts() {
        writeConfig("{ not json")
        val before = configFile.readBytes()
        val repo = repository()

        val results = listOf(
            repo.upsert(McpDraft(name = "srv", remote = true, url = "https://example.com/mcp")),
            repo.setEnabled("srv", false),
            repo.remove("srv"),
        )

        results.forEach { result ->
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("could not be read"))
        }
        assertArrayEquals(before, configFile.readBytes())
        assertFalse(File(configDir, "opencode.json.infinity-backup").exists())
        assertFalse(File(configDir, "opencode.json.tmp").exists())
        assertFalse(File(configDir, "infinity-mcp.json").exists())
        assertEquals(0, changed)
    }

    // 12. Backup

    @Test
    fun firstWriteCreatesBackupAndSecondDoesNotOverwriteIt() {
        writeConfig("""{"model":"a/b"}""")
        val original = configFile.readBytes()
        val repo = repository()

        assertTrue(repo.upsert(McpDraft(name = "one", remote = true, url = "https://one.example/mcp")).isSuccess)
        val backup = File(configDir, "opencode.json.infinity-backup")
        assertTrue(backup.exists())
        assertArrayEquals(original, backup.readBytes())
        val firstBackup = backup.readBytes()

        assertTrue(repo.upsert(McpDraft(name = "one", remote = true, url = "https://two.example/mcp")).isSuccess)
        assertArrayEquals(firstBackup, backup.readBytes())
        assertFalse(configFile.readBytes().contentEquals(original))
    }

    // 13. No temp file

    @Test
    fun noTempFileRemainsAfterSuccess() {
        val repo = repository()
        assertTrue(repo.upsert(McpDraft(name = "srv", remote = true, url = "https://example.com/mcp")).isSuccess)

        assertFalse(File(configDir, "opencode.json.tmp").exists())
        assertFalse(File(configDir, "infinity-mcp.json.tmp").exists())
        assertTrue(configDir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
    }

    // 14. Missing or corrupt sidecar

    @Test
    fun missingOrCorruptSidecarTreatsServersAsUserOwned() {
        writeConfig("""{"mcp":{"servers":{"userServer":{"type":"remote","url":"https://user.example/mcp"}}}}""")
        val repo = repository()

        val noSidecar = repo.listServers().getOrThrow().single()
        assertEquals("userServer", noSidecar.name)
        assertFalse(noSidecar.saved)
        assertTrue(repo.managedNames().getOrThrow().isEmpty())

        val sidecar = File(configDir, "infinity-mcp.json")
        sidecar.writeText("{ not json")
        val corrupt = repo.listServers().getOrThrow().single()
        assertFalse(corrupt.saved)
        assertTrue(repo.managedNames().getOrThrow().isEmpty())
        assertEquals("{ not json", sidecar.readText())
    }

    // 15. Live status merge

    @Test
    fun listServersMergesLiveAndAddsUserOwnedWithNullStatus() {
        writeConfig("""{"mcp":{"servers":{"userServer":{"type":"remote","url":"https://user.example/mcp"}}}}""")
        val repo = repository()
        assertTrue(repo.upsert(McpDraft(name = "managed1", remote = true, url = "https://managed.example/mcp")).isSuccess)

        val withLive = repo.listServers(
            mapOf<String, Pair<String?, String?>>("managed1" to ("failed" to "boom")),
        ).getOrThrow()
        val managed = withLive.first { it.name == "managed1" }
        assertTrue(managed.saved)
        assertEquals(McpStatus.FAILED, managed.status)
        assertEquals("boom", managed.error)
        assertNotNull(managed.config)
        val user = withLive.first { it.name == "userServer" }
        assertFalse(user.saved)
        assertNull(user.statusRaw)
        assertEquals(McpStatus.NOT_STARTED, user.status)

        val withoutLive = repo.listServers().getOrThrow()
        assertEquals(McpStatus.NOT_STARTED, withoutLive.first { it.name == "managed1" }.status)
    }

    // 16. onChanged

    @Test
    fun onChangedFiresExactlyOncePerSuccessfulWrite() {
        val repo = repository()

        assertTrue(repo.upsert(McpDraft(name = "srv", remote = true, url = "https://example.com/mcp")).isSuccess)
        assertEquals(1, changed)
        assertTrue(repo.setEnabled("srv", false).isSuccess)
        assertEquals(2, changed)
        assertTrue(repo.remove("srv").isSuccess)
        assertEquals(3, changed)

        assertTrue(repo.upsert(McpDraft(name = "bad name", remote = true, url = "https://example.com")).isFailure)
        assertTrue(repo.remove("missing").isFailure)
        assertEquals(3, changed)
    }

    // 17. Default path

    @Test
    fun defaultConfigUsesRootfsHomeAndHonoursCustomHome() {
        val rootfs = File("/tmp/rootfs")
        assertEquals(
            File("/tmp/rootfs/root/.config/opencode/opencode.json"),
            OpenCodeConfigPaths.defaultConfig(rootfs),
        )
        assertEquals(
            File("/tmp/rootfs/alpine/.config/opencode/opencode.json"),
            OpenCodeConfigPaths.defaultConfig(rootfs, "alpine"),
        )
    }

    // V2 compatibility: legacy flat entries are read and migrated on write.

    @Test
    fun legacyFlatEntriesAreListedAndMigratedToV2OnSetEnabled() {
        writeConfig(
            """
            {
              "mcp": {
                "timeout": {"startup": 5000},
                "legacy": {"type": "remote", "url": "https://legacy.example/mcp", "enabled": false}
              }
            }
            """.trimIndent(),
        )
        val repo = repository()

        val listed = repo.listServers().getOrThrow().single()
        assertEquals("legacy", listed.name)
        assertFalse(listed.saved)
        assertEquals(McpStatus.DISABLED, listed.status)

        assertTrue(repo.setEnabled("legacy", true).isSuccess)
        val mcp = parseConfig()["mcp"] as JsonObject
        assertFalse(mcp.containsKey("legacy"))
        assertEquals("5000", (mcp["timeout"] as JsonObject)["startup"]?.jsonPrimitive?.content)
        val legacy = (mcp["servers"] as JsonObject)["legacy"] as JsonObject
        assertEquals("remote", legacy["type"]?.jsonPrimitive?.content)
        assertEquals("https://legacy.example/mcp", legacy["url"]?.jsonPrimitive?.content)
        assertFalse(legacy.containsKey("enabled"))
        assertTrue(legacy["disabled"]?.jsonPrimitive?.boolean == false)
        assertEquals(McpStatus.NOT_STARTED, repo.listServers().getOrThrow().single().status)
    }

    @Test
    fun legacyManagedEntryIsMigratedToV2AndKeepsDisabled() {
        writeConfig(
            """{"mcp":{"legacy":{"type":"remote","url":"https://legacy.example/mcp","enabled":false}}}""",
        )
        File(configDir, "infinity-mcp.json").writeText("""{"managed":["legacy"]}""")
        val repo = repository()

        assertTrue(repo.upsert(McpDraft(name = "legacy", remote = true, url = "https://new.example/mcp")).isSuccess)
        val mcp = parseConfig()["mcp"] as JsonObject
        assertFalse(mcp.containsKey("legacy"))
        val legacy = (mcp["servers"] as JsonObject)["legacy"] as JsonObject
        assertEquals("https://new.example/mcp", legacy["url"]?.jsonPrimitive?.content)
        assertTrue(legacy["disabled"]?.jsonPrimitive?.boolean == true)

        val listed = repo.listServers().getOrThrow().single()
        assertTrue(listed.saved)
        assertEquals(McpStatus.DISABLED, listed.status)
    }

    @Test
    fun upsertMissingAddsOnlyTheFirstTime() {
        val repo = repository()

        assertEquals(true, repo.upsertMissing(McpDraft(name = "preset1", remote = true, url = "https://one.example/mcp")).getOrThrow())
        assertEquals("https://one.example/mcp", entry("preset1")["url"]?.jsonPrimitive?.content)
        assertEquals(setOf("preset1"), repo.managedNames().getOrThrow())

        val before = configFile.readBytes()
        assertEquals(false, repo.upsertMissing(McpDraft(name = "preset1", remote = true, url = "https://two.example/mcp")).getOrThrow())

        assertArrayEquals(before, configFile.readBytes())
        assertEquals("https://one.example/mcp", entry("preset1")["url"]?.jsonPrimitive?.content)
        assertEquals(setOf("preset1"), repo.managedNames().getOrThrow())
    }

    @Test
    fun upsertMissingNeverTouchesAnExistingUserEntry() {
        writeConfig(
            """{"mcp":{"servers":{"mine":{"type":"remote","url":"https://mine.example/mcp"}},"flat":{"type":"remote","url":"https://flat.example/mcp"}}}""",
        )
        val repo = repository()
        val before = configFile.readBytes()

        assertEquals(false, repo.upsertMissing(McpDraft(name = "mine", remote = true, url = "https://new.example/mcp")).getOrThrow())
        assertEquals(false, repo.upsertMissing(McpDraft(name = "flat", remote = true, url = "https://new.example/mcp")).getOrThrow())

        assertArrayEquals(before, configFile.readBytes())
        assertFalse(File(configDir, "infinity-mcp.json").exists())
        assertEquals(emptySet<String>(), repo.managedNames().getOrThrow())
    }
}
