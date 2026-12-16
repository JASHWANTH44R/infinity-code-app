package com.infinitycode.linux

import android.content.Context
import android.content.pm.PackageManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.infinitycode.data.db.InfinityDatabase
import com.infinitycode.data.db.InstallPipeline
import com.infinitycode.data.db.InstallStageStatus
import com.infinitycode.engine.InstallStateMachine
import com.infinitycode.engine.LaunchReconciliationReport
import com.infinitycode.engine.PersistedInstallReset
import com.infinitycode.engine.SafeTarGzExtractor
import com.infinitycode.engine.persistedReset
import com.infinitycode.model.LinuxDistro
import com.infinitycode.model.LinuxStage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPOutputStream
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InstallStateMachineTest {

    private lateinit var db: InfinityDatabase
    private lateinit var tempFilesDir: File
    private val distro = LinuxDistro.UBUNTU_24_04

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, InfinityDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        tempFilesDir = createTempDirectory("install_sm_test").toFile()
    }

    @After
    fun tearDown() {
        db.close()
        tempFilesDir.deleteRecursively()
    }

    @Test
    fun killMidDownload_relaunchReconcilesAndRerunsDownloadWithSameJobId() = runTest {
        val sm1 = InstallStateMachine(db.installStageDao(), tempFilesDir)
        val job1 = sm1.acquireOrResumeJob(InstallPipeline.LINUX, distro)

        // Simulate crash mid-DOWNLOAD: stage is marked RUNNING with partial bytes and never finishes.
        val crashErr = runCatching {
            sm1.runStage(
                job = job1,
                stage = LinuxStage.DOWNLOAD.name,
                onSkipped = {},
            ) { updateBytes ->
                updateBytes(4_096_000L)
                // Simulate sudden process kill leaving DB row in RUNNING state by bypassing catch
                // via direct DB inspection after we manually leave RUNNING below.
                throw IllegalStateException("process_killed_mid_download")
            }
        }
        assertTrue(crashErr.isFailure)
        // Force the row to RUNNING to simulate an abrupt SIGKILL before catch could run.
        db.installStageDao().updateStage(
            jobId = job1.jobId,
            stage = LinuxStage.DOWNLOAD.name,
            status = InstallStageStatus.RUNNING.id,
            attempt = 1,
            lastError = null,
            bytesDone = 4_096_000L,
            updatedAt = System.currentTimeMillis(),
        )

        // New process after crash
        val sm2 = InstallStateMachine(db.installStageDao(), tempFilesDir)
        val report = sm2.reconcileOnLaunch(
            distro = distro,
            persistedLinuxInstalled = false,
            persistedOpenCodeInstalled = false,
        )
        assertEquals(LinuxStage.DOWNLOAD.name, report.interruptedLinuxStage)
        assertEquals(job1.jobId, report.interruptedLinuxJobId)

        val resumed = sm2.acquireOrResumeJob(InstallPipeline.LINUX, distro)
        assertEquals(job1.jobId, resumed.jobId)
        assertEquals(LinuxStage.DOWNLOAD.name, resumed.resumedFromStage)
        assertTrue(resumed.completedStages.isEmpty())

        val executed = mutableListOf<String>()
        sm2.runStage(resumed, LinuxStage.DOWNLOAD.name, onSkipped = {}) { updateBytes ->
            executed.add(LinuxStage.DOWNLOAD.name)
            val archive = File(tempFilesDir, "downloads/${distro.archiveFileNameFor(com.infinitycode.model.DeviceArch.fromSupportedAbis(android.os.Build.SUPPORTED_ABIS.toList()))}")
            archive.parentFile?.mkdirs()
            archive.writeBytes(ByteArray(128) { 1 })
            updateBytes(archive.length())
        }
        assertEquals(listOf(LinuxStage.DOWNLOAD.name), executed)

        val row = db.installStageDao().getStage(resumed.jobId, LinuxStage.DOWNLOAD.name)
        assertEquals(InstallStageStatus.DONE.id, row?.status)
        assertEquals(2, row?.attempt)
        assertTrue(sm2.markerFile(InstallPipeline.LINUX, distro, LinuxStage.DOWNLOAD.name).exists())
    }

    @Test
    fun killMidExtraction_relaunchSkipsDownloadAndChecksumAndAtomicallyExtracts() = runTest {
        val archive = File(tempFilesDir, "downloads/${distro.archiveFileNameFor(com.infinitycode.model.DeviceArch.fromSupportedAbis(android.os.Build.SUPPORTED_ABIS.toList()))}")
        archive.parentFile?.mkdirs()
        writeSampleRootfsTarGz(archive)

        val sm1 = InstallStateMachine(db.installStageDao(), tempFilesDir)
        val job1 = sm1.acquireOrResumeJob(InstallPipeline.LINUX, distro)
        sm1.runStage(job1, LinuxStage.DOWNLOAD.name, onSkipped = {}) { it(archive.length()) }
        sm1.runStage(job1, LinuxStage.VERIFY_CHECKSUM.name, onSkipped = {}) {}

        // Simulate a stale partial temp dir and RUNNING EXTRACT row left by SIGKILL mid-extraction.
        val rootfs = File(tempFilesDir, distro.rootfsDirName)
        val staleTemp = File(tempFilesDir, "${distro.rootfsDirName}.tmp-crashed")
        staleTemp.mkdirs()
        File(staleTemp, "partial_file").writeText("corrupt")
        db.installStageDao().updateStage(
            jobId = job1.jobId,
            stage = LinuxStage.EXTRACT.name,
            status = InstallStageStatus.RUNNING.id,
            attempt = 1,
            lastError = null,
            bytesDone = 0L,
            updatedAt = System.currentTimeMillis(),
        )

        // New process relaunches
        val sm2 = InstallStateMachine(db.installStageDao(), tempFilesDir)
        val report = sm2.reconcileOnLaunch(distro, persistedLinuxInstalled = false, persistedOpenCodeInstalled = false)
        assertEquals(LinuxStage.EXTRACT.name, report.interruptedLinuxStage)

        val resumed = sm2.acquireOrResumeJob(InstallPipeline.LINUX, distro)
        assertEquals(job1.jobId, resumed.jobId)
        assertEquals(setOf(LinuxStage.DOWNLOAD.name, LinuxStage.VERIFY_CHECKSUM.name), resumed.completedStages)
        assertEquals(LinuxStage.EXTRACT.name, resumed.resumedFromStage)

        val executed = mutableListOf<String>()
        sm2.runStage(resumed, LinuxStage.DOWNLOAD.name, onSkipped = {}) { executed.add("DOWNLOAD") }
        sm2.runStage(resumed, LinuxStage.VERIFY_CHECKSUM.name, onSkipped = {}) { executed.add("VERIFY_CHECKSUM") }
        sm2.runStage(resumed, LinuxStage.EXTRACT.name, onSkipped = {}) {
            executed.add("EXTRACT")
            SafeTarGzExtractor.extractAtomically(
                tarGzFile = archive,
                destRoot = rootfs,
                jobId = resumed.jobId,
                onProgress = {},
                onLog = {},
            )
        }

        assertEquals(listOf("EXTRACT"), executed)
        assertFalse("Stale temp folder must be cleaned during atomic extract", staleTemp.exists())
        assertTrue(File(rootfs, "etc/os-release").exists())
        assertTrue(File(rootfs, SafeTarGzExtractor.EXTRACT_COMPLETE_MARKER).exists())
        assertEquals(InstallStageStatus.DONE.id, db.installStageDao().getStage(resumed.jobId, LinuxStage.EXTRACT.name)?.status)
    }

    @Test
    fun killMidConfigurationAndReboot_relaunchRerunsOnlyConfigureAndDownstream() = runTest {
        val archive = File(tempFilesDir, "downloads/${distro.archiveFileNameFor(com.infinitycode.model.DeviceArch.fromSupportedAbis(android.os.Build.SUPPORTED_ABIS.toList()))}")
        archive.parentFile?.mkdirs()
        writeSampleRootfsTarGz(archive)
        val rootfs = File(tempFilesDir, distro.rootfsDirName)

        val smBeforeReboot = InstallStateMachine(db.installStageDao(), tempFilesDir)
        val job1 = smBeforeReboot.acquireOrResumeJob(InstallPipeline.LINUX, distro)
        smBeforeReboot.runStage(job1, LinuxStage.DOWNLOAD.name, onSkipped = {}) { it(archive.length()) }
        smBeforeReboot.runStage(job1, LinuxStage.VERIFY_CHECKSUM.name, onSkipped = {}) {}
        smBeforeReboot.runStage(job1, LinuxStage.EXTRACT.name, onSkipped = {}) {
            SafeTarGzExtractor.extractAtomically(archive, rootfs, job1.jobId, {}, {})
        }
        // Simulate reboot mid-CONFIGURE_ENV
        db.installStageDao().updateStage(
            jobId = job1.jobId,
            stage = LinuxStage.CONFIGURE_ENV.name,
            status = InstallStageStatus.RUNNING.id,
            attempt = 1,
            lastError = null,
            bytesDone = 0L,
            updatedAt = System.currentTimeMillis(),
        )

        // After reboot: fresh state machine instance (no boot receiver required)
        val smAfterReboot = InstallStateMachine(db.installStageDao(), tempFilesDir)
        val report = smAfterReboot.reconcileOnLaunch(distro, persistedLinuxInstalled = false, persistedOpenCodeInstalled = false)
        assertEquals(LinuxStage.CONFIGURE_ENV.name, report.interruptedLinuxStage)
        assertFalse(report.hasAnyDiskMismatch)

        val resumed = smAfterReboot.acquireOrResumeJob(InstallPipeline.LINUX, distro)
        assertEquals(job1.jobId, resumed.jobId)
        assertEquals(
            setOf(LinuxStage.DOWNLOAD.name, LinuxStage.VERIFY_CHECKSUM.name, LinuxStage.EXTRACT.name),
            resumed.completedStages,
        )

        val executed = mutableListOf<String>()
        smAfterReboot.runStage(resumed, LinuxStage.DOWNLOAD.name, onSkipped = {}) { executed.add("DOWNLOAD") }
        smAfterReboot.runStage(resumed, LinuxStage.VERIFY_CHECKSUM.name, onSkipped = {}) { executed.add("VERIFY_CHECKSUM") }
        smAfterReboot.runStage(resumed, LinuxStage.EXTRACT.name, onSkipped = {}) { executed.add("EXTRACT") }
        smAfterReboot.runStage(resumed, LinuxStage.CONFIGURE_ENV.name, onSkipped = {}) {
            executed.add("CONFIGURE_ENV")
            File(rootfs, "etc").mkdirs()
            File(rootfs, "etc/resolv.conf").writeText("nameserver 1.1.1.1\n")
        }
        smAfterReboot.runStage(resumed, LinuxStage.FINALIZE.name, onSkipped = {}) { executed.add("FINALIZE") }
        smAfterReboot.runStage(resumed, LinuxStage.SMOKE_TEST.name, onSkipped = {}) { executed.add("SMOKE_TEST") }

        assertEquals(listOf("CONFIGURE_ENV", "FINALIZE", "SMOKE_TEST"), executed)
        assertTrue(smAfterReboot.hasRealLinuxRootfsOnDisk(distro))
    }

    @Test
    fun diskVsDbMismatch_isDetectedAndOffersRepairInsteadOfTrustingDb() = runTest {
        val sm = InstallStateMachine(db.installStageDao(), tempFilesDir)
        // Persisted state claims Linux & OpenCode are installed, yet filesDir is empty.
        val report = sm.reconcileOnLaunch(
            distro = distro,
            persistedLinuxInstalled = true,
            persistedOpenCodeInstalled = true,
        )
        assertTrue(report.linuxDiskMismatch)
        assertTrue(report.openCodeDiskMismatch)
        assertTrue(report.hasAnyDiskMismatch)
        assertNotNull(report.mismatchMessage)
        assertTrue(report.mismatchMessage!!.contains("Repair", ignoreCase = true))
    }

    @Test
    fun twoQuickStartTaps_createStrictlyOneJob() = runTest {
        val sm = InstallStateMachine(db.installStageDao(), tempFilesDir)
        val first = sm.acquireOrResumeJob(InstallPipeline.LINUX, distro, forceClean = false)
        val second = sm.acquireOrResumeJob(InstallPipeline.LINUX, distro, forceClean = false)

        assertFalse(first.joinedExistingActiveJob)
        assertTrue("Second rapid Start tap must join existing job", second.joinedExistingActiveJob)
        assertEquals(first.jobId, second.jobId)

        val distinctJobs = db.installStageDao().getDistinctJobIds(InstallPipeline.LINUX.id, distro.id)
        assertEquals(1, distinctJobs.size)
        assertEquals(first.jobId, distinctJobs.first())
    }

    @Test
    fun resolveInstalledDistro_keepsSelectedWhenItsRootfsIsPresent() {
        val resolved = InstallStateMachine.resolveInstalledDistro(LinuxDistro.ALPINE_EXPERIMENTAL) { true }
        assertEquals(LinuxDistro.ALPINE_EXPERIMENTAL, resolved)
    }

    @Test
    fun resolveInstalledDistro_selectedMissing_fallsBackToFirstInstalled() {
        // Ubuntu (selected) uninstalled; Alpine remains -> Alpine.
        assertEquals(
            LinuxDistro.ALPINE_EXPERIMENTAL,
            InstallStateMachine.resolveInstalledDistro(LinuxDistro.UBUNTU_24_04) {
                it == LinuxDistro.ALPINE_EXPERIMENTAL
            },
        )
        // Enum order preference: Debian before Alpine when both are present.
        assertEquals(
            LinuxDistro.DEBIAN_13,
            InstallStateMachine.resolveInstalledDistro(LinuxDistro.UBUNTU_24_04) { it != LinuxDistro.UBUNTU_24_04 },
        )
    }

    @Test
    fun resolveInstalledDistro_nonePresent_returnsSelectedUnchanged() {
        assertEquals(
            LinuxDistro.UBUNTU_24_04,
            InstallStateMachine.resolveInstalledDistro(LinuxDistro.UBUNTU_24_04) { false },
        )
    }

    @Test
    fun manifestDeclaresWakeLockPermissions() {
        // Regression: REA installs crashed the process with SecurityException because
        // WAKE_LOCK was missing from the manifest while wake locks were acquired.
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pkgInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS,
        )
        val perms = pkgInfo.requestedPermissions.orEmpty().toSet()
        assertTrue(perms.contains(android.Manifest.permission.WAKE_LOCK))
        assertTrue(perms.contains(android.Manifest.permission.ACCESS_WIFI_STATE))
    }

    @Test
    fun manifestDoesNotRegisterBootCompletedReceiver() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pkgInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_RECEIVERS,
        )
        val receivers = pkgInfo.receivers.orEmpty()
        assertFalse(
            "App must not rely on boot receivers for install resume",
            receivers.any { it.name.contains("Boot", ignoreCase = true) },
        )
    }

    @Test
    fun persistedResetMappingCoversAllMismatchCombinations() {
        assertEquals(
            PersistedInstallReset.NONE,
            LaunchReconciliationReport().persistedReset,
        )
        assertEquals(
            PersistedInstallReset.OPENCODE_ONLY,
            LaunchReconciliationReport(openCodeDiskMismatch = true).persistedReset,
        )
        assertEquals(
            PersistedInstallReset.LINUX_AND_OPENCODE,
            LaunchReconciliationReport(linuxDiskMismatch = true).persistedReset,
        )
        // Linux gone implies its OpenCode binary is gone too: Linux reset wins.
        assertEquals(
            PersistedInstallReset.LINUX_AND_OPENCODE,
            LaunchReconciliationReport(
                linuxDiskMismatch = true,
                openCodeDiskMismatch = true,
            ).persistedReset,
        )
    }

    @Test
    fun reconcileOnLaunch_missingOpenCodeBinaryOnly_resetsOpenCodeOnly() = runTest {
        // Rootfs present (bin/sh) but the OpenCode binary was never installed into this
        // distro (e.g. it lives in another distro's rootfs): only the OpenCode claim is stale.
        val sh = File(tempFilesDir, "${distro.rootfsDirName}/bin/sh")
        sh.parentFile?.mkdirs()
        sh.writeText("#!/bin/sh\n")

        val sm = InstallStateMachine(db.installStageDao(), tempFilesDir)
        val report = sm.reconcileOnLaunch(
            distro = distro,
            persistedLinuxInstalled = true,
            persistedOpenCodeInstalled = true,
        )

        assertFalse(report.linuxDiskMismatch)
        assertTrue(report.openCodeDiskMismatch)
        assertEquals(PersistedInstallReset.OPENCODE_ONLY, report.persistedReset)
        assertTrue(report.mismatchMessage?.contains("missing on disk") == true)
    }

    @Test
    fun reconcileOnLaunch_missingRootfs_resetsLinuxAndOpenCode() = runTest {
        val sm = InstallStateMachine(db.installStageDao(), tempFilesDir)
        val report = sm.reconcileOnLaunch(
            distro = distro,
            persistedLinuxInstalled = true,
            persistedOpenCodeInstalled = true,
        )

        assertTrue(report.linuxDiskMismatch)
        assertTrue(report.openCodeDiskMismatch)
        assertEquals(PersistedInstallReset.LINUX_AND_OPENCODE, report.persistedReset)
    }

    @Test
    fun reconcileOnLaunch_everythingOnDisk_noReset() = runTest {
        val sh = File(tempFilesDir, "${distro.rootfsDirName}/bin/sh")
        sh.parentFile?.mkdirs()
        sh.writeText("#!/bin/sh\n")
        val bin = File(tempFilesDir, "${distro.rootfsDirName}/root/.opencode/bin/opencode")
        bin.parentFile?.mkdirs()
        bin.writeBytes(byteArrayOf(1, 2, 3))

        val sm = InstallStateMachine(db.installStageDao(), tempFilesDir)
        val report = sm.reconcileOnLaunch(
            distro = distro,
            persistedLinuxInstalled = true,
            persistedOpenCodeInstalled = true,
        )

        assertFalse(report.hasAnyDiskMismatch)
        assertEquals(PersistedInstallReset.NONE, report.persistedReset)
        assertEquals(null, report.mismatchMessage)
    }

    private fun writeSampleRootfsTarGz(dest: File) {
        val tarBytes = ByteArrayOutputStream()
        addTarFile(tarBytes, "etc/os-release", "PRETTY_NAME=\"Ubuntu 24.04.5 LTS\"\n")
        addTarFile(tarBytes, "bin/sh", "#!/bin/sh\necho ok\n")
        // Two 512-byte zero blocks terminate a POSIX tar archive.
        tarBytes.write(ByteArray(1024))
        GZIPOutputStream(FileOutputStream(dest)).use { gz ->
            gz.write(tarBytes.toByteArray())
        }
    }

    private fun addTarFile(out: ByteArrayOutputStream, name: String, content: String) {
        val payload = content.toByteArray(StandardCharsets.UTF_8)
        val header = ByteArray(512)
        val nameBytes = name.toByteArray(StandardCharsets.UTF_8)
        System.arraycopy(nameBytes, 0, header, 0, nameBytes.size)
        writeOctal(header, 100, 8, 0b111_101_101L) // 0755
        writeOctal(header, 108, 8, 0L)
        writeOctal(header, 116, 8, 0L)
        writeOctal(header, 124, 12, payload.size.toLong())
        writeOctal(header, 136, 12, 1_700_000_000L)
        for (i in 148 until 156) header[i] = ' '.code.toByte()
        header[156] = '0'.code.toByte()
        "ustar\u000000".toByteArray(StandardCharsets.US_ASCII).copyInto(header, 257)
        val checksum = header.sumOf { it.toInt() and 0xFF }.toLong()
        writeOctal(header, 148, 7, checksum)
        header[155] = ' '.code.toByte()
        out.write(header)
        out.write(payload)
        val pad = (512 - (payload.size % 512)) % 512
        if (pad > 0) out.write(ByteArray(pad))
    }

    private fun writeOctal(buf: ByteArray, offset: Int, length: Int, value: Long) {
        val str = value.toString(8).padStart(length - 1, '0')
        for (i in 0 until (length - 1)) {
            buf[offset + i] = str[i].code.toByte()
        }
        buf[offset + length - 1] = 0
    }
}
