package com.infinitycode.engine

import android.content.Context
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.data.ProviderRepository
import com.infinitycode.data.db.InfinityDatabase
import com.infinitycode.model.BundledOpenCodeAgents
import com.infinitycode.model.CustomAgentConfig
import com.infinitycode.model.PersistedInstallState
import com.infinitycode.rea.ReverseEngineerAgent
import com.infinitycode.rea.ReverseEngineerAvailability
import com.infinitycode.service.EnvironmentCoordinator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class ReverseEngineerAgentState(
    val status: BundledOpenCodeAgents.BundledAgentStatus,
    val availability: ReverseEngineerAvailability,
    val slug: String,
)

data class ReverseEngineerAgentResult(
    val status: BundledOpenCodeAgents.BundledAgentStatus,
    val decision: BundledOpenCodeAgents.BundledAgentDecision,
    val message: String,
)

/**
 * Creates the bundled Reverse Engineer agent and syncs it into OpenCode.
 *
 * The person's own edits always win: an agent whose content differs from the bundled default is
 * left untouched unless [create] is called with `reset = true` (the explicit "Reset to default"
 * action). The same manager backs the REA page and the OpenCode Manager row.
 */
class ReverseEngineerAgentManager(context: Context) {

    private val appContext = context.applicationContext
    private val prefsRepo = InstallPreferencesRepository(appContext)
    private val proot = ProotRunner(appContext)
    private val client = OpenCodeClient()
    private val providers = ProviderRepository(InfinityDatabase.getInstance(appContext).providerDao())

    fun state(prefs: PersistedInstallState): ReverseEngineerAgentState {
        val existing = prefs.customAgents.firstOrNull { it.id == BundledOpenCodeAgents.REVERSE_ENGINEER_ID }
        return ReverseEngineerAgentState(
            status = BundledOpenCodeAgents.reverseEngineerStatus(existing),
            availability = ReverseEngineerAgent.availability(
                reaInstalled = "rea" in prefs.reaInstalledComponents,
                craftInstalled = "craft" in prefs.reaInstalledComponents,
            ),
            slug = existing?.slug ?: ReverseEngineerAgent.SLUG,
        )
    }

    suspend fun create(reset: Boolean = false): Result<ReverseEngineerAgentResult> = withContext(Dispatchers.IO) {
        runCatching {
            val prefs = prefsRepo.getSnapshot()
            val state = state(prefs)
            if (!state.availability.ready) {
                return@runCatching ReverseEngineerAgentResult(
                    status = state.status,
                    decision = BundledOpenCodeAgents.BundledAgentDecision.NOOP,
                    message = "Install REA or Craft Anything on the REA page before creating this agent.",
                )
            }

            val existing = prefs.customAgents.firstOrNull { it.id == BundledOpenCodeAgents.REVERSE_ENGINEER_ID }
            when (BundledOpenCodeAgents.decideReverseEngineer(existing, reset)) {
                BundledOpenCodeAgents.BundledAgentDecision.NOOP -> return@runCatching ReverseEngineerAgentResult(
                    status = state.status,
                    decision = BundledOpenCodeAgents.BundledAgentDecision.NOOP,
                    message = "The Reverse Engineer agent is already up to date.",
                )
                BundledOpenCodeAgents.BundledAgentDecision.REFUSE_USER_EDITED -> return@runCatching ReverseEngineerAgentResult(
                    status = state.status,
                    decision = BundledOpenCodeAgents.BundledAgentDecision.REFUSE_USER_EDITED,
                    message = "Your edited Reverse Engineer agent was left unchanged. Use Reset to default to replace it.",
                )
                BundledOpenCodeAgents.BundledAgentDecision.CREATE -> Unit
            }

            val bundled = BundledOpenCodeAgents.reverseEngineerAgent()
            val toSave = if (existing == null) bundled else bundled.copy(id = existing.id)
            val updated = prefsRepo.saveCustomAgent(toSave)
            sync(prefs, updated)
            ReverseEngineerAgentResult(
                status = BundledOpenCodeAgents.reverseEngineerStatus(
                    updated.firstOrNull { it.id == BundledOpenCodeAgents.REVERSE_ENGINEER_ID },
                ),
                decision = BundledOpenCodeAgents.BundledAgentDecision.CREATE,
                message = if (existing == null) {
                    "Reverse Engineer agent created and synced to OpenCode."
                } else {
                    "Reverse Engineer agent reset to the bundled default."
                },
            )
        }
    }

    private suspend fun sync(prefs: PersistedInstallState, agents: List<CustomAgentConfig>) {
        val rootfs = proot.rootfsDir(prefs.selectedDistro)
        if (!rootfs.exists()) return
        client.writeOpenCodeConfig(
            rootfsDir = rootfs,
            providers = providers.getAll(),
            customAgents = agents,
        ).getOrThrow()
        val health = EnvironmentCoordinator.sessionState.value.runtimeHealth
        if (health.isServerAlive) {
            val password = prefsRepo.ensureServerPassword()
            client.reloadConfig(port = health.port, password = password)
        }
    }
}
