package com.infinitycode.service

import android.content.Context
import android.system.Os
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.engine.AcquiredInstallJob
import com.infinitycode.engine.DevicePreflightChecker
import com.infinitycode.engine.DownloadProgress
import com.infinitycode.engine.InstallStateMachine
import com.infinitycode.engine.OpenCodeClient
import com.infinitycode.engine.OpenCodeManagerEngine
import com.infinitycode.engine.OpenCodeReleaseVerifier
import com.infinitycode.engine.PinnedOpenCodeRelease
import com.infinitycode.engine.ProotRunner
import com.infinitycode.engine.ResumableDownloader
import com.infinitycode.engine.SafeTarGzExtractor
import com.infinitycode.model.LinuxDistro
import com.infinitycode.model.LinuxStage
import com.infinitycode.model.OpenCodeStage
import com.infinitycode.model.StageStatus
import java.io.File
import java.io.IOException

/**
 * Coordinates the multi-stage Linux rootfs installation and OpenCode binary installation
 * pipelines executed inside [LinuxEnvironmentService].
 *
 * Extracted from [LinuxEnvironmentService] so installation pipelines can be maintained
 * independently from foreground service lifecycle and server watchdog logic.
 */
internal class LinuxInstallCoordinator(
    private val context: Context,
    private val prefsRepo: InstallPreferencesRepository,
    private val prootRunner: ProotRunner,
    private val downloader: ResumableDownloader,
    private val openCodeClient: OpenCodeClient,
    private val installStateMachine: InstallStateMachine,
    private val updateNotification: (String) -> Unit,
    private val onActiveProcessChanged: (Process?) -> Unit,
    private val startOpenCodeServerAndVerify: suspend (LinuxDistro, Long) -> Boolean,
) {

    suspend fun executeLinuxInstallCore(
        distro: LinuxDistro,
        job: AcquiredInstallJob? = null,
    ): Pair<String, String> {
        val activeJob = job ?: installStateMachine.acquireOrResumeJob(
            pipeline = com.infinitycode.data.db.InstallPipeline.LINUX,
            distro = distro,
            forceClean = false,
        )
        val ownsJob = (job == null)
        return try {
            executeLinuxInstallWithJob(distro, activeJob)
        } finally {
            if (ownsJob) {
                installStateMachine.releaseActiveJob(
                    com.infinitycode.data.db.InstallPipeline.LINUX,
                    distro,
                    activeJob.jobId,
                )
            }
        }
    }

    private suspend fun executeLinuxInstallWithJob(
        distro: LinuxDistro,
        job: AcquiredInstallJob,
    ): Pair<String, String> {
        val preflight = DevicePreflightChecker.check(context, distro)
        if (!preflight.canInstall) {
            throw IOException(preflight.blockingReasons.joinToString("\n"))
        }

        val archive = prootRunner.archiveFile(distro)
        val rootfs = prootRunner.rootfsDir(distro)
        if (job.resumedFromStage != null) {
            EnvironmentCoordinator.appendLog(
                "LINUX",
                "Resuming Linux install job ${job.jobId} from stage ${job.resumedFromStage} (skipping ${job.completedStages.size} completed stage(s)).",
            )
        }

        // Stage 1: Resumable Download
        installStateMachine.runStage(
            job = job,
            stage = LinuxStage.DOWNLOAD.name,
            onSkipped = {
                EnvironmentCoordinator.updateLinuxStage(
                    LinuxStage.DOWNLOAD,
                    StageStatus.DONE,
                    detail = "Resumed — verified download",
                    measuredFraction = 1f,
                )
            },
        ) { updateBytesDone ->
            EnvironmentCoordinator.updateLinuxStage(LinuxStage.DOWNLOAD, StageStatus.RUNNING, "Connecting…")
            updateNotification("Downloading ${distro.displayName}…")
            var lastPersistedBytes = 0L
            downloader.downloadResumable(
                url = distro.downloadUrlFor(DevicePreflightChecker.currentArch()),
                destination = archive,
                onProgress = { progress ->
                    EnvironmentCoordinator.updateLinuxDownloadBytes(progress.bytesDownloaded, progress.totalBytes)
                    EnvironmentCoordinator.updateLinuxStage(
                        LinuxStage.DOWNLOAD,
                        StageStatus.RUNNING,
                        detail = progress.formattedSummary(),
                        measuredFraction = progress.fraction,
                    )
                    if (progress.bytesDownloaded - lastPersistedBytes >= 1_048_576L) {
                        lastPersistedBytes = progress.bytesDownloaded
                        kotlinx.coroutines.runBlocking { updateBytesDone(progress.bytesDownloaded) }
                    }
                },
                onLog = { EnvironmentCoordinator.appendLog("DOWNLOAD", it) },
            )
            updateBytesDone(archive.length())
            EnvironmentCoordinator.updateLinuxStage(
                LinuxStage.DOWNLOAD,
                StageStatus.DONE,
                detail = DevicePreflightChecker.formatBytes(archive.length()),
                measuredFraction = 1f,
            )
        }

        // Stage 2: Official SHA-256 Verification
        installStateMachine.runStage(
            job = job,
            stage = LinuxStage.VERIFY_CHECKSUM.name,
            onSkipped = {
                EnvironmentCoordinator.updateLinuxStage(
                    LinuxStage.VERIFY_CHECKSUM,
                    StageStatus.DONE,
                    detail = "Resumed — SHA-256 verified",
                )
            },
        ) {
            EnvironmentCoordinator.updateLinuxStage(LinuxStage.VERIFY_CHECKSUM, StageStatus.RUNNING, "Checking SHA-256…")
            updateNotification("Verifying ${distro.displayName} checksum…")
            val arch = DevicePreflightChecker.currentArch()
            val pinnedSha256 = distro.pinnedSha256For(arch)
            val verifiedHash = if (pinnedSha256 != null) {
                downloader.verifyPinnedSha256(
                    expectedSha256 = pinnedSha256,
                    archiveFile = archive,
                    onLog = { EnvironmentCoordinator.appendLog("CHECKSUM", it) },
                )
            } else {
                downloader.verifyOfficialSha256(
                    checksumUrl = distro.checksumUrlFor(arch),
                    expectedFileName = distro.archiveFileNameFor(arch),
                    archiveFile = archive,
                    onLog = { EnvironmentCoordinator.appendLog("CHECKSUM", it) },
                )
            }
            EnvironmentCoordinator.updateLinuxStage(
                LinuxStage.VERIFY_CHECKSUM,
                StageStatus.DONE,
                detail = "SHA-256 ${verifiedHash.take(12)}… verified",
            )
        }

        // Stage 3: Safe Atomic Extraction (temp folder + completion marker + atomic rename)
        installStateMachine.runStage(
            job = job,
            stage = LinuxStage.EXTRACT.name,
            onSkipped = {
                EnvironmentCoordinator.updateLinuxStage(
                    LinuxStage.EXTRACT,
                    StageStatus.DONE,
                    detail = "Resumed — rootfs verified on disk",
                )
            },
        ) {
            EnvironmentCoordinator.updateLinuxStage(LinuxStage.EXTRACT, StageStatus.RUNNING, "Preparing rootfs…")
            updateNotification("Extracting ${distro.displayName} rootfs…")
            val extractResult = SafeTarGzExtractor.extractAtomically(
                tarGzFile = archive,
                destRoot = rootfs,
                jobId = job.jobId,
                onProgress = { count ->
                    EnvironmentCoordinator.updateLinuxExtractedCount(count)
                    EnvironmentCoordinator.updateLinuxStage(
                        LinuxStage.EXTRACT,
                        StageStatus.RUNNING,
                        detail = "$count entries extracted",
                    )
                },
                onLog = { EnvironmentCoordinator.appendLog("EXTRACT", it) },
            )
            EnvironmentCoordinator.updateLinuxStage(
                LinuxStage.EXTRACT,
                StageStatus.DONE,
                detail = "${extractResult.entriesExtracted} entries extracted",
            )
        }

        // Stage 4: Configure Environment (idempotent DNS + package index update)
        installStateMachine.runStage(
            job = job,
            stage = LinuxStage.CONFIGURE_ENV.name,
            onSkipped = {
                EnvironmentCoordinator.updateLinuxStage(
                    LinuxStage.CONFIGURE_ENV,
                    StageStatus.DONE,
                    detail = "Resumed — DNS & repositories configured",
                )
            },
        ) {
            EnvironmentCoordinator.updateLinuxStage(LinuxStage.CONFIGURE_ENV, StageStatus.RUNNING, "Configuring DNS & packages…")
            updateNotification("Updating package repositories…")
            prootRunner.configureGuestEnvironment(distro)
            EnvironmentCoordinator.appendLog("ENV", "Wrote /etc/resolv.conf (1.1.1.1, 8.8.8.8), /etc/hosts, and host GID /etc/group entries")

            val pkgCmd = if (distro.usesApt) {
                listOf("/bin/sh", "-c", "apt-get update")
            } else {
                listOf("/bin/sh", "-c", "apk update")
            }
            val pkgResult = prootRunner.runCommand(
                distro = distro,
                guestCommand = pkgCmd,
                timeoutSeconds = 240L,
                onLine = { EnvironmentCoordinator.appendLog("PKG", it) },
                onProcessStarted = onActiveProcessChanged,
            )
            if (pkgResult.exitCode != 0) {
                throw IOException("Package index update exited with code ${pkgResult.exitCode}: ${pkgResult.output.takeLast(300)}")
            }
            EnvironmentCoordinator.updateLinuxStage(
                LinuxStage.CONFIGURE_ENV,
                StageStatus.DONE,
                detail = "DNS & repositories updated",
            )
        }

        // Stage 5: Finalize Setup
        installStateMachine.runStage(
            job = job,
            stage = LinuxStage.FINALIZE.name,
            onSkipped = {
                EnvironmentCoordinator.updateLinuxStage(LinuxStage.FINALIZE, StageStatus.DONE, "Resumed — cleanup complete")
            },
        ) {
            EnvironmentCoordinator.updateLinuxStage(LinuxStage.FINALIZE, StageStatus.RUNNING, "Finalizing filesystem…")
            archive.delete() // Free space after verified extraction
            EnvironmentCoordinator.updateLinuxStage(LinuxStage.FINALIZE, StageStatus.DONE, "Cleanup complete")
        }

        // Stage 6: Start Linux & Smoke Test
        val (arch, prettyName) = installStateMachine.runStage(
            job = job,
            stage = LinuxStage.SMOKE_TEST.name,
            onSkipped = {
                val snap = prefsRepo.getSnapshot()
                val cachedArch = snap.linuxArch.ifBlank { "aarch64" }
                val cachedPretty = snap.linuxPrettyName.ifBlank { "${distro.displayName} ${distro.versionLabel}" }
                EnvironmentCoordinator.updateLinuxStage(LinuxStage.SMOKE_TEST, StageStatus.DONE, "$cachedPretty ($cachedArch)")
                cachedArch to cachedPretty
            },
        ) {
            EnvironmentCoordinator.updateLinuxStage(LinuxStage.SMOKE_TEST, StageStatus.RUNNING, "Running uname -m & /etc/os-release…")
            updateNotification("Running Linux smoke test…")
            val smokeResult = prootRunner.runCommand(
                distro = distro,
                guestCommand = listOf("/bin/sh", "-c", "uname -m && echo '---OS_RELEASE---' && cat /etc/os-release"),
                timeoutSeconds = 60L,
                onLine = { EnvironmentCoordinator.appendLog("SMOKE", it) },
                onProcessStarted = onActiveProcessChanged,
            )
            if (smokeResult.exitCode != 0) {
                throw IOException("PRoot smoke test failed (exit ${smokeResult.exitCode}): ${smokeResult.output}")
            }
            val detectedArch = smokeResult.output.lineSequence().firstOrNull()?.trim().orEmpty()
            val detectedPretty = Regex("""PRETTY_NAME="?([^"\n]+)"?""")
                .find(smokeResult.output)?.groupValues?.getOrNull(1)
                ?: "${distro.displayName} ${distro.versionLabel}"

            prefsRepo.markLinuxInstalled(distro, detectedPretty, detectedArch)
            if (!DevicePreflightChecker.currentArch().isOpenCodeSupported) {
                // 32-bit ARM: Linux + terminal + editor is the complete install.
                prefsRepo.markLinuxOnlySetupComplete()
                EnvironmentCoordinator.appendLog(
                    "INSTALL",
                    "32-bit ARM detected: Linux-only setup complete. OpenCode is skipped (no armv7 build is published).",
                )
            }
            EnvironmentCoordinator.updateLinuxStage(
                LinuxStage.SMOKE_TEST,
                StageStatus.DONE,
                detail = "$detectedPretty ($detectedArch)",
            )
            detectedArch to detectedPretty
        }
        return arch to prettyName
    }

    fun markCurrentLinuxStageFailed(error: String) {
        val running = EnvironmentCoordinator.sessionState.value.linuxStages
            .firstOrNull { it.status == StageStatus.RUNNING }
        val stage = LinuxStage.entries.firstOrNull { it.name == running?.key } ?: LinuxStage.DOWNLOAD
        EnvironmentCoordinator.updateLinuxStage(stage, StageStatus.FAILED, detail = error.take(140))
    }

    suspend fun downloadAndVerifyPinnedOpenCodeArchive(
        openCodeArch: String,
        libc: String,
        onProgress: (DownloadProgress) -> Unit,
        onLog: (String) -> Unit,
    ): Pair<PinnedOpenCodeRelease, File> {
        val targetSuffix = if (libc == "musl") "linux-$openCodeArch-musl" else "linux-$openCodeArch"
        val fallbackAssetName = "opencode-$targetSuffix.tar.gz"
        val pinnedVersion = OpenCodeReleaseVerifier.PINNED_VERSION

        val release = OpenCodeReleaseVerifier.resolvePinnedRelease(openCodeArch, libc)
            ?: run {
                onLog("Checking pinned GitHub Release tag v$pinnedVersion for official SHA-256 digest ($fallbackAssetName)…")
                val tagJson = runCatching {
                    downloader.fetchText("https://api.github.com/repos/anomalyco/opencode/releases/tags/v$pinnedVersion")
                }.getOrNull()
                if (tagJson != null) {
                    OpenCodeReleaseVerifier.resolveFromGitHubReleaseDigest(
                        releaseJson = tagJson,
                        expectedTag = "v$pinnedVersion",
                        assetName = fallbackAssetName,
                        arch = openCodeArch,
                        libc = libc,
                    )
                } else {
                    null
                }
            }
            ?: throw IOException(
                if (libc == "musl") {
                    "Experimental Alpine Linux (musl): No verified SHA-256 musl binary ($fallbackAssetName) is available for OpenCode v$pinnedVersion. " +
                        "Automatic unverified script execution is disabled. Switch to Ubuntu 24.04 LTS (glibc) for verified OpenCode installation, " +
                        "or explicitly confirm the unverified install option in OpenCode Manager."
                } else {
                    "No verified SHA-256 checksum is pinned for OpenCode v$pinnedVersion on linux-$openCodeArch ($libc). " +
                        "Automatic unverified script execution is disabled. Use Ubuntu 24.04 LTS (glibc) for SHA-256 verified install, " +
                        "or explicitly confirm the unverified install option in OpenCode Manager."
                }
            )

        // Host-private cache, NOT guest /tmp: anything under the rootfs is writable by
        // guest processes, so an archive verified there could be swapped before the
        // guest extracted it (verify/use TOCTOU).
        val downloadDir = File(context.cacheDir, "downloads/opencode-dl").apply { mkdirs() }
        val localArchive = File(downloadDir, release.assetName)
        onLog("Downloading pinned OpenCode v${release.version} (${release.assetName}) — checksum source: ${release.checksumSource}")
        downloader.downloadResumable(
            url = release.downloadUrl,
            destination = localArchive,
            onProgress = onProgress,
            onLog = onLog,
        )
        // Verify SHA-256 BEFORE any extraction; deletes archive & throws ChecksumMismatchException on mismatch.
        val verifiedSha = OpenCodeReleaseVerifier.verifyArchiveSha256OrAbort(
            archiveFile = localArchive,
            expectedSha256 = release.expectedSha256,
            onLog = onLog,
        )
        onLog("OpenCode v${release.version} SHA-256 verified (${verifiedSha.take(16)}…).")
        return release to localArchive
    }

    suspend fun downloadAndVerifyLatestOpenCodeArchive(
        openCodeArch: String,
        libc: String,
        onProgress: (DownloadProgress) -> Unit,
        onLog: (String) -> Unit,
    ): Pair<PinnedOpenCodeRelease, File> {
        val releaseJson = downloader.fetchText("https://api.github.com/repos/anomalyco/opencode/releases/latest")
        val release = OpenCodeReleaseVerifier.resolveLatestFromGitHubReleaseDigest(
            releaseJson = releaseJson,
            arch = openCodeArch,
            libc = libc,
        ) ?: throw IOException(
            "The latest stable OpenCode release has no SHA-256-verified Linux asset for $openCodeArch ($libc). " +
                "No unverified archive was installed; retry later or use Repair."
        )

        val downloadDir = File(context.cacheDir, "downloads/opencode-dl").apply { mkdirs() }
        val localArchive = File(downloadDir, "v${release.version}-${release.assetName}")
        onLog("Downloading latest stable OpenCode v${release.version} (${release.assetName}) — checksum source: ${release.checksumSource}")
        downloader.downloadResumable(
            url = release.downloadUrl,
            destination = localArchive,
            onProgress = onProgress,
            onLog = onLog,
        )
        val verifiedSha = OpenCodeReleaseVerifier.verifyArchiveSha256OrAbort(
            archiveFile = localArchive,
            expectedSha256 = release.expectedSha256,
            onLog = onLog,
        )
        onLog("OpenCode v${release.version} SHA-256 verified (${verifiedSha.take(16)}…).")
        return release to localArchive
    }

    /**
     * Installs a SHA-256-verified OpenCode archive entirely host-side.
     *
     * The archive lives in host-private cache (see the download helpers) and is extracted
     * with [SafeTarGzExtractor] into a host-private staging dir; only the finished binary
     * is copied into the rootfs. The previous flow extracted with guest `tar` from guest
     * `/tmp`, so any guest process could swap the archive between host-side checksum
     * verification and guest-side extraction.
     */
    suspend fun installVerifiedOpenCodeArchive(
        archiveFile: File,
        rootfs: File,
        onLog: (String) -> Unit,
    ) {
        val stagingDir = File(context.cacheDir, "opencode-extract-${System.nanoTime()}")
        try {
            SafeTarGzExtractor.extract(
                tarGzFile = archiveFile,
                destRoot = stagingDir,
                onProgress = { },
                onLog = onLog,
            )
            val extractedBinary = stagingDir.walkTopDown().firstOrNull { candidate ->
                candidate.name == "opencode" &&
                    !java.nio.file.Files.isSymbolicLink(candidate.toPath()) &&
                    candidate.isFile
            } ?: throw IOException("opencode binary not found in verified archive ${archiveFile.name}")
            val binDir = ensureGuestBinDir(rootfs)
            val tmpBinary = File(binDir, "opencode.tmp-${System.nanoTime()}")
            try {
                extractedBinary.inputStream().use { input ->
                    tmpBinary.outputStream().use { output -> input.copyTo(output) }
                }
                runCatching { Os.chmod(tmpBinary.absolutePath, 0b111_101_101) }
                    .onFailure { tmpBinary.setExecutable(true, false) }
                val destBinary = File(binDir, "opencode")
                if (destBinary.isDirectory &&
                    !java.nio.file.Files.isSymbolicLink(destBinary.toPath())
                ) {
                    destBinary.deleteRecursively()
                }
                if (!tmpBinary.renameTo(destBinary)) {
                    destBinary.delete()
                    if (!tmpBinary.renameTo(destBinary)) {
                        throw IOException(
                            "Failed to install verified OpenCode binary into ${destBinary.absolutePath}",
                        )
                    }
                }
            } finally {
                if (tmpBinary.exists()) tmpBinary.delete()
            }
            onLog(
                "Installed verified OpenCode binary host-side " +
                    "(${DevicePreflightChecker.formatBytes(File(binDir, "opencode").length())}).",
            )
        } finally {
            stagingDir.deleteRecursively()
        }
        archiveFile.delete()
    }

    /**
     * Returns `rootfs/root/.opencode/bin`, recreating any component that is a symlink or
     * a non-directory. A guest-planted symlink here must not redirect the host-side binary
     * copy outside the rootfs.
     */
    private fun ensureGuestBinDir(rootfs: File): File {
        var current = rootfs
        for (segment in listOf("root", ".opencode", "bin")) {
            current = File(current, segment)
            if (java.nio.file.Files.isSymbolicLink(current.toPath()) ||
                (current.exists() && !current.isDirectory)
            ) {
                current.delete()
            }
            if (!current.exists() && !current.mkdirs()) {
                throw IOException("Could not create ${current.absolutePath}")
            }
        }
        return current
    }

    suspend fun executeOpenCodeInstallCore(
        distro: LinuxDistro,
        allowUnverifiedInstall: Boolean = false,
        job: AcquiredInstallJob? = null,
    ): String {
        val activeJob = job ?: installStateMachine.acquireOrResumeJob(
            pipeline = com.infinitycode.data.db.InstallPipeline.OPENCODE,
            distro = distro,
            forceClean = false,
        )
        val ownsJob = (job == null)
        return try {
            executeOpenCodeInstallWithJob(distro, allowUnverifiedInstall, activeJob)
        } finally {
            if (ownsJob) {
                installStateMachine.releaseActiveJob(
                    com.infinitycode.data.db.InstallPipeline.OPENCODE,
                    distro,
                    activeJob.jobId,
                )
            }
        }
    }

    private suspend fun executeOpenCodeInstallWithJob(
        distro: LinuxDistro,
        allowUnverifiedInstall: Boolean,
        job: AcquiredInstallJob,
    ): String {
        val rootfs = prootRunner.rootfsDir(distro)
        if (!rootfs.exists()) {
            throw IOException("Linux rootfs is missing. Please install or repair Linux first.")
        }
        if (job.resumedFromStage != null) {
            EnvironmentCoordinator.appendLog(
                "OPENCODE",
                "Resuming OpenCode install job ${job.jobId} from stage ${job.resumedFromStage} (skipping ${job.completedStages.size} completed stage(s)).",
            )
        }

        // 1. Check Architecture
        val openCodeArch = installStateMachine.runStage(
            job = job,
            stage = OpenCodeStage.CHECK_ARCH.name,
            onSkipped = {
                val arch = when {
                    android.os.Build.SUPPORTED_ABIS.any { it.contains("arm64", ignoreCase = true) } -> "arm64"
                    android.os.Build.SUPPORTED_ABIS.any {
                        it.contains("armeabi-v7a", ignoreCase = true) || it.equals("armeabi", ignoreCase = true)
                    } -> "arm"
                    else -> "x64"
                }
                EnvironmentCoordinator.updateOpenCodeStage(OpenCodeStage.CHECK_ARCH, StageStatus.DONE, "Resumed ($arch)")
                arch
            },
        ) {
            EnvironmentCoordinator.updateOpenCodeStage(OpenCodeStage.CHECK_ARCH, StageStatus.RUNNING, "Running uname -m…")
            val archRes = prootRunner.runCommand(
                distro = distro,
                guestCommand = listOf("/bin/sh", "-c", "uname -m"),
                onLine = { EnvironmentCoordinator.appendLog("ARCH", it) },
                onProcessStarted = onActiveProcessChanged,
            )
            if (archRes.exitCode != 0) throw IOException("Failed reading guest architecture: ${archRes.output}")
            val guestArch = archRes.output.trim()
            val mappedArch = when (guestArch) {
                "aarch64", "arm64" -> "arm64"
                "armv7l", "armv7", "armhf", "arm" -> "arm"
                "x86_64", "amd64" -> "x64"
                else -> throw IOException("Unsupported Linux architecture for OpenCode: $guestArch")
            }
            EnvironmentCoordinator.updateOpenCodeStage(OpenCodeStage.CHECK_ARCH, StageStatus.DONE, guestArch)
            mappedArch
        }

        // OpenCode publishes no 32-bit ARM build: fail fast with a clear message instead of
        // installing dependencies and then failing at download. Linux itself remains usable.
        if (openCodeArch == "arm") {
            throw IOException(
                "OpenCode does not publish a 32-bit ARM (armv7) build for v${OpenCodeReleaseVerifier.PINNED_VERSION}, " +
                    "so the AI agent server cannot run on this device. The Linux terminal, editor and files remain available.",
            )
        }

        // 2. Check Compatibility (glibc vs musl)
        val libc = installStateMachine.runStage(
            job = job,
            stage = OpenCodeStage.COMPATIBILITY.name,
            onSkipped = {
                val detected = if (File(rootfs, "etc/alpine-release").exists()) "musl" else "glibc"
                EnvironmentCoordinator.updateOpenCodeStage(OpenCodeStage.COMPATIBILITY, StageStatus.DONE, "Resumed (linux-$openCodeArch $detected)")
                detected
            },
        ) {
            EnvironmentCoordinator.updateOpenCodeStage(OpenCodeStage.COMPATIBILITY, StageStatus.RUNNING, "Checking libc…")
            val compatRes = prootRunner.runCommand(
                distro = distro,
                guestCommand = listOf("/bin/sh", "-c", "if [ -f /etc/alpine-release ]; then echo musl; elif ldd --version 2>&1 | grep -qi musl; then echo musl; else echo glibc; fi"),
                onLine = { EnvironmentCoordinator.appendLog("COMPAT", it) },
                onProcessStarted = onActiveProcessChanged,
            )
            val detected = compatRes.output.lineSequence().lastOrNull()?.trim().orEmpty().ifBlank { "glibc" }
            EnvironmentCoordinator.updateOpenCodeStage(OpenCodeStage.COMPATIBILITY, StageStatus.DONE, "linux-$openCodeArch ($detected)")
            detected
        }

        // 3. Install Dependencies
        installStateMachine.runStage(
            job = job,
            stage = OpenCodeStage.DEPENDENCIES.name,
            onSkipped = {
                EnvironmentCoordinator.updateOpenCodeStage(OpenCodeStage.DEPENDENCIES, StageStatus.DONE, "Resumed — dependencies ready")
            },
        ) {
            EnvironmentCoordinator.updateOpenCodeStage(OpenCodeStage.DEPENDENCIES, StageStatus.RUNNING, "Installing curl, ca-certificates, tar, bash…")
            updateNotification("Installing Linux dependencies for OpenCode…")
            val depCmd = if (distro.usesApt) {
                // Debian slim images do not guarantee libstdc++; OpenCode's Bun binary needs it.
                val extra = if (distro == LinuxDistro.DEBIAN_13) " libstdc++6" else ""
                "apt-get update && apt-get install -y --no-install-recommends curl ca-certificates tar bash git$extra"
            } else {
                "apk update && apk add --no-cache curl ca-certificates tar bash git libgcc libstdc++"
            }
            val depRes = prootRunner.runCommand(
                distro = distro,
                guestCommand = listOf("/bin/sh", "-c", depCmd),
                timeoutSeconds = 360L,
                onLine = { EnvironmentCoordinator.appendLog("DEPS", it) },
                onProcessStarted = onActiveProcessChanged,
            )
            if (depRes.exitCode != 0) {
                throw IOException("Dependency installation failed (exit ${depRes.exitCode}): ${depRes.output.takeLast(300)}")
            }
            EnvironmentCoordinator.updateOpenCodeStage(OpenCodeStage.DEPENDENCIES, StageStatus.DONE, "curl, tar, bash, git ready")
        }

        // 4. Download OpenCode
        var downloadedArchive: File? = null
        installStateMachine.runStage(
            job = job,
            stage = OpenCodeStage.DOWNLOAD.name,
            onSkipped = {
                val targetSuffix = if (libc == "musl") "linux-$openCodeArch-musl" else "linux-$openCodeArch"
                downloadedArchive = File(
                    context.cacheDir,
                    "downloads/opencode-dl/opencode-$targetSuffix.tar.gz",
                ).takeIf { it.exists() }
                EnvironmentCoordinator.updateOpenCodeStage(
                    OpenCodeStage.DOWNLOAD,
                    StageStatus.DONE,
                    detail = "Resumed — verified download",
                    measuredFraction = 1f,
                )
            },
        ) { updateBytesDone ->
            if (allowUnverifiedInstall) {
                EnvironmentCoordinator.appendLog(
                    "OPENCODE",
                    "WARNING: User explicitly opted into unverified OpenCode install script (curl | bash).",
                    isError = false,
                )
                EnvironmentCoordinator.updateOpenCodeStage(
                    OpenCodeStage.DOWNLOAD,
                    StageStatus.DONE,
                    detail = "User-confirmed unverified script",
                    measuredFraction = 1f,
                )
            } else {
                // Never reuse an existing guest binary on the strength of its --version
                // output: the binary is guest-writable, so anything in the guest could
                // have replaced it with a program that merely prints the pinned version
                // (and probing it executes that untrusted code). Always install from the
                // SHA-256-verified archive, even though that can mean re-downloading
                // it on a reinstall/repair through this pipeline.
                EnvironmentCoordinator.updateOpenCodeStage(
                    OpenCodeStage.DOWNLOAD,
                    StageStatus.RUNNING,
                    "Downloading pinned OpenCode v${OpenCodeReleaseVerifier.PINNED_VERSION}…",
                )
                updateNotification("Downloading pinned OpenCode v${OpenCodeReleaseVerifier.PINNED_VERSION}…")
                var lastBytes = 0L
                val (release, localArchive) = downloadAndVerifyPinnedOpenCodeArchive(
                    openCodeArch = openCodeArch,
                    libc = libc,
                    onProgress = { p ->
                        EnvironmentCoordinator.updateOpenCodeStage(
                            OpenCodeStage.DOWNLOAD,
                            StageStatus.RUNNING,
                            detail = p.formattedSummary(),
                            measuredFraction = p.fraction,
                        )
                        if (p.bytesDownloaded - lastBytes >= 524_288L) {
                            lastBytes = p.bytesDownloaded
                            kotlinx.coroutines.runBlocking { updateBytesDone(p.bytesDownloaded) }
                        }
                    },
                    onLog = { EnvironmentCoordinator.appendLog("OPENCODE-DL", it) },
                )
                downloadedArchive = localArchive
                updateBytesDone(localArchive.length())
                EnvironmentCoordinator.updateOpenCodeStage(
                    OpenCodeStage.DOWNLOAD,
                    StageStatus.DONE,
                    detail = "v${release.version} SHA-256 verified (${DevicePreflightChecker.formatBytes(localArchive.length())})",
                    measuredFraction = 1f,
                )
            }
        }

        // 5. Install OpenCode (host-side from the verified archive; guest script only
        //    for the explicit user-confirmed unverified option)
        installStateMachine.runStage(
            job = job,
            stage = OpenCodeStage.INSTALL.name,
            onSkipped = {
                EnvironmentCoordinator.updateOpenCodeStage(OpenCodeStage.INSTALL, StageStatus.DONE, "Resumed — /root/.opencode/bin/opencode")
            },
        ) {
            EnvironmentCoordinator.updateOpenCodeStage(OpenCodeStage.INSTALL, StageStatus.RUNNING, "Installing verified OpenCode binary…")
            updateNotification("Installing OpenCode inside Linux…")

            if (allowUnverifiedInstall) {
                val installRes = prootRunner.runCommand(
                    distro = distro,
                    guestCommand = listOf("/bin/bash", "-c", "curl -fsSL https://opencode.ai/v2/install | bash"),
                    timeoutSeconds = 300L,
                    onLine = { EnvironmentCoordinator.appendLog("INSTALL", it) },
                    onProcessStarted = onActiveProcessChanged,
                )
                if (installRes.exitCode != 0) {
                    throw IOException("OpenCode installation failed (exit ${installRes.exitCode}): ${installRes.output.takeLast(300)}")
                }
            } else {
                val archiveFile = downloadedArchive?.takeIf { it.exists() }
                    ?: downloadAndVerifyPinnedOpenCodeArchive(
                        openCodeArch = openCodeArch,
                        libc = libc,
                        onProgress = {},
                        onLog = { EnvironmentCoordinator.appendLog("OPENCODE-DL", it) },
                    ).second
                installVerifiedOpenCodeArchive(
                    archiveFile = archiveFile,
                    rootfs = rootfs,
                    onLog = { EnvironmentCoordinator.appendLog("INSTALL", it) },
                )
            }
            EnvironmentCoordinator.updateOpenCodeStage(OpenCodeStage.INSTALL, StageStatus.DONE, "/root/.opencode/bin/opencode")
        }

        // 6. Configure PATH (idempotent)
        installStateMachine.runStage(
            job = job,
            stage = OpenCodeStage.CONFIGURE_PATH.name,
            onSkipped = {
                EnvironmentCoordinator.updateOpenCodeStage(OpenCodeStage.CONFIGURE_PATH, StageStatus.DONE, "Resumed — /root/.opencode/bin")
            },
        ) {
            EnvironmentCoordinator.updateOpenCodeStage(OpenCodeStage.CONFIGURE_PATH, StageStatus.RUNNING, "Updating shell PATH…")
            val pathRes = prootRunner.runCommand(
                distro = distro,
                guestCommand = listOf(
                    "/bin/sh",
                    "-c",
                    """
                    ln -sf /root/.opencode/bin/opencode /usr/local/bin/opencode
                    grep -q '.opencode/bin' /root/.bashrc 2>/dev/null || echo 'export PATH="/root/.opencode/bin:${'$'}PATH"' >> /root/.bashrc
                    grep -q '.opencode/bin' /root/.profile 2>/dev/null || echo 'export PATH="/root/.opencode/bin:${'$'}PATH"' >> /root/.profile
                    """.trimIndent(),
                ),
                onLine = { EnvironmentCoordinator.appendLog("PATH", it) },
                onProcessStarted = onActiveProcessChanged,
            )
            if (pathRes.exitCode != 0) throw IOException("PATH setup failed: ${pathRes.output}")
            EnvironmentCoordinator.updateOpenCodeStage(OpenCodeStage.CONFIGURE_PATH, StageStatus.DONE, "/root/.opencode/bin")
        }

        // 7. Configure Directories (idempotent)
        installStateMachine.runStage(
            job = job,
            stage = OpenCodeStage.CONFIGURE_DIRS.name,
            onSkipped = {
                EnvironmentCoordinator.updateOpenCodeStage(OpenCodeStage.CONFIGURE_DIRS, StageStatus.DONE, "Resumed — ~/.config/opencode")
            },
        ) {
            EnvironmentCoordinator.updateOpenCodeStage(OpenCodeStage.CONFIGURE_DIRS, StageStatus.RUNNING, "Creating config directories…")
            val dirRes = prootRunner.runCommand(
                distro = distro,
                guestCommand = listOf("/bin/sh", "-c", "mkdir -p /root/.config/opencode /root/workspace && ls -d /root/.config/opencode /root/workspace"),
                onLine = { EnvironmentCoordinator.appendLog("DIRS", it) },
                onProcessStarted = onActiveProcessChanged,
            )
            if (dirRes.exitCode != 0) throw IOException("Config directory creation failed: ${dirRes.output}")
            prefsRepo.ensureBundledAgentsSeeded()
            val installPrefs = prefsRepo.getSnapshot()
            val rootfsDir = prootRunner.rootfsDir(distro)
            if (rootfsDir.exists()) {
                val providerRepo = com.infinitycode.data.ProviderRepository(
                    com.infinitycode.data.db.InfinityDatabase.getInstance(context).providerDao()
                )
                openCodeClient.writeOpenCodeConfig(
                    rootfsDir = rootfsDir,
                    providers = providerRepo.getAll(),
                    customAgents = installPrefs.customAgents,
                )
            }
            EnvironmentCoordinator.updateOpenCodeStage(OpenCodeStage.CONFIGURE_DIRS, StageStatus.DONE, "~/.config/opencode")
        }

        // 8. Verify Executable (with explicit Alpine/musl diagnostic guidance if musl execution fails)
        val realVersion = installStateMachine.runStage(
            job = job,
            stage = OpenCodeStage.VERIFY_EXEC.name,
            onSkipped = {
                val cachedVer = prefsRepo.getSnapshot().openCodeVersion.ifBlank { OpenCodeReleaseVerifier.PINNED_VERSION }
                EnvironmentCoordinator.updateOpenCodeStage(OpenCodeStage.VERIFY_EXEC, StageStatus.DONE, cachedVer)
                cachedVer
            },
        ) {
            EnvironmentCoordinator.updateOpenCodeStage(OpenCodeStage.VERIFY_EXEC, StageStatus.RUNNING, "Running opencode --version…")
            val verRes = prootRunner.runCommand(
                distro = distro,
                guestCommand = listOf("/bin/sh", "-c", "/root/.opencode/bin/opencode --version"),
                timeoutSeconds = 45L,
                onLine = { EnvironmentCoordinator.appendLog("VERSION", it) },
                onProcessStarted = onActiveProcessChanged,
            )
            val detectedVersion = verRes.output.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            if (verRes.exitCode != 0 || detectedVersion.isBlank()) {
                throw IOException(
                    buildVerifyExecutableError(
                        distro = distro,
                        libc = libc,
                        exitCode = verRes.exitCode,
                        rawOutput = verRes.output,
                    )
                )
            }
            EnvironmentCoordinator.updateOpenCodeStage(OpenCodeStage.VERIFY_EXEC, StageStatus.DONE, detectedVersion)
            detectedVersion
        }

        // 9. Test Loopback Server Startup & Health Endpoint (with Watchdog enabled)
        installStateMachine.runStage(
            job = job,
            stage = OpenCodeStage.TEST_STARTUP.name,
            onSkipped = {
                EnvironmentCoordinator.updateOpenCodeStage(OpenCodeStage.TEST_STARTUP, StageStatus.DONE, "Resumed — healthy")
            },
        ) {
            EnvironmentCoordinator.updateOpenCodeStage(OpenCodeStage.TEST_STARTUP, StageStatus.RUNNING, "Starting 127.0.0.1:4096…")
            val startedHealthy = startOpenCodeServerAndVerify(distro, OpenCodeManagerEngine.DEFAULT_STARTUP_TIMEOUT_MS)
            val password = prefsRepo.ensureServerPassword()
            val healthyResponse = openCodeClient.checkHealth(password = password)
            if (!startedHealthy || !healthyResponse.healthy) {
                throw IOException(
                    "OpenCode loopback server did not become healthy within ${OpenCodeManagerEngine.DEFAULT_STARTUP_TIMEOUT_MS / 1000}s (${healthyResponse.endpoint}): ${healthyResponse.error ?: healthyResponse.rawBody.take(180)}"
                )
            }

            EnvironmentCoordinator.appendLog(
                "HEALTH",
                "GET http://127.0.0.1:4096${healthyResponse.endpoint} -> HTTP ${healthyResponse.httpCode} ${healthyResponse.rawBody}"
            )
            EnvironmentCoordinator.updateOpenCodeStage(
                OpenCodeStage.TEST_STARTUP,
                StageStatus.DONE,
                detail = "HTTP ${healthyResponse.httpCode} ${healthyResponse.endpoint} (${healthyResponse.version ?: "healthy"})",
            )
        }
        prefsRepo.markOpenCodeInstalled(realVersion)
        return realVersion
    }

    fun markCurrentOpenCodeStageFailed(error: String) {
        val running = EnvironmentCoordinator.sessionState.value.openCodeStages
            .firstOrNull { it.status == StageStatus.RUNNING }
        val stage = OpenCodeStage.entries.firstOrNull { it.name == running?.key } ?: OpenCodeStage.CHECK_ARCH
        EnvironmentCoordinator.updateOpenCodeStage(stage, StageStatus.FAILED, detail = error.take(140))
    }

    companion object {
        internal fun buildVerifyExecutableError(
            distro: LinuxDistro,
            libc: String,
            exitCode: Int,
            rawOutput: String,
        ): String {
            val detail = rawOutput.trim().takeLast(240)
            return if (distro == LinuxDistro.ALPINE_EXPERIMENTAL || libc.equals("musl", ignoreCase = true)) {
                "Experimental Alpine Linux (musl) could not run the OpenCode musl binary (exit $exitCode). " +
                    "Alpine/musl support is experimental and may fail due to upstream musl or PRoot compatibility limits. " +
                    "Switch to Ubuntu 24.04 LTS (glibc) in Linux Environment for reliable support." +
                    if (detail.isNotBlank()) " Output: $detail" else ""
            } else {
                "opencode --version failed (exit $exitCode): $detail"
            }
        }
    }
}
