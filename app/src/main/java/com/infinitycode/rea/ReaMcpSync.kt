package com.infinitycode.rea

import com.infinitycode.mcp.McpDraft
import com.infinitycode.mcp.McpServer
import com.infinitycode.mcp.McpStatus
import com.infinitycode.mcp.OpenCodeMcpRepository

/** One entry that was actually added, updated or disabled. */
data class ReaMcpChange(
    val name: String,
    val action: McpReconcileAction,
    val enabled: Boolean,
)

/**
 * Outcome of one reconciliation pass. [fingerprints] is what should be stored for the next pass;
 * a name in [userEdited] was left untouched because the user owns or edited it.
 */
data class ReaMcpSyncOutcome(
    val changes: List<ReaMcpChange> = emptyList(),
    val fingerprints: Map<String, String> = emptyMap(),
    val userEdited: List<String> = emptyList(),
)

/**
 * Applies [ReaMcpReconciler.decide] to the real OpenCode config. Kept free of Android imports so
 * the whole flow can run against a temporary config file in JVM tests.
 *
 * Rules:
 * - a missing entry is only added while its engine is installed;
 * - an existing entry is never re-enabled after the user turned it off;
 * - user-owned and user-edited entries are never overwritten;
 * - uninstalling the engine disables the entry but keeps its configuration.
 */
object ReaMcpSync {

    fun reconcile(
        repository: OpenCodeMcpRepository,
        desired: List<ReaMcpDesiredEntry>,
        storedFingerprints: Map<String, String>,
    ): Result<ReaMcpSyncOutcome> = runCatching {
        val servers = repository.listServers().getOrThrow()
        reconcile(repository, servers, desired, storedFingerprints).getOrThrow()
    }

    fun reconcile(
        repository: OpenCodeMcpRepository,
        servers: List<McpServer>,
        desired: List<ReaMcpDesiredEntry>,
        storedFingerprints: Map<String, String>,
    ): Result<ReaMcpSyncOutcome> = runCatching {
        val byName = servers.associateBy { it.name }
        val fingerprints = storedFingerprints.toMutableMap()
        val changes = mutableListOf<ReaMcpChange>()
        val userEdited = mutableListOf<String>()

        desired.forEach { entry ->
            val server = byName[entry.name]
            val desiredFingerprint = ReaMcpReconciler.fingerprint(entry.command, entry.environment)
            val currentFingerprint = server?.let { ReaMcpReconciler.fingerprintOfConfig(it.config) }.orEmpty()
            val stored = storedFingerprints[entry.name]
            val managedFingerprint = when {
                server == null || !server.saved -> ""
                !stored.isNullOrBlank() -> stored
                // Entries written before fingerprints were stored are recognised when identical.
                currentFingerprint == desiredFingerprint -> currentFingerprint
                else -> ""
            }

            val existing = server?.let {
                ReaMcpExistingEntry(
                    name = it.name,
                    managedByUs = it.saved,
                    enabled = it.status != McpStatus.DISABLED,
                    fingerprint = currentFingerprint,
                    managedFingerprint = managedFingerprint,
                )
            }
            val decision = ReaMcpReconciler.decide(existing, entry)

            when {
                // Never add a disabled placeholder for an engine that is not installed.
                existing == null && !entry.enabled -> Unit
                decision.action == McpReconcileAction.ADD -> {
                    repository.upsert(draftOf(entry)).getOrThrow()
                    fingerprints[entry.name] = desiredFingerprint
                    changes += ReaMcpChange(entry.name, decision.action, entry.enabled)
                }
                decision.action == McpReconcileAction.UPDATE -> {
                    if (decision.enabled) {
                        repository.upsert(draftOf(entry)).getOrThrow()
                    } else {
                        repository.setEnabled(entry.name, false).getOrThrow()
                    }
                    fingerprints[entry.name] = desiredFingerprint
                    changes += ReaMcpChange(entry.name, decision.action, decision.enabled)
                }
                decision.action == McpReconcileAction.LEAVE_USER_EDITED -> {
                    if (entry.name !in userEdited) userEdited += entry.name
                }
                // NOOP / KEEP_DISABLED: keep the stored fingerprint current for legacy entries.
                existing != null && existing.managedByUs -> {
                    fingerprints[entry.name] = desiredFingerprint
                }
            }
        }

        ReaMcpSyncOutcome(
            changes = changes,
            fingerprints = fingerprints,
            userEdited = userEdited,
        )
    }

    private fun draftOf(entry: ReaMcpDesiredEntry): McpDraft = McpDraft(
        name = entry.name,
        remote = false,
        command = entry.command.joinToString(" "),
        env = entry.environment.entries.joinToString("\n") { "${it.key}=${it.value}" },
        isNew = true,
    )
}
