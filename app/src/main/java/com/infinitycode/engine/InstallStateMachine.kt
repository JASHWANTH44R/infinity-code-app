package com.infinitycode.engine

import com.infinitycode.data.db.InstallPipeline
import com.infinitycode.data.db.InstallStageDao
import com.infinitycode.data.db.InstallStageRecordEntity
import com.infinitycode.data.db.InstallStageStatus
import com.infinitycode.model.LinuxDistro
import com.infinitycode.model.LinuxStage
import com.infinitycode.model.OpenCodeStage
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class AcquiredInstallJob(
    val jobId: String,
    val pipeline: InstallPipeline,
    val distro: LinuxDistro,
    val joinedExistingActiveJob: Boolean,
    val resumedFromStage: String?,
    val completedStages: Set<String>,
)

data class LaunchReconciliationReport(
    val interruptedLinuxStage: String? = null,
    val interruptedLinuxJobId: String? = null,
    val interruptedOpenCodeStage: String? = null,
    val interruptedOpenCodeJobId: String? = null,
    val linuxDiskMismatch: Boolean = false,
    val openCodeDiskMismatch: Boolean = false,
    val mismatchMessage: String? = null,
) {
    val hasAnyDiskMismatch: Boolean
        get() = linuxDiskMismatch || openCodeDiskMismatch

    val hasInterruptedInstall: Boolean
        get() = interruptedLinuxStage != null || interruptedOpenCodeStage != null
}

/** Persisted install flags to drop after launch reconciliation, so disk state drives routing. */
enum class PersistedInstallReset {
    NONE,
    OPENCODE_ONLY,
    LINUX_AND_OPENCODE,
}

/**
 * Maps a reconciliation report to the persisted-flag reset the caller must apply.
 *
 * Disk is the source of truth: when saved state claims a component is installed but its files
 * are missing (e.g. OpenCode was installed into a different distro's rootfs, or the rootfs was
 * removed), the stale claims are cleared. Splash routing then sends the user straight into the
 * matching reinstall instead of looping forever on the dashboard's FAILED banner until the
 * user finds the small Repair button.
 */
val LaunchReconciliationReport.persistedReset: PersistedInstallReset
    get() = when {
        linuxDiskMismatch -> PersistedInstallReset.LINUX_AND_OPENCODE
        openCodeDiskMismatch -> PersistedInstallReset.OPENCODE_ONLY
        else -> PersistedInstallReset.NONE
    }

/**
 * Durable Room-backed installation state machine with crash/reboot resume,
 * atomic completion markers, single-flight job deduplication, and disk-vs-DB mismatch detection.
 */
