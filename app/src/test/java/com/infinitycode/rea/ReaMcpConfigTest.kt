package com.infinitycode.rea

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaMcpConfigTest {

    private val env = mapOf("REA_MCP_OUTPUT_SCHEMA_PROFILE" to "off")

    private fun fingerprintOf(command: List<String>, environment: Map<String, String>) =
        ReaMcpReconciler.fingerprint(command, environment)

    @Test
    fun bothEntriesAreAddedOnceAndDisabledUntilInstalled() {
        val desired = ReaMcpReconciler.desired(reaInstalled = false, craftInstalled = false, reaEnvironment = env)
        assertEquals(listOf("rea", "craft-anything"), desired.map { it.name })
        assertTrue(desired.none { it.enabled })
        assertEquals(
            listOf("rea", "craft-anything"),
            desired.map { ReaMcpReconciler.decide(null, it).name },
        )
        assertTrue(desired.all { ReaMcpReconciler.decide(null, it).enabled.not() })

        val added = desired.map {
            val print = fingerprintOf(it.command, it.environment)
            ReaMcpExistingEntry(it.name, managedByUs = true, enabled = it.enabled, fingerprint = print, managedFingerprint = print)
        }
        val again = ReaMcpReconciler.reconcile(
            added,
            ReaMcpReconciler.desired(false, false, env),
        )
        // No duplicates and nothing re-enabled.
        assertTrue(again.all { it.action == McpReconcileAction.NOOP })
        assertTrue(again.none { it.enabled })
    }

    @Test
    fun installedEngineEnablesTheEntryOnce() {
        val installed = ReaMcpReconciler.desired(true, true, env)
        val decisions = ReaMcpReconciler.reconcile(emptyList(), installed)
        assertTrue(decisions.all { it.action == McpReconcileAction.ADD && it.enabled })
    }

    @Test
    fun userDisabledEntryIsNeverReEnabled() {
        val desired = ReaMcpReconciler.desired(true, true, env).first { it.name == "rea" }
        val print = fingerprintOf(desired.command, desired.environment)
        val existing = ReaMcpExistingEntry(
            name = "rea",
            managedByUs = true,
            enabled = false,
            fingerprint = print,
            managedFingerprint = print,
        )
        val decision = ReaMcpReconciler.decide(existing, desired)
        assertEquals(McpReconcileAction.KEEP_DISABLED, decision.action)
        assertFalse(decision.enabled)
    }

    @Test
    fun uninstallingAnEnabledEntryDisablesIt() {
        val desired = ReaMcpReconciler.desired(false, false, env).first { it.name == "rea" }
        val print = fingerprintOf(desired.command, desired.environment)
        val existing = ReaMcpExistingEntry(
            name = "rea",
            managedByUs = true,
            enabled = true,
            fingerprint = print,
            managedFingerprint = print,
        )
        val decision = ReaMcpReconciler.decide(existing, desired)
        assertEquals(McpReconcileAction.UPDATE, decision.action)
        assertFalse(decision.enabled)
    }

    @Test
    fun userEditedManagedEntryIsNotOverwritten() {
        val desired = ReaMcpDesiredEntry("rea", listOf("custom", "mcp"), emptyMap(), enabled = true)
        val existing = ReaMcpExistingEntry(
            name = "rea",
            managedByUs = true,
            enabled = true,
            fingerprint = "user-edit",
            managedFingerprint = "ours",
        )
        assertEquals(McpReconcileAction.LEAVE_USER_EDITED, ReaMcpReconciler.decide(existing, desired).action)

        val unmanaged = existing.copy(managedByUs = false)
        assertEquals(McpReconcileAction.LEAVE_USER_EDITED, ReaMcpReconciler.decide(unmanaged, desired).action)
    }

    @Test
    fun environmentChangeUpdatesButKeepsUserChoice() {
        val oldDesired = ReaMcpReconciler.desired(true, false, mapOf("REA_MCP_OUTPUT_SCHEMA_PROFILE" to "off"))
            .first { it.name == "rea" }
        val oldPrint = fingerprintOf(oldDesired.command, oldDesired.environment)
        val enabledExisting = ReaMcpExistingEntry("rea", true, true, oldPrint, oldPrint)
        val disabledExisting = enabledExisting.copy(enabled = false)

        val newDesired = ReaMcpReconciler.desired(true, false, mapOf("REA_MCP_OUTPUT_SCHEMA_PROFILE" to "compact"))
            .first { it.name == "rea" }

        val updatedOn = ReaMcpReconciler.decide(enabledExisting, newDesired)
        assertEquals(McpReconcileAction.UPDATE, updatedOn.action)
        assertTrue(updatedOn.enabled)

        val updatedOff = ReaMcpReconciler.decide(disabledExisting, newDesired)
        assertEquals(McpReconcileAction.UPDATE, updatedOff.action)
        assertFalse(updatedOff.enabled)
    }
}