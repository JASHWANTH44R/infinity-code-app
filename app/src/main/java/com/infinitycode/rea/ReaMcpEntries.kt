package com.infinitycode.rea

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Pure reconciliation decisions for the two managed MCP entries. */

data class ReaMcpDesiredEntry(
    val name: String,
    val command: List<String>,
    val environment: Map<String, String>,
    val enabled: Boolean,
)

data class ReaMcpExistingEntry(
    val name: String,
    val managedByUs: Boolean,
    val enabled: Boolean,
    val fingerprint: String,
    /** Fingerprint we wrote last time; a mismatch means the user edited the entry. */
    val managedFingerprint: String,
)

enum class McpReconcileAction {
    ADD,
    UPDATE,
    NOOP,
    KEEP_DISABLED,
    LEAVE_USER_EDITED,
}

data class McpReconcileDecision(
    val name: String,
    val action: McpReconcileAction,
    /** Whether the entry should end up enabled. */
    val enabled: Boolean,
)

object ReaMcpReconciler {
    const val NAME_REA = "rea"
    const val NAME_CRAFT = "craft-anything"

    fun fingerprint(command: List<String>, environment: Map<String, String>): String =
        command.joinToString("\u0000") + "\u0001" +
            environment.toSortedMap().entries.joinToString("\u0000") { "${it.key}=${it.value}" }

    /** Reads the command/environment of a stored config entry into the same fingerprint. */
    fun fingerprintOfConfig(config: JsonObject?): String {
        if (config == null) return ""
        val command = (config["command"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            .orEmpty()
        val environment = (config["environment"] as? JsonObject)
            ?.mapNotNull { (key, value) -> (value as? JsonPrimitive)?.contentOrNull?.let { key to it } }
            ?.toMap()
            .orEmpty()
        return fingerprint(command, environment)
    }

    fun desired(
        reaInstalled: Boolean,
        craftInstalled: Boolean,
        reaEnvironment: Map<String, String> = emptyMap(),
        craftArguments: List<String> = emptyList(),
    ): List<ReaMcpDesiredEntry> = listOf(
        ReaMcpDesiredEntry(
            name = NAME_REA,
            command = ReaPinned.reaMcpCommand,
            environment = reaEnvironment,
            enabled = reaInstalled,
        ),
        ReaMcpDesiredEntry(
            name = NAME_CRAFT,
            command = ReaPinned.craftMcpCommand + craftArguments,
            environment = emptyMap(),
            enabled = craftInstalled,
        ),
    )

    fun decide(existing: ReaMcpExistingEntry?, desired: ReaMcpDesiredEntry): McpReconcileDecision {
        val desiredFingerprint = fingerprint(desired.command, desired.environment)
        if (existing == null) {
            return McpReconcileDecision(desired.name, McpReconcileAction.ADD, desired.enabled)
        }
        if (!existing.managedByUs) {
            return McpReconcileDecision(desired.name, McpReconcileAction.LEAVE_USER_EDITED, existing.enabled)
        }
        if (existing.fingerprint != existing.managedFingerprint) {
            // The user edited a managed entry; never overwrite it.
            return McpReconcileDecision(desired.name, McpReconcileAction.LEAVE_USER_EDITED, existing.enabled)
        }
        if (desiredFingerprint == existing.fingerprint) {
            // Uninstalling the engine disables an entry we still own; a user-disabled entry stays off.
            if (!desired.enabled && existing.enabled) {
                return McpReconcileDecision(desired.name, McpReconcileAction.UPDATE, false)
            }
            // Never re-enable an entry the user turned off.
            if (existing.enabled || !desired.enabled) {
                return McpReconcileDecision(desired.name, McpReconcileAction.NOOP, existing.enabled)
            }
            return McpReconcileDecision(desired.name, McpReconcileAction.KEEP_DISABLED, false)
        }
        // Config changed underneath us: update it, but keep the user's on/off choice.
        return McpReconcileDecision(
            desired.name,
            McpReconcileAction.UPDATE,
            enabled = desired.enabled && existing.enabled,
        )
    }

    fun reconcile(
        existing: List<ReaMcpExistingEntry>,
        desired: List<ReaMcpDesiredEntry>,
    ): List<McpReconcileDecision> {
        val byName = existing.associateBy { it.name }
        return desired.map { decide(byName[it.name], it) }
    }
}