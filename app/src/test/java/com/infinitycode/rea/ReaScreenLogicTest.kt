package com.infinitycode.rea

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaScreenLogicTest {

    private val free = 10L * 1024L * 1024L * 1024L

    @Test
    fun installGateBlocksUntilAcknowledgedRunningAndSpaceIsShort() {
        assertEquals(
            ReaGateReason.NOT_ACKNOWLEDGED,
            ReaScreenLogic.gate(false, false, setOf("rea"), emptySet(), ReaDistro.UBUNTU, free).reason,
        )
        assertEquals(
            ReaGateReason.RUNNING,
            ReaScreenLogic.gate(true, true, setOf("rea"), emptySet(), ReaDistro.UBUNTU, free).reason,
        )
        assertEquals(
            ReaGateReason.NOTHING_SELECTED,
            ReaScreenLogic.gate(true, false, emptySet(), emptySet(), ReaDistro.UBUNTU, free).reason,
        )
        val noSpace = ReaScreenLogic.gate(true, false, setOf("rea"), emptySet(), ReaDistro.UBUNTU, 1_000L)
        assertEquals(ReaGateReason.NO_SPACE, noSpace.reason)
        assertFalse(noSpace.allowed)
        val ok = ReaScreenLogic.gate(true, false, setOf("rea"), emptySet(), ReaDistro.UBUNTU, free)
        assertTrue(ok.allowed)
        assertTrue(ok.requiredBytes > 0)
    }

    @Test
    fun alpineHidesUnsupportedComponentsAndShowsTheCard() {
        val rows = ReaScreenLogic.componentRows(emptySet(), emptySet(), ReaDistro.ALPINE)
        val craft = rows.first { it.id == "craft" }
        assertEquals(ReaRowState.UNAVAILABLE, craft.state)
        assertFalse(craft.installEnabled)
        val node = rows.first { it.id == "node" }
        assertEquals(ReaRowState.UNAVAILABLE, node.state)
        assertTrue(ReaScreenLogic.alpineCardVisible(ReaDistro.ALPINE))
        assertFalse(ReaScreenLogic.alpineCardVisible(ReaDistro.UBUNTU))
    }

    @Test
    fun unsupportedArchMarksComponentsUnavailableAndBlocksInstall() {
        val rows = ReaScreenLogic.componentRows(
            installed = emptySet(),
            selected = setOf("rea"),
            distro = ReaDistro.UBUNTU,
            archSupported = false,
        )
        assertTrue(rows.all { it.state == ReaRowState.UNAVAILABLE })
        assertTrue(rows.none { it.installEnabled })

        val gate = ReaScreenLogic.gate(
            acknowledged = true,
            running = false,
            selected = setOf("rea"),
            installed = emptySet(),
            distro = ReaDistro.UBUNTU,
            freeBytes = free,
            archSupported = false,
        )
        assertEquals(ReaGateReason.UNSUPPORTED_ARCH, gate.reason)
        assertFalse(gate.allowed)

        // A component installed before an arch change must still be removable.
        val installedRows = ReaScreenLogic.componentRows(
            installed = setOf("rea"),
            selected = emptySet(),
            distro = ReaDistro.UBUNTU,
            archSupported = false,
        )
        assertEquals(ReaRowState.INSTALLED, installedRows.first { it.id == "rea" }.state)
    }

    @Test
    fun componentRowsReportStateRequiredAndDependencyHints() {
        val rows = ReaScreenLogic.componentRows(
            installed = setOf("base", "base-tools"),
            selected = setOf("node"),
            distro = ReaDistro.UBUNTU,
        )
        val base = rows.first { it.id == "base" }
        assertEquals(ReaRowState.INSTALLED, base.state)
        assertTrue(base.reinstallEnabled)
        assertTrue(base.required)
        val node = rows.first { it.id == "node" }
        assertEquals(ReaRowState.AVAILABLE, node.state)
        assertTrue(node.checked)
        assertTrue(node.required)
        assertEquals(null, node.dependencyHint) // deps already installed
        val optional = rows.first { it.id == "gdb" }
        assertFalse(optional.required)
        val rea = rows.first { it.id == "rea" }
        assertEquals("Node.js 24", rea.dependencyHint)
    }

    @Test
    fun onlyFridaAdbAndJebNeedTheChangesWarning() {
        val none = ReaFamilySelection(families = setOf("direct"))
        val proposed = ReaFamilySelection(families = setOf("direct", "frida", "adb", "jeb", "android"))
        assertEquals(listOf("frida", "jeb", "adb"), ReaScreenLogic.warningFamilies(none, proposed))
        assertEquals(emptyList<String>(), ReaScreenLogic.warningFamilies(proposed, proposed))
    }

    @Test
    fun familyChipsMarkSelectionAndChangingFamilies() {
        val chips = ReaScreenLogic.familyChips(ReaFamilySelection(families = setOf("native")))
        assertEquals(ReaPinned.reaToolFamilies.size, chips.size)
        assertTrue(chips.first { it.id == "native" }.selected)
        assertFalse(chips.first { it.id == "android" }.selected)
        assertTrue(chips.first { it.id == "adb" }.changesThings)
    }

    @Test
    fun tokenEstimateTextChangesWithSelectionAndProfile() {
        val small = ReaScreenLogic.tokenEstimateText(ReaFamilySelection(families = setOf("direct")), ReaMode.DIRECT)
        val all = ReaScreenLogic.tokenEstimateText(ReaFamilySelection(families = emptySet()), ReaMode.DIRECT)
        assertTrue(small != all)
        assertTrue(small.contains("Direct"))
        val compact = ReaScreenLogic.tokenEstimateText(
            ReaFamilySelection(families = emptySet(), outputSchemaProfile = "compact"),
            ReaMode.DIRECT,
        )
        assertTrue(compact.contains("compact"))
    }

    @Test
    fun confirmationLinesListPlannedDownloadsAndTotal() {
        val lines = ReaScreenLogic.planLines(setOf("craft"), emptySet(), ReaDistro.UBUNTU)
        assertEquals(2, lines.size)
        assertTrue(lines[0].startsWith("Craft Anything"))
        assertTrue(lines[1].startsWith("Total download:"))
        assertTrue(ReaScreenLogic.planLines(setOf("craft"), emptySet(), ReaDistro.ALPINE).isEmpty())
    }

    @Test
    fun uninstallConfirmationNamesFoldersAndKeepsAnalysisTools() {
        val rea = ReaScreenLogic.uninstallConfirmation(ReaUninstallTarget.REA, 200L * 1024L * 1024L)
        assertTrue(rea.any { it.contains(ReaPaths.REA_DIR) })
        assertTrue(rea.any { it.contains("Frees about 200 MB") })
        assertTrue(rea.any { it.contains("NOT removed") && it.contains(ReaPaths.ANALYSIS_DIR) })
        val all = ReaScreenLogic.uninstallConfirmation(ReaUninstallTarget.ALL, 0L)
        assertTrue(all.any { it.contains(ReaPaths.CRAFT_DIR) })
    }

    @Test
    fun logKeepsOnlyTheLastSixHundredLines() {
        var log = emptyList<String>()
        repeat(700) { log = ReaScreenLogic.appendLog(log, "line $it") }
        assertEquals(600, log.size)
        assertEquals("line 100", log.first())
        assertEquals("line 699", log.last())
    }

    @Test
    fun presetDisplayNameKeyRenamesOnlyTheLocalReaPreset() {
        assertEquals("analysis_tools", ReaScreenLogic.presetDisplayNameKey("rea"))
        assertEquals("browser", ReaScreenLogic.presetDisplayNameKey("browser"))
        assertEquals("custom", ReaScreenLogic.presetDisplayNameKey("custom"))
    }

    @Test
    fun skillStatusRowsTrackEnginesAndInstalledSkills() {
        val rows = ReaScreenLogic.skillStatusRows(
            installedEngines = setOf("rea"),
            installedSkills = setOf(ReaBundledSkills.REA_ID),
        )
        val rea = rows.first { it.id == ReaBundledSkills.REA_ID }
        val craft = rows.first { it.id == ReaBundledSkills.CRAFT_ID }
        assertTrue(rea.engineInstalled)
        assertTrue(rea.installed)
        assertFalse(craft.engineInstalled)
        assertFalse(craft.installed)
        assertTrue(ReaScreenLogic.skillsInstallable(setOf("craft")))
        assertFalse(ReaScreenLogic.skillsInstallable(emptySet()))
    }

    @Test
    fun statusPartsShowVersionsBaseAndRunningState() {
        val parts = ReaScreenLogic.statusParts(true, false, ReaDistro.UBUNTU, true, free)
        assertTrue(parts.contains("REA ${ReaPinned.reaAgents.version}"))
        assertTrue(parts.contains("Craft Anything not installed"))
        assertTrue(parts.contains("Linux base: Ubuntu"))
        assertTrue(parts.contains("Task running"))
    }
}