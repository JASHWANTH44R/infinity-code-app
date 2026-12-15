package com.infinitycode.rea

/** Pure decisions for the REA page. Compose only renders these values. */

enum class ReaRowState { INSTALLED, AVAILABLE, UNAVAILABLE }

data class ReaComponentRow(
    val id: String,
    val label: String,
    val description: String,
    val sizeLabel: String,
    val state: ReaRowState,
    val required: Boolean,
    val checked: Boolean,
    val installEnabled: Boolean,
    val reinstallEnabled: Boolean,
    val dependencyHint: String?,
)

enum class ReaGateReason {
    NONE, UNSUPPORTED_ARCH, NOT_ACKNOWLEDGED, RUNNING, UNSUPPORTED_BASE, NOTHING_SELECTED, NO_SPACE,
}

data class ReaInstallGate(
    val allowed: Boolean,
    val reason: ReaGateReason,
    val requiredBytes: Long,
    val freeBytes: Long,
)

data class ReaFamilyChip(val id: String, val selected: Boolean, val changesThings: Boolean)

data class ReaSkillStatusRow(
    val id: String,
    val engineInstalled: Boolean,
    val installed: Boolean,
)

enum class ReaUninstallTarget { REA, CRAFT, ALL }

object ReaScreenLogic {
    const val MAX_LOG_LINES = 600

    fun sizeLabel(bytes: Long): String = "${bytes / 1024 / 1024} MB"

    fun componentRows(
        installed: Set<String>,
        selected: Set<String>,
        distro: ReaDistro,
        archSupported: Boolean = true,
    ): List<ReaComponentRow> = ReaCatalog.components.map { component ->
        val state = when {
            component.id in installed -> ReaRowState.INSTALLED
            !archSupported || distro !in component.supportedDistros -> ReaRowState.UNAVAILABLE
            else -> ReaRowState.AVAILABLE
        }
        val missingDeps = component.dependsOn
            .filter { it !in installed }
            .mapNotNull { ReaCatalog.byId(it)?.label }
        ReaComponentRow(
            id = component.id,
            label = component.label,
            description = component.description,
            sizeLabel = sizeLabel(component.sizeBytes),
            state = state,
            required = component.required,
            checked = component.id in selected,
            installEnabled = state == ReaRowState.AVAILABLE,
            reinstallEnabled = state == ReaRowState.INSTALLED,
            dependencyHint = if (missingDeps.isEmpty()) null else missingDeps.joinToString(", "),
        )
    }

    fun gate(
        acknowledged: Boolean,
        running: Boolean,
        selected: Set<String>,
        installed: Set<String>,
        distro: ReaDistro,
        freeBytes: Long,
        archSupported: Boolean = true,
    ): ReaInstallGate {
        val plan = ReaInstallPlanner.plan(selected, installed, distro)
        val required = (plan.totalDownloadBytes * ReaInstallPlanner.DISK_HEADROOM_RATIO).toLong()
        val reason = when {
            !archSupported -> ReaGateReason.UNSUPPORTED_ARCH
            !acknowledged -> ReaGateReason.NOT_ACKNOWLEDGED
            running -> ReaGateReason.RUNNING
            plan.unsupportedForDistro.isNotEmpty() -> ReaGateReason.UNSUPPORTED_BASE
            plan.totalDownloadBytes <= 0L -> ReaGateReason.NOTHING_SELECTED
            freeBytes < required -> ReaGateReason.NO_SPACE
            else -> ReaGateReason.NONE
        }
        return ReaInstallGate(
            allowed = reason == ReaGateReason.NONE,
            reason = reason,
            requiredBytes = required,
            freeBytes = freeBytes,
        )
    }

    fun planLines(selected: Set<String>, installed: Set<String>, distro: ReaDistro): List<String> {
        val plan = ReaInstallPlanner.plan(selected, installed, distro)
        if (plan.steps.isEmpty()) return emptyList()
        return plan.steps.map { "${it.label} (${sizeLabel(it.sizeBytes)})" } +
            "Total download: ${sizeLabel(plan.totalDownloadBytes)}"
    }

    fun familyChips(selection: ReaFamilySelection): List<ReaFamilyChip> =
        ReaPinned.reaToolFamilies.map { family ->
            ReaFamilyChip(
                id = family,
                selected = selection.families.isEmpty() || family in selection.families,
                changesThings = family in ReaPinned.reaChangingFamilies,
            )
        }

    /** Families that turn on a "changes things" tool relative to the current selection. */
    fun warningFamilies(current: ReaFamilySelection, proposed: ReaFamilySelection): List<String> =
        ReaPinned.reaToolFamilies.filter {
            it in ReaPinned.reaChangingFamilies &&
                (proposed.families.isEmpty() || it in proposed.families) &&
                !(current.families.isEmpty() || it in current.families)
        }

    fun tokenEstimateText(selection: ReaFamilySelection, mode: ReaMode): String {
        val tokens = ReaFamilyRules.estimateContextTokens(selection, mode)
        val modeLabel = if (mode == ReaMode.ON_DEMAND) "On demand" else "Direct"
        return "~$tokens tokens · $modeLabel · schemas ${selection.outputSchemaProfile}"
    }

    data class ReaStatusData(
    val reaInstalled: Boolean,
    val craftInstalled: Boolean,
    val distro: ReaDistro,
    val running: Boolean,
    val freeBytes: Long,
)

fun statusData(persistedDistroId: String, reaInstalled: Boolean, craftInstalled: Boolean, running: Boolean, freeBytes: Long) =
    ReaStatusData(reaInstalled, craftInstalled, distroOf(persistedDistroId), running, freeBytes)

fun statusParts(
        reaInstalled: Boolean,
        craftInstalled: Boolean,
        distro: ReaDistro,
        running: Boolean,
        freeBytes: Long,
    ): List<String> = listOf(
        if (reaInstalled) "REA ${ReaPinned.reaAgents.version}" else "REA not installed",
        if (craftInstalled) "Craft Anything ${ReaPinned.craftAnything.version}" else "Craft Anything not installed",
        "Free: ${sizeLabel(freeBytes)}",
        "Linux base: ${if (distro == ReaDistro.ALPINE) "Alpine" else "Ubuntu"}",
        if (running) "Task running" else "Task idle",
    )

    fun alpineCardVisible(distro: ReaDistro): Boolean = distro == ReaDistro.ALPINE

    fun distroOf(id: String): ReaDistro =
        if (id.contains("alpine", ignoreCase = true)) ReaDistro.ALPINE else ReaDistro.UBUNTU

    fun freedBytes(target: ReaUninstallTarget, installed: Set<String>): Long {
        val ids = when (target) {
            ReaUninstallTarget.REA -> setOf("rea", "node")
            ReaUninstallTarget.CRAFT -> setOf("craft")
            ReaUninstallTarget.ALL -> setOf("rea", "node", "craft")
        }
        return ReaOrchestrator.uninstallPlan(ids, installed).freedBytes
    }

    fun appendLog(existing: List<String>, line: String, max: Int = MAX_LOG_LINES): List<String> =
        (existing + line).takeLast(max)

    /** Display key for an MCP preset; the local "rea" preset is shown as "Analysis tools". */
    fun presetDisplayNameKey(id: String): String = if (id == "rea") "analysis_tools" else id

    /** Skills the REA page can install and whether their engine is present. */
    fun skillStatusRows(
        installedEngines: Set<String>,
        installedSkills: Set<String>,
    ): List<ReaSkillStatusRow> = listOf(
        ReaSkillStatusRow(
            id = ReaBundledSkills.REA_ID,
            engineInstalled = "rea" in installedEngines,
            installed = ReaBundledSkills.REA_ID in installedSkills,
        ),
        ReaSkillStatusRow(
            id = ReaBundledSkills.CRAFT_ID,
            engineInstalled = "craft" in installedEngines,
            installed = ReaBundledSkills.CRAFT_ID in installedSkills,
        ),
    )

    fun skillsInstallable(installedEngines: Set<String>): Boolean =
        "rea" in installedEngines || "craft" in installedEngines

    fun uninstallConfirmation(target: ReaUninstallTarget, freedBytes: Long): List<String> {
        val folders = when (target) {
            ReaUninstallTarget.REA -> listOf(ReaPaths.REA_DIR, ReaPaths.NODE_DIR, ReaPaths.REA_WRAPPER)
            ReaUninstallTarget.CRAFT -> listOf(ReaPaths.CRAFT_DIR, ReaPaths.CRAFT_BIN)
            ReaUninstallTarget.ALL -> ReaCommands.uninstallPaths()
        }
        return listOf(
            "Deletes: ${folders.joinToString(", ")}",
            "Frees about ${sizeLabel(freedBytes)}.",
            "The analysis tools (${ReaPaths.ANALYSIS_DIR}) are NOT removed.",
        )
    }
}