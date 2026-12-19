package com.infinitycode.engine

import com.infinitycode.data.db.ProviderConfigEntity
import com.infinitycode.data.db.ProviderType
import com.infinitycode.mcp.McpDraft
import com.infinitycode.mcp.OpenCodeMcpRepository
import com.infinitycode.model.CustomAgentConfig
import com.infinitycode.model.CustomAgentScopeMode
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OpenCodeClientConfigWriteTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val client = OpenCodeClient()

    private fun configFile(rootfs: File): File =
        File(rootfs, "root/.config/opencode/opencode.json")

    private fun provider(): ProviderConfigEntity = ProviderConfigEntity(
        id = "prov_custom",
        name = "Custom provider",
        providerTypeId = ProviderType.CUSTOM_OPENAI_COMPATIBLE.id,
        openCodeProviderId = "custom",
        encryptedApiKey = "",
        maskedKeyHint = "",
        baseUrl = "https://custom.example/v1",
        modelId = "model-1",
        isDefault = true,
        createdAtMs = 1L,
        updatedAtMs = 2L,
    )

    private fun parse(file: File): JsonObject =
        Json.parseToJsonElement(file.readText()) as JsonObject

    @Test
    fun writePreservesTheWholeMcpSubtreeAndUpdatesOwnedKeysInOrder() {
        val rootfs = temp.newFolder("rootfs")
        val file = configFile(rootfs)
        file.parentFile!!.mkdirs()
        val original = """
            {
              "${'$'}schema": "https://opencode.ai/config.json",
              "theme": "cream",
              "mcp": {
                "servers": {
                  "userServer": {
                    "type": "remote",
                    "url": "https://user.example/mcp"
                  },
                  "offServer": {
                    "type": "local",
                    "command": [
                      "echo",
                      "hi"
                    ],
                    "disabled": true
                  }
                },
                "legacy": {
                  "type": "remote",
                  "url": "https://legacy.example/mcp",
                  "enabled": false
                },
                "timeout": {
                  "startup": 5000
                }
              },
              "model": "old/model",
              "customKey": {
                "a": 1
              },
              "provider": {
                "old": {
                  "name": "Old"
                }
              }
            }
        """.trimIndent()
        file.writeText(original)
        val beforeMcp = (Json.parseToJsonElement(original) as JsonObject)["mcp"]!!

        val result = client.writeOpenCodeConfig(
            rootfsDir = rootfs,
            providers = listOf(provider()),
            defaultModelOverride = "custom/new",
            enabledPluginSpecs = listOf("file:///root/.config/opencode/plugins/p/index.js"),
            customAgents = listOf(
                CustomAgentConfig(
                    name = "Reviewer",
                    slug = "reviewer",
                    systemPrompt = "Review code",
                    scopeMode = CustomAgentScopeMode.SUBAGENT,
                ),
            ),
        )

        assertTrue(result.isSuccess)
        val after = parse(file)
        assertEquals(beforeMcp.toString(), after["mcp"].toString())
        assertEquals("custom/new", after["model"]!!.jsonPrimitive.content)
        assertEquals("cream", after["theme"]!!.jsonPrimitive.content)
        assertEquals(1, (after["customKey"] as JsonObject)["a"]!!.jsonPrimitive.content.toInt())
        assertTrue((after["provider"] as JsonObject).containsKey("custom"))
        assertFalse(after.containsKey("providers"))
        assertEquals(
            "https://custom.example/v1",
            ((after["provider"] as JsonObject)["custom"] as JsonObject)
                .let { (it["options"] as JsonObject)["baseURL"]!!.jsonPrimitive.content },
        )
        assertEquals(
            listOf("file:///root/.config/opencode/plugins/p/index.js"),
            (after["plugin"] as JsonArray).map { it.jsonPrimitive.content },
        )
        assertEquals(
            "Review code",
            ((after["agents"] as JsonObject)["reviewer"] as JsonObject)["system"]!!.jsonPrimitive.content,
        )
        assertEquals(
            listOf("${'$'}schema", "theme", "mcp", "model", "customKey", "provider", "plugin", "agents"),
            after.keys.toList(),
        )
    }

    @Test
    fun runningTheWriterTwiceLeavesTheSameBytes() {
        val rootfs = temp.newFolder("rootfs")
        val file = configFile(rootfs)
        file.parentFile!!.mkdirs()
        file.writeText(
            """{"mcp":{"servers":{"srv":{"type":"remote","url":"https://example.com/mcp"}}},"custom":true}""",
        )

        assertEquals(file, client.writeOpenCodeConfig(rootfs, listOf(provider())).getOrThrow())
        val first = file.readBytes()
        val firstText = file.readText()

        assertEquals(file, client.writeOpenCodeConfig(rootfs, listOf(provider())).getOrThrow())
        assertArrayEquals(first, file.readBytes())
        assertEquals(firstText, file.readText())
    }

    @Test
    fun corruptConfigIsRefusedAndLeftByteIdentical() {
        val rootfs = temp.newFolder("rootfs")
        val file = configFile(rootfs)
        file.parentFile!!.mkdirs()
        file.writeText("{ not json")
        val before = file.readBytes()

        val result = client.writeOpenCodeConfig(rootfs, listOf(provider()))

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("could not be read"))
        assertArrayEquals(before, file.readBytes())
        assertFalse(File(file.parentFile, "opencode.json.tmp").exists())
    }

    @Test
    fun pluginConfigJsonIsEmittedAsTupleOnlyWhenNonEmpty() {
        val rootfs = temp.newFolder("rootfs_plugins")
        val file = configFile(rootfs)
        file.parentFile!!.mkdirs()
        val specA = "file:///root/.config/opencode/plugins/p1/index.js"
        val specB = "file:///root/.config/opencode/plugins/p2/index.js"

        client.writeOpenCodeConfig(
            rootfsDir = rootfs,
            providers = listOf(provider()),
            enabledPluginSpecs = listOf(specA, specB),
            enabledPluginOptions = mapOf(specA to """{"apiKey":"secret"}""", specB to "{}"),
        ).getOrThrow()

        val plugins = parse(file)["plugin"] as JsonArray
        val configured = plugins[0] as JsonArray
        assertEquals(specA, configured[0].jsonPrimitive.content)
        assertEquals("secret", (configured[1] as JsonObject)["apiKey"]!!.jsonPrimitive.content)
        assertEquals(specB, plugins[1].jsonPrimitive.content)
    }

    @Test
    fun clearingManagedAgentsPreservesTheMcpBlockAndOtherKeys() {
        val rootfs = temp.newFolder("rootfs")
        val file = configFile(rootfs)
        file.parentFile!!.mkdirs()
        file.writeText(
            """{"mcp":{"servers":{"s1":{"type":"remote","url":"https://s1.example/mcp"}}},"agents":{"old":{"system":"x"}},"theme":"cream"}""",
        )

        client.clearManagedCustomAgents(rootfs)

        val after = parse(file)
        assertEquals(
            "https://s1.example/mcp",
            (((after["mcp"] as JsonObject)["servers"] as JsonObject)["s1"] as JsonObject)["url"]!!.jsonPrimitive.content,
        )
        assertFalse(after.containsKey("agents"))
        assertEquals("cream", after["theme"]!!.jsonPrimitive.content)
    }

    @Test
    fun serverSavedByTheRepositorySurvivesAProviderConfigWrite() {
        val rootfs = temp.newFolder("rootfs")
        val file = configFile(rootfs)
        val repository = OpenCodeMcpRepository(file)
        assertTrue(
            repository.upsert(
                McpDraft(
                    name = "saved1",
                    remote = true,
                    url = "https://saved.example/mcp",
                ),
            ).isSuccess,
        )
        val beforeMcp = parse(file)["mcp"]!!

        client.writeOpenCodeConfig(rootfs, listOf(provider())).getOrThrow()

        val after = parse(file)
        assertEquals(beforeMcp.toString(), after["mcp"].toString())
        assertTrue(repository.managedNames().getOrThrow().contains("saved1"))
    }
}