class InstallStateMachine(
    private val dao: InstallStageDao,
    private val filesDir: File,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {

    private val jobMutex = Mutex()

    /** Active in-process job IDs keyed by (pipeline, distroId) to deduplicate quick double-taps. */
    private val activeJobIds = ConcurrentHashMap<Pair<InstallPipeline, String>, String>()

    fun isJobActiveInProcess(pipeline: InstallPipeline, distro: LinuxDistro): Boolean =
        activeJobIds.containsKey(pipeline to distro.id)

    fun activeJobId(pipeline: InstallPipeline, distro: LinuxDistro): String? =
        activeJobIds[pipeline to distro.id]

    /**
     * Acquires or joins a single-flight install job for ([pipeline], [distro]).
     * - Two quick Start taps return the SAME [jobId] with [AcquiredInstallJob.joinedExistingActiveJob] = true.
     * - If an earlier run was interrupted (crashed/rebooted/failed) and [forceClean] is false,
     *   resumes the same [jobId] and skips stages that are DONE in Room AND verified on disk.
     */
    suspend fun acquireOrResumeJob(
        pipeline: InstallPipeline,
        distro: LinuxDistro,
        forceClean: Boolean = false,
    ): AcquiredInstallJob = jobMutex.withLock {
        val key = pipeline to distro.id
        val runningId = activeJobIds[key]
        if (runningId != null && !forceClean) {
            val stages = dao.getStagesForJob(runningId)
            return@withLock AcquiredInstallJob(
                jobId = runningId,
                pipeline = pipeline,
                distro = distro,
                joinedExistingActiveJob = true,
                resumedFromStage = stages.firstOrNull { it.stageStatus == InstallStageStatus.RUNNING }?.stage,
                completedStages = stages.filter { it.stageStatus == InstallStageStatus.DONE }.map { it.stage }.toSet(),
            )
        }

        val orderedStages = orderedStageNames(pipeline)
        val now = clockMs()

        if (forceClean) {
            val latestJobId = dao.getLatestJobId(pipeline.id, distro.id)
            if (latestJobId != null) {
                dao.cancelActiveStages(latestJobId, "Replaced by clean repair", now)
            }
            clearMarkers(pipeline, distro)
            val freshId = newJobId(pipeline)
            dao.upsertAll(
                orderedStages.map { stage ->
                    InstallStageRecordEntity(
                        jobId = freshId,
                        pipeline = pipeline.id,
                        distroId = distro.id,
                        stage = stage,
                        status = InstallStageStatus.PENDING.id,
                        attempt = 0,
                        lastError = null,
                        bytesDone = 0L,
                        updatedAt = now,
                    )
                }
            )
            activeJobIds[key] = freshId
            return@withLock AcquiredInstallJob(
                jobId = freshId,
                pipeline = pipeline,
                distro = distro,
                joinedExistingActiveJob = false,
                resumedFromStage = null,
                completedStages = emptySet(),
            )
        }

        // Check for an incomplete or interrupted prior job to resume.
        val latestJobId = dao.getLatestJobId(pipeline.id, distro.id)
        if (latestJobId != null) {
            val existingRows = dao.getStagesForJob(latestJobId)
            val byStage = existingRows.associateBy { it.stage }

            // Reconcile any stale RUNNING stage from a dead process into FAILED so it will re-run.
            for (row in existingRows) {
                if (row.stageStatus == InstallStageStatus.RUNNING) {
                    dao.updateStage(
                        jobId = row.jobId,
                        stage = row.stage,
                        status = InstallStageStatus.FAILED.id,
                        attempt = row.attempt,
                        lastError = "Interrupted by app exit or device reboot",
                        bytesDone = row.bytesDone,
                        updatedAt = now,
                    )
                }
            }

            val refreshedByStage = dao.getStagesForJob(latestJobId).associateBy { it.stage }
            val validCompleted = mutableSetOf<String>()
            var firstIncomplete: String? = null
            for (stageName in orderedStages) {
                val row = refreshedByStage[stageName]
                val isDoneInDb = row?.stageStatus == InstallStageStatus.DONE
                val markerValid = isStageArtifactAndMarkerValid(pipeline, distro, stageName)
                if (isDoneInDb && markerValid && firstIncomplete == null) {
                    validCompleted.add(stageName)
                } else {
                    if (firstIncomplete == null) firstIncomplete = stageName
                    // If DB said DONE but disk marker/files are missing, demote back to PENDING.
                    if (isDoneInDb && !markerValid && row != null) {
                        dao.updateStage(
                            jobId = latestJobId,
                            stage = stageName,
                            status = InstallStageStatus.PENDING.id,
                            attempt = row.attempt,
                            lastError = "On-disk artifact missing; re-running stage",
                            bytesDone = 0L,
                            updatedAt = now,
                        )
                    }
                }
            }

            if (firstIncomplete != null) {
                activeJobIds[key] = latestJobId
                return@withLock AcquiredInstallJob(
                    jobId = latestJobId,
                    pipeline = pipeline,
                    distro = distro,
                    joinedExistingActiveJob = false,
                    resumedFromStage = firstIncomplete,
                    completedStages = validCompleted,
                )
            }
        }

        // Create a brand new job.
        val freshId = newJobId(pipeline)
        dao.upsertAll(
            orderedStages.map { stage ->
                InstallStageRecordEntity(
                    jobId = freshId,
                    pipeline = pipeline.id,
                    distroId = distro.id,
                    stage = stage,
                    status = InstallStageStatus.PENDING.id,
                    attempt = 0,
                    lastError = null,
                    bytesDone = 0L,
                    updatedAt = now,
                )
            }
        )
        activeJobIds[key] = freshId
        AcquiredInstallJob(
            jobId = freshId,
            pipeline = pipeline,
            distro = distro,
            joinedExistingActiveJob = false,
            resumedFromStage = null,
            completedStages = emptySet(),
        )
    }

    suspend fun releaseActiveJob(pipeline: InstallPipeline, distro: LinuxDistro, jobId: String) {
        jobMutex.withLock {
            if (activeJobIds[pipeline to distro.id] == jobId) {
                activeJobIds.remove(pipeline to distro.id)
            }
        }
    }

    /**
     * Executes a single install stage with strict durability invariants:
     * 1. Skips work ONLY if the stage is already DONE in Room AND its on-disk marker/artifact exist.
     * 2. Persists RUNNING (with incremented attempt) BEFORE executing [work].
     * 3. Writes the on-disk completion marker atomically, THEN marks the stage DONE in Room.
     * 4. Persists CANCELLED on cancellation and FAILED (with last_error) on exception.
     */
    suspend fun <T> runStage(
        job: AcquiredInstallJob,
        stage: String,
        onSkipped: suspend () -> T,
        work: suspend (updateBytesDone: suspend (Long) -> Unit) -> T,
    ): T {
        val existing = dao.getStage(job.jobId, stage)
        if (existing?.stageStatus == InstallStageStatus.DONE &&
            isStageArtifactAndMarkerValid(job.pipeline, job.distro, stage)
        ) {
            return onSkipped()
        }

        val nextAttempt = (existing?.attempt ?: 0) + 1
        var latestBytes = existing?.bytesDone ?: 0L
        dao.upsert(
            InstallStageRecordEntity(
                jobId = job.jobId,
                pipeline = job.pipeline.id,
                distroId = job.distro.id,
                stage = stage,
                status = InstallStageStatus.RUNNING.id,
                attempt = nextAttempt,
                lastError = null,
                bytesDone = latestBytes,
                updatedAt = clockMs(),
            )
        )

        val updateBytes: suspend (Long) -> Unit = { bytes ->
            latestBytes = bytes
            dao.updateBytesDone(job.jobId, stage, bytes, clockMs())
        }

        return try {
            val result = work(updateBytes)
            writeCompletionMarkerAtomically(job.pipeline, job.distro, stage, job.jobId)
            dao.updateStage(
                jobId = job.jobId,
                stage = stage,
                status = InstallStageStatus.DONE.id,
                attempt = nextAttempt,
                lastError = null,
                bytesDone = latestBytes,
                updatedAt = clockMs(),
            )
            result
        } catch (ce: CancellationException) {
            dao.updateStage(
                jobId = job.jobId,
                stage = stage,
                status = InstallStageStatus.CANCELLED.id,
                attempt = nextAttempt,
                lastError = "Cancelled by user",
                bytesDone = latestBytes,
                updatedAt = clockMs(),
            )
            throw ce
        } catch (t: Throwable) {
            dao.updateStage(
                jobId = job.jobId,
                stage = stage,
                status = InstallStageStatus.FAILED.id,
                attempt = nextAttempt,
                lastError = (t.message ?: t.javaClass.simpleName).take(300),
                bytesDone = latestBytes,
                updatedAt = clockMs(),
            )
            throw t
        }
    }

    /**
     * Called on app launch (no boot receivers needed):
     * 1. Converts any stale RUNNING stages from an earlier killed/rebooted process into FAILED
     *    so the next resume re-runs only that interrupted stage.
     * 2. Cross-checks persisted DB/preference completion claims against actual files on disk,
     *    flagging mismatches so the UI offers Repair instead of trusting DB blindly.
     */
    suspend fun reconcileOnLaunch(
        distro: LinuxDistro,
        persistedLinuxInstalled: Boolean,
        persistedOpenCodeInstalled: Boolean,
    ): LaunchReconciliationReport {
        val now = clockMs()
        var interruptedLinuxStage: String? = null
        var interruptedLinuxJobId: String? = null
        var interruptedOpenCodeStage: String? = null
        var interruptedOpenCodeJobId: String? = null

        val staleRunning = dao.getAllRunningStages()
        for (row in staleRunning) {
            val pipeline = InstallPipeline.fromId(row.pipeline)
            if (activeJobIds[pipeline to row.distroId] == row.jobId) continue
            dao.updateStage(
                jobId = row.jobId,
                stage = row.stage,
                status = InstallStageStatus.FAILED.id,
                attempt = row.attempt,
                lastError = "Interrupted by app exit or device reboot",
                bytesDone = row.bytesDone,
                updatedAt = now,
            )
            if (row.distroId == distro.id) {
                when (pipeline) {
                    InstallPipeline.LINUX -> {
                        interruptedLinuxStage = row.stage
                        interruptedLinuxJobId = row.jobId
                    }
                    InstallPipeline.OPENCODE -> {
                        interruptedOpenCodeStage = row.stage
                        interruptedOpenCodeJobId = row.jobId
                    }
                }
            }
        }

        // Also detect if latest job has failed/pending stages even after a previous reconciliation.
        if (interruptedLinuxStage == null) {
            val latestLinuxJob = dao.getLatestJobId(InstallPipeline.LINUX.id, distro.id)
            if (latestLinuxJob != null) {
                val rows = dao.getStagesForJob(latestLinuxJob)
                val failedOrPending = rows.firstOrNull {
                    it.stageStatus == InstallStageStatus.FAILED || it.stageStatus == InstallStageStatus.CANCELLED
                }
                if (failedOrPending != null && rows.any { it.stageStatus == InstallStageStatus.DONE || it.attempt > 0 }) {
                    interruptedLinuxStage = failedOrPending.stage
                    interruptedLinuxJobId = latestLinuxJob
                }
            }
        }
        if (interruptedOpenCodeStage == null) {
            val latestOcJob = dao.getLatestJobId(InstallPipeline.OPENCODE.id, distro.id)
            if (latestOcJob != null) {
                val rows = dao.getStagesForJob(latestOcJob)
                val failedOrPending = rows.firstOrNull {
                    it.stageStatus == InstallStageStatus.FAILED || it.stageStatus == InstallStageStatus.CANCELLED
                }
                if (failedOrPending != null && rows.any { it.stageStatus == InstallStageStatus.DONE || it.attempt > 0 }) {
                    interruptedOpenCodeStage = failedOrPending.stage
                    interruptedOpenCodeJobId = latestOcJob
                }
            }
        }

        val linuxDbClaimsDone = persistedLinuxInstalled || isLatestJobAllDone(InstallPipeline.LINUX, distro)
        val openCodeDbClaimsDone = persistedOpenCodeInstalled || isLatestJobAllDone(InstallPipeline.OPENCODE, distro)

        val linuxOnDisk = hasRealLinuxRootfsOnDisk(distro)
        val openCodeOnDisk = hasRealOpenCodeBinaryOnDisk(distro)

        val linuxMismatch = linuxDbClaimsDone && !linuxOnDisk
        val openCodeMismatch = openCodeDbClaimsDone && !openCodeOnDisk

        val mismatchMessage = when {
            linuxMismatch && openCodeMismatch ->
                "Saved install state claims ${distro.displayName} and OpenCode are installed, but their files are missing on disk. Tap Repair to restore."
            linuxMismatch ->
                "Saved install state claims ${distro.displayName} is installed, but rootfs files are missing on disk. Tap Repair to restore."
            openCodeMismatch ->
                "Saved install state claims OpenCode is installed, but /root/.opencode/bin/opencode is missing on disk. Tap Repair to restore."
            else -> null
        }

        return LaunchReconciliationReport(
            interruptedLinuxStage = interruptedLinuxStage,
            interruptedLinuxJobId = interruptedLinuxJobId,
            interruptedOpenCodeStage = interruptedOpenCodeStage,
            interruptedOpenCodeJobId = interruptedOpenCodeJobId,
            linuxDiskMismatch = linuxMismatch,
            openCodeDiskMismatch = openCodeMismatch,
            mismatchMessage = mismatchMessage,
        )
    }

    suspend fun getLatestStages(pipeline: InstallPipeline, distro: LinuxDistro): List<InstallStageRecordEntity> {
        val jobId = dao.getLatestJobId(pipeline.id, distro.id) ?: return emptyList()
        return dao.getStagesForJob(jobId)
    }

    suspend fun markJobCancelled(pipeline: InstallPipeline, distro: LinuxDistro, reason: String = "Cancelled by user") {
        val jobId = activeJobIds[pipeline to distro.id] ?: dao.getLatestJobId(pipeline.id, distro.id) ?: return
        dao.cancelActiveStages(jobId, reason, clockMs())
    }

    fun hasRealLinuxRootfsOnDisk(distro: LinuxDistro): Boolean {
        val rootfs = File(filesDir, distro.rootfsDirName)
        if (!rootfs.exists() || !rootfs.isDirectory) return false
        return File(rootfs, "bin/sh").exists() ||
            File(rootfs, "usr/bin/sh").exists() ||
            File(rootfs, "etc/os-release").exists()
    }

    fun hasRealOpenCodeBinaryOnDisk(distro: LinuxDistro): Boolean {
        val rootfs = File(filesDir, distro.rootfsDirName)
        val bin = File(rootfs, "root/.opencode/bin/opencode")
        return bin.exists() && bin.isFile && bin.length() > 0L
    }

    fun markerFile(pipeline: InstallPipeline, distro: LinuxDistro, stage: String): File {
        val dir = File(filesDir, "install_markers/${distro.id}/${pipeline.id.lowercase()}")
        return File(dir, "${stage.lowercase()}.done")
    }

    fun clearMarkers(pipeline: InstallPipeline, distro: LinuxDistro) {
        val dir = File(filesDir, "install_markers/${distro.id}/${pipeline.id.lowercase()}")
        dir.deleteRecursively()
        if (pipeline == InstallPipeline.LINUX) {
            File(File(filesDir, distro.rootfsDirName), SafeTarGzExtractor.EXTRACT_COMPLETE_MARKER).delete()
        }
    }

    fun isStageArtifactAndMarkerValid(pipeline: InstallPipeline, distro: LinuxDistro, stage: String): Boolean {
        val markerExists = markerFile(pipeline, distro, stage).exists()
        val rootfs = File(filesDir, distro.rootfsDirName)
        return when (pipeline) {
            InstallPipeline.LINUX -> when (stage) {
                LinuxStage.DOWNLOAD.name -> {
                    val archiveName = distro.archiveFileNameFor(DevicePreflightChecker.currentArch())
                    val cacheArchive = File(filesDir.parentFile ?: filesDir, "cache/downloads/$archiveName")
                    val legacyArchive = File(filesDir, "downloads/$archiveName")
                    val archiveReady = (cacheArchive.exists() && cacheArchive.length() > 0L) ||
                        (legacyArchive.exists() && legacyArchive.length() > 0L)
                    val alreadyExtracted = File(rootfs, SafeTarGzExtractor.EXTRACT_COMPLETE_MARKER).exists()
                    markerExists && (archiveReady || alreadyExtracted)
                }
                LinuxStage.VERIFY_CHECKSUM.name -> {
                    val archiveName = distro.archiveFileNameFor(DevicePreflightChecker.currentArch())
                    val cacheArchive = File(filesDir.parentFile ?: filesDir, "cache/downloads/$archiveName")
                    val legacyArchive = File(filesDir, "downloads/$archiveName")
                    val archiveReady = (cacheArchive.exists() && cacheArchive.length() > 0L) ||
                        (legacyArchive.exists() && legacyArchive.length() > 0L)
                    val alreadyExtracted = File(rootfs, SafeTarGzExtractor.EXTRACT_COMPLETE_MARKER).exists()
                    markerExists && (archiveReady || alreadyExtracted)
                }
                LinuxStage.EXTRACT.name -> {
                    (markerExists || File(rootfs, SafeTarGzExtractor.EXTRACT_COMPLETE_MARKER).exists()) &&
                        hasRealLinuxRootfsOnDisk(distro)
                }
                LinuxStage.CONFIGURE_ENV.name -> {
                    markerExists && hasRealLinuxRootfsOnDisk(distro) && File(rootfs, "etc/resolv.conf").exists()
                }
                LinuxStage.FINALIZE.name, LinuxStage.SMOKE_TEST.name -> {
                    markerExists && hasRealLinuxRootfsOnDisk(distro)
                }
                else -> markerExists
            }
            InstallPipeline.OPENCODE -> when (stage) {
                OpenCodeStage.INSTALL.name,
                OpenCodeStage.CONFIGURE_PATH.name,
                OpenCodeStage.CONFIGURE_DIRS.name,
                OpenCodeStage.VERIFY_EXEC.name,
                OpenCodeStage.TEST_STARTUP.name -> markerExists && hasRealOpenCodeBinaryOnDisk(distro)
                else -> markerExists && hasRealLinuxRootfsOnDisk(distro)
            }
        }
    }

    private suspend fun isLatestJobAllDone(pipeline: InstallPipeline, distro: LinuxDistro): Boolean {
        val jobId = dao.getLatestJobId(pipeline.id, distro.id) ?: return false
        val rows = dao.getStagesForJob(jobId)
        val expected = orderedStageNames(pipeline)
        if (rows.size < expected.size) return false
        val byStage = rows.associateBy { it.stage }
        return expected.all { byStage[it]?.stageStatus == InstallStageStatus.DONE }
    }

    private fun writeCompletionMarkerAtomically(
        pipeline: InstallPipeline,
        distro: LinuxDistro,
        stage: String,
        jobId: String,
    ) {
        val target = markerFile(pipeline, distro, stage)
        val parent = target.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw IOException("Failed to create install marker directory: ${parent.absolutePath}")
        }
        val tmp = File(parent, "${target.name}.tmp-${System.nanoTime()}")
        tmp.writeText("job_id=$jobId\nstage=$stage\ncompleted_at=${clockMs()}\n")
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.delete()
            throw IOException("Failed to atomically commit stage marker: ${target.name}")
        }
    }

    private fun newJobId(pipeline: InstallPipeline): String =
        "${pipeline.id.lowercase()}-${clockMs()}-${UUID.randomUUID().toString().take(8)}"

    companion object {
        /**
         * Effective distro for this launch: the persisted selection when its rootfs is on
         * disk, otherwise the first distro (enum order) whose rootfs is present, otherwise
         * the selection unchanged (no rootfs anywhere; mismatch handling routes to setup).
         *
         * Guards against a stale selection pointing at an uninstalled distro (e.g. the
         * selected distro was uninstalled while another distro remains installed): without
         * this, service start fails with "rootfs directory does not exist" for the missing
         * distro even though a healthy server for the installed distro is already running.
         */
        fun resolveInstalledDistro(
            selected: LinuxDistro,
            rootfsPresent: (LinuxDistro) -> Boolean,
        ): LinuxDistro =
            if (rootfsPresent(selected)) {
                selected
            } else {
                LinuxDistro.entries.firstOrNull { rootfsPresent(it) } ?: selected
            }

        fun orderedStageNames(pipeline: InstallPipeline): List<String> = when (pipeline) {
            InstallPipeline.LINUX -> LinuxStage.entries.map { it.name }
            InstallPipeline.OPENCODE -> OpenCodeStage.entries.map { it.name }
        }
    }
}
