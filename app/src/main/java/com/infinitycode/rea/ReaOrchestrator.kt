package com.infinitycode.rea

/** Testable install/remove orchestration with a small port the Android layer implements. */

sealed class ReaStepResult {
    object Success : ReaStepResult()
    data class Failure(val message: String) : ReaStepResult()
    object Canceled : ReaStepResult()
    object HashMismatch : ReaStepResult()
}

data class ReaRunResult(
    val ok: Boolean,
    val canceled: Boolean,
    val failedComponent: String?,
    val message: String,
    val installedNow: List<String>,
)

data class ReaUninstallPlan(
    val componentIds: List<String>,
    val freedBytes: Long,
    val summary: String,
)

interface ReaInstallPort {
    fun installedComponents(): Set<String>
    fun freeSpaceBytes(distro: ReaDistro): Long
    fun install(component: ReaComponent, distro: ReaDistro, log: (String) -> Unit): ReaStepResult
}

object ReaOrchestrator {
    /**
     * Installs the selected components in dependency order, one task at a time.
     * Refuses before starting when free space is insufficient or a component is unsupported.
     */
    fun run(
        selectedIds: Set<String>,
        distro: ReaDistro,
        port: ReaInstallPort,
        wakeLock: ReaWakeLock,
        isCanceled: () -> Boolean = { false },
        log: (String) -> Unit = {},
    ): ReaRunResult {
        val installed = port.installedComponents()
        val plan = ReaInstallPlanner.plan(selectedIds, installed, distro)
        val installedNow = mutableListOf<String>()

        if (plan.unsupportedForDistro.isNotEmpty()) {
            val names = plan.unsupportedForDistro.mapNotNull { ReaCatalog.byId(it)?.label }
            return ReaRunResult(
                ok = false,
                canceled = false,
                failedComponent = null,
                message = "Not available on this Linux distribution: ${names.joinToString(", ")}.",
                installedNow = emptyList(),
            )
        }
        if (plan.totalDownloadBytes <= 0L) {
            return ReaRunResult(true, false, null, "Everything selected is already installed.", emptyList())
        }
        val space = ReaInstallPlanner.checkFreeSpace(plan.totalDownloadBytes, port.freeSpaceBytes(distro))
        if (!space.fits) {
            return ReaRunResult(
                ok = false,
                canceled = false,
                failedComponent = null,
                message = "Not enough free space: needs ${space.requiredBytes} bytes, ${space.availableBytes} available.",
                installedNow = emptyList(),
            )
        }

        log("Plan: ${plan.steps.joinToString(" → ") { it.label }} (${plan.totalDownloadBytes / 1024 / 1024} MB download)")
        return ReaTaskRunner.runWithWakeLock(wakeLock) {
            var failure: ReaStepResult? = null
            var canceled = false
            for (step in plan.steps) {
                if (isCanceled()) {
                    canceled = true
                    break
                }
                log("Installing ${step.label}…")
                when (val result = port.install(step, distro, log)) {
                    is ReaStepResult.Success -> installedNow += step.id
                    is ReaStepResult.Failure, ReaStepResult.HashMismatch -> {
                        failure = result
                        break
                    }
                    ReaStepResult.Canceled -> {
                        canceled = true
                        break
                    }
                }
            }
            when {
                canceled -> ReaRunResult(false, true, null, "Install canceled. Wake lock released.", installedNow)
                failure is ReaStepResult.HashMismatch -> ReaRunResult(
                    false, false, currentStep(plan.steps, installedNow),
                    "SHA-256 mismatch. The download was deleted and nothing was installed from it.",
                    installedNow,
                )
                failure is ReaStepResult.Failure -> ReaRunResult(
                    false, false, currentStep(plan.steps, installedNow),
                    "Install failed: ${failure.message}",
                    installedNow,
                )
                else -> ReaRunResult(true, false, null, "Installed ${installedNow.size} component(s).", installedNow)
            }
        }
    }

    private fun currentStep(steps: List<ReaComponent>, done: List<String>): String? =
        steps.firstOrNull { it.id !in done }?.id

    /** Uninstall summary text is built from the plan so the dialog can state what is freed. */
    fun uninstallPlan(componentIds: Set<String>, installed: Set<String>): ReaUninstallPlan {
        val removed = ReaCatalog.components.filter { it.id in componentIds && it.id in installed }
        val freed = removed.sumOf { it.sizeBytes }
        val labels = removed.joinToString(", ") { it.label }
        return ReaUninstallPlan(
            componentIds = removed.map { it.id },
            freedBytes = freed,
            summary = "Removes $labels. Frees about ${freed / 1024 / 1024} MB.",
        )
    }
}