package com.infinitycode.mcp

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpScreenLogicTest {

    private fun server(
        name: String,
        saved: Boolean = true,
        status: String? = null,
        error: String? = null,
        config: kotlinx.serialization.json.JsonObject? = null,
    ) = McpServer(
        name = name,
        saved = saved,
        config = config,
        statusRaw = status,
        error = error,
    )

    // 1. Rows and ownership

    @Test
    fun repositoryManagedServerAllowsEditAndDelete() {
        val row = McpScreenLogic.rowFor(server("weather"), emptySet())

        assertTrue(row.canEdit)
        assertTrue(row.canDelete)
        assertFalse(row.dbManaged)
        assertFalse(row.showConfigSuffix)
    }

    @Test
    fun configOnlyServerShowsNeitherEditNorDelete() {
        val row = McpScreenLogic.rowFor(server("weather", saved = false), emptySet())

        assertFalse(row.canEdit)
        assertFalse(row.canDelete)
        assertFalse(row.dbManaged)
        assertTrue(row.showConfigSuffix)
    }

    @Test
    fun dbOwnedNameWinsOverRepositoryManagedAndIsLabelled() {
        val row = McpScreenLogic.rowFor(
            server("infinity_automation_mcp", saved = true),
            setOf("infinity_automation_mcp"),
        )

        assertFalse(row.canEdit)
        assertFalse(row.canDelete)
        assertTrue(row.dbManaged)
    }

    @Test
    fun dbOwnedConfigOnlyServerIsAlsoLocked() {
        val row = McpScreenLogic.rowFor(
            server("infinity_automation_mcp", saved = false),
            setOf("infinity_automation_mcp"),
        )

        assertFalse(row.canEdit)
        assertFalse(row.canDelete)
        assertTrue(row.dbManaged)
        assertTrue(row.showConfigSuffix)
    }

    @Test
    fun rowsMapEveryServerInOrder() {
        val rows = McpScreenLogic.rows(listOf(server("a"), server("b", saved = false)), emptySet())

        assertEquals(listOf("a", "b"), rows.map { it.server.name })
    }

    // 2. Preset tiles

    @Test
    fun visiblePresetIdsAreShownWithCustomLast() {
        val ids = McpScreenLogic.presetTiles(emptyList()).map { it.spec.id }

        assertEquals(
            listOf(
                "plugin_developer", "browser", "terminal", "notes", "theme",
                "language", "stitch", "rea", "rea_engine", "craft_anything", "custom",
            ),
            ids,
        )
    }

    @Test
    fun availablePresetIdsExposeBothServersToolGroups() {
        // First loopback server (automation + analysis) is DB-managed and shown via sync.
        // Second loopback server (4098) serves these tool groups.
        assertEquals(
            setOf(
                "plugin_developer", "browser", "terminal", "notes", "theme",
                "language", "stitch", "rea", "rea_engine", "craft_anything", "custom",
            ),
            availablePresetIds,
        )
    }

    @Test
    fun hiddenPresetsAreNotShown() {
        val ids = McpScreenLogic.presetTiles(emptyList()).map { it.spec.id }

        assertFalse(ids.contains("android"))
        assertFalse(ids.contains("plugin"))
    }

    @Test
    fun stitchTileIsAddedWhenStitchServerExists() {
        val tiles = McpScreenLogic.presetTiles(listOf(server("stitch")))

        assertTrue(tiles.first { it.spec.id == "stitch" }.added)
        assertFalse(tiles.first { it.spec.id == "custom" }.added)
    }

    @Test
    fun reaPageTilesAreNavigationOnlyAndNeverAdded() {
        val tiles = McpScreenLogic.presetTiles(listOf(server("rea"), server("craft-anything")))

        val rea = tiles.first { it.spec.id == "rea_engine" }
        val craft = tiles.first { it.spec.id == "craft_anything" }
        assertFalse(rea.added)
        assertFalse(craft.added)
        assertEquals(McpPresetKind.REA_PAGE, rea.spec.kind)
        assertEquals("rea", rea.spec.serverName)
        assertEquals("craft-anything", craft.spec.serverName)
    }

    @Test
    fun reaTilesShowSetupUntilTheEngineIsInstalled() {
        assertEquals(
            ReaPresetTileState.SETUP,
            McpScreenLogic.reaPresetState("rea_engine", emptyList(), emptySet(), emptyMap()),
        )
        assertEquals(
            ReaPresetTileState.SETUP,
            McpScreenLogic.reaPresetState(
                "craft_anything",
                listOf(server("craft-anything")),
                emptySet(),
                emptyMap(),
            ),
        )
        assertEquals(null, McpScreenLogic.reaPresetState("rea", emptyList(), emptySet(), emptyMap()))
    }

    @Test
    fun reaTileShowsEnabledWhenTheManagedEntryIsEnabled() {
        val config = localConfig("rea", listOf("rea", "mcp"), emptyMap())
        val tile = McpScreenLogic.presetTiles(
            servers = listOf(server("rea", config = config)),
            reaInstalled = setOf("rea"),
            reaFingerprints = mapOf(
                "rea" to com.infinitycode.rea.ReaMcpReconciler.fingerprintOfConfig(config),
            ),
        ).first { it.spec.id == "rea_engine" }

        assertEquals(ReaPresetTileState.ENABLED, tile.reaState)
    }

    @Test
    fun reaTileShowsDisabledWhenTheEntryIsSwitchedOff() {
        val config = localConfig("rea", listOf("rea", "mcp"), emptyMap())
        val tile = McpScreenLogic.presetTiles(
            servers = listOf(server("rea", status = "disabled", config = config)),
            reaInstalled = setOf("rea"),
            reaFingerprints = mapOf(
                "rea" to com.infinitycode.rea.ReaMcpReconciler.fingerprintOfConfig(config),
            ),
        ).first { it.spec.id == "rea_engine" }

        assertEquals(ReaPresetTileState.DISABLED, tile.reaState)
    }

    @Test
    fun reaTileShowsUserEditedWhenTheEntryDiffersFromWhatWeWrote() {
        val config = localConfig("rea", listOf("custom", "mcp"), emptyMap())
        val stored = com.infinitycode.rea.ReaMcpReconciler.fingerprint(
            listOf("rea", "mcp"),
            mapOf("REA_MCP_OUTPUT_SCHEMA_PROFILE" to "off"),
        )
        val tile = McpScreenLogic.presetTiles(
            servers = listOf(server("rea", config = config)),
            reaInstalled = setOf("rea"),
            reaFingerprints = mapOf("rea" to stored),
        ).first { it.spec.id == "rea_engine" }

        assertEquals(ReaPresetTileState.USER_EDITED, tile.reaState)
    }

    @Test
    fun reaManagedServerIsLockedButStillHasASwitch() {
        val row = McpScreenLogic.rowFor(server("rea"), emptySet())

        assertFalse(row.canEdit)
        assertFalse(row.canDelete)
        assertTrue(row.reaManaged)
        assertFalse(row.dbManaged)
        assertEquals(McpStatus.NOT_STARTED, row.status)
    }

    @Test
    fun otherManagedServersKeepEditAndDelete() {
        val row = McpScreenLogic.rowFor(server("weather"), emptySet())

        assertTrue(row.canEdit)
        assertTrue(row.canDelete)
        assertFalse(row.reaManaged)
    }

    private fun localConfig(
        name: String,
        command: List<String>,
        environment: Map<String, String>,
    ) = buildJsonObject {
        put("name", name)
        put("type", "local")
        putJsonArray("command") { command.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
        put(
            "environment",
            buildJsonObject { environment.forEach { (key, value) -> put(key, value) } },
        )
    }

    // 3. Dialog state and validation

    @Test
    fun blankNameDisablesSave() {
        assertFalse(McpDialogState(McpDraft(name = "", remote = true, url = "https://example.com/mcp")).canSave)
    }

    @Test
    fun invalidNameDisablesSave() {
        assertFalse(McpDialogState(McpDraft(name = "bad name!", remote = true, url = "https://example.com/mcp")).canSave)
    }

    @Test
    fun ftpUrlDisablesSave() {
        assertFalse(McpDialogState(McpDraft(name = "weather", remote = true, url = "ftp://example.com")).canSave)
    }

    @Test
    fun validRemoteEnablesSave() {
        assertTrue(McpDialogState(McpDraft(name = "weather", remote = true, url = "https://example.com/mcp")).canSave)
    }

    @Test
    fun blankCommandDisablesSave() {
        assertFalse(McpDialogState(McpDraft(name = "files", remote = false, command = "  ")).canSave)
    }

    @Test
    fun validLocalEnablesSave() {
        assertTrue(
            McpDialogState(
                McpDraft(name = "files", remote = false, command = "npx -y server-filesystem"),
            ).canSave,
        )
    }

    @Test
    fun editingLocksTheName() {
        val dialog = McpScreenLogic.dialogForEdit(
            server(
                "weather",
                config = buildJsonObject {
                    put("type", "remote")
                    put("url", "https://example.com/mcp")
                },
            ),
        )

        assertTrue(dialog!!.editing)
        assertTrue(dialog.nameLocked)
    }

    @Test
    fun dialogForAddIsNotEditing() {
        val dialog = McpScreenLogic.dialogForAdd()

        assertFalse(dialog.editing)
        assertFalse(dialog.nameLocked)
        assertTrue(dialog.draft.isNew)
    }

    @Test
    fun presetDialogPrefillsStitch() {
        val spec = McpPresets.all().first { it.id == "stitch" }
        val dialog = McpScreenLogic.dialogForPreset(spec)

        assertEquals("stitch", dialog!!.draft.name)
        assertEquals("https://stitch.googleapis.com/mcp", dialog.draft.url)
        assertTrue(dialog.draft.remote)
    }

    @Test
    fun switchingTransportKeepsBothModesTypedText() {
        val dialog = McpDialogState(
            McpDraft(
                name = "weather",
                remote = true,
                url = "https://example.com/mcp",
                headers = "Authorization: Bearer x",
                command = "npx -y thing",
                env = "API_KEY=value",
            ),
        )

        val local = McpScreenLogic.withTransport(dialog, remote = false)

        assertFalse(local.draft.remote)
        assertEquals("npx -y thing", local.draft.command)
        assertEquals("API_KEY=value", local.draft.env)
        assertEquals("https://example.com/mcp", local.draft.url)
        assertEquals("Authorization: Bearer x", local.draft.headers)
    }

    @Test
    fun invalidNameIsFlaggedOnlyWhenNonEmpty() {
        assertFalse(McpDialogState(McpDraft(name = "")).nameInvalid)
        assertTrue(McpDialogState(McpDraft(name = "bad name!")).nameInvalid)
    }

    // 4. Status tone and targets

    @Test
    fun statusToneMatchesStatusFamily() {
        assertEquals(McpStatusTone.ACCENT, McpScreenLogic.toneOf(McpStatus.CONNECTED))
        assertEquals(McpStatusTone.ERROR, McpScreenLogic.toneOf(McpStatus.FAILED))
        assertEquals(McpStatusTone.WARNING, McpScreenLogic.toneOf(McpStatus.NEEDS_AUTH))
        assertEquals(McpStatusTone.WARNING, McpScreenLogic.toneOf(McpStatus.PENDING))
        assertEquals(McpStatusTone.MUTED, McpScreenLogic.toneOf(McpStatus.DISABLED))
        assertEquals(McpStatusTone.MUTED, McpScreenLogic.toneOf(McpStatus.NOT_STARTED))
        assertEquals(McpStatusTone.MUTED, McpScreenLogic.toneOf(McpStatus.OTHER))
    }

    @Test
    fun targetOfReadsUrlForRemoteAndCommandForLocal() {
        val remote = buildJsonObject {
            put("type", "remote")
            put("url", "https://example.com/mcp")
        }
        val local = buildJsonObject {
            put("type", "local")
            putJsonArray("command") {
                add(kotlinx.serialization.json.JsonPrimitive("npx"))
                add(kotlinx.serialization.json.JsonPrimitive("-y"))
                add(kotlinx.serialization.json.JsonPrimitive("server"))
            }
        }

        assertEquals("https://example.com/mcp", McpScreenLogic.targetOf(remote))
        assertEquals("npx -y server", McpScreenLogic.targetOf(local))
        assertEquals("", McpScreenLogic.targetOf(null))
    }

    // 5. Secret redaction

    @Test
    fun sanitizeFailureHidesHeaderAndEnvironmentSecrets() {
        val draft = McpDraft(
            name = "weather",
            headers = "Authorization: secret-token",
            env = "API_KEY=secret-env",
        )

        val redacted = McpScreenLogic.sanitizeFailure(
            "write failed for secret-token and secret-env",
            draft,
        )

        assertFalse(redacted.contains("secret-token"))
        assertFalse(redacted.contains("secret-env"))
        assertTrue(redacted.contains("***"))
    }

    @Test
    fun sanitizeFailureWithoutDraftKeepsMessage() {
        assertEquals("bad config", McpScreenLogic.sanitizeFailure("bad config", null))
    }

    @Test
    fun sanitizeFailureFallsBackWhenBlank() {
        assertEquals("Unknown error", McpScreenLogic.sanitizeFailure("   ", null))
    }
}
