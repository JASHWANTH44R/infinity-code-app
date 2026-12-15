package com.infinitycode.rea

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaPlanningTest {

    @Test
    fun planOrdersDependenciesAndSkipsInstalledPieces() {
        val plan = ReaInstallPlanner.plan(setOf("rea"), emptySet(), ReaDistro.UBUNTU)
        assertEquals(listOf("base", "base-tools", "node", "rea"), plan.steps.map { it.id })
        assertEquals(0, plan.skippedInstalled.size)

        val skipped = ReaInstallPlanner.plan(
            selectedIds = setOf("node"),
            installedIds = setOf("base", "base-tools"),
            distro = ReaDistro.UBUNTU,
        )
        assertEquals(listOf("node"), skipped.steps.map { it.id })
        assertEquals(setOf("base", "base-tools"), skipped.skippedInstalled.toSet())
    }

    @Test
    fun optionalComponentPullsItsDependencies() {
        val plan = ReaInstallPlanner.plan(setOf("gdb"), setOf("base"), ReaDistro.UBUNTU)
        assertEquals(listOf("base-tools", "gdb"), plan.steps.map { it.id })
    }

    @Test
    fun craftAnythingIsIndependentOfRea() {
        val plan = ReaInstallPlanner.plan(setOf("craft"), emptySet(), ReaDistro.UBUNTU)
        assertEquals(listOf("craft"), plan.steps.map { it.id })
        assertEquals(ReaPinned.craftAnything.sizeBytes, plan.totalDownloadBytes)
    }

    @Test
    fun craftAnythingIsUnsupportedOnAlpine() {
        val plan = ReaInstallPlanner.plan(setOf("craft"), emptySet(), ReaDistro.ALPINE)
        assertTrue(plan.steps.isEmpty())
        assertEquals(listOf("craft"), plan.unsupportedForDistro)
    }

    @Test
    fun freeSpaceCheckRefusesWhenTooSmall() {
        assertTrue(ReaInstallPlanner.checkFreeSpace(100, 1_000).fits)
        val refused = ReaInstallPlanner.checkFreeSpace(1_000, 1_100)
        assertFalse(refused.fits)
        assertEquals(1_250, refused.requiredBytes)
    }

    @Test
    fun fileListValidationRejectsBadNamesTraversalOversizeAndBadHash() {
        val bad = ReaFileSafety.validateFileList(
            listOf(
                ReaFileEntry("../evil", 10, "a".repeat(64)),
                ReaFileEntry("ok.txt", 10, "not-a-hash"),
                ReaFileEntry("huge.bin", ReaFileSafety.MAX_FILE_BYTES + 1, "b".repeat(64)),
            ),
        )
        assertFalse(bad.valid)
        assertTrue(bad.errors.any { it.contains("unsafe file name") })
        assertTrue(bad.errors.any { it.contains("bad sha256") })
        assertTrue(bad.errors.any { it.contains("file too large") })

        val good = ReaFileSafety.validateFileList(listOf(ReaFileEntry("setup.sh", 10, "a".repeat(64))))
        assertTrue(good.valid)
    }

    @Test
    fun hashVerificationMixesMatchAndMismatch() {
        val good = "a".repeat(64)
        assertEquals(ReaFileSafety.HashVerdict.MATCH, ReaFileSafety.verifyHash(good, good.uppercase()))
        assertEquals(ReaFileSafety.HashVerdict.MISMATCH, ReaFileSafety.verifyHash(good, "b".repeat(64)))
    }

    @Test
    fun craftAssetSelectionByCpuAndLibc() {
        assertNotNull(CraftReleaseRules.selectAsset(DeviceCpu.AARCH64, DeviceLibc.GNU).asset)
        val musl = CraftReleaseRules.selectAsset(DeviceCpu.AARCH64, DeviceLibc.MUSL)
        assertNull(musl.asset)
        assertTrue(musl.unavailableReason!!.contains("musl"))
        assertNull(CraftReleaseRules.selectAsset(DeviceCpu.X86_64, DeviceLibc.GNU).asset)
    }

    @Test
    fun reaFamiliesValidateAndBuildEnvironment() {
        val selection = ReaFamilySelection(
            families = setOf("android", "native"),
            outputSchemaProfile = "compact",
            maxResponseBytes = 12L * 1024L * 1024L,
        )
        assertTrue(ReaFamilyRules.validate(selection).isEmpty())
        val env = ReaFamilyRules.buildEnvironment(selection)
        assertEquals("native,android", env["REA_MCP_TOOL_FAMILIES"])
        assertEquals("compact", env["REA_MCP_OUTPUT_SCHEMA_PROFILE"])
        assertEquals((12L * 1024L * 1024L).toString(), env["REA_MCP_MAX_RESPONSE_BYTES"])

        val all = ReaFamilyRules.buildEnvironment(ReaFamilySelection())
        assertFalse(all.containsKey("REA_MCP_TOOL_FAMILIES"))
        assertEquals("off", all["REA_MCP_OUTPUT_SCHEMA_PROFILE"])

        assertTrue(ReaFamilyRules.validate(ReaFamilySelection(families = setOf("bogus"))).isNotEmpty())
        assertTrue(ReaFamilyRules.validate(ReaFamilySelection(outputSchemaProfile = "full")).isNotEmpty())
        assertTrue(ReaFamilyRules.validate(ReaFamilySelection(maxResponseBytes = 1)).isNotEmpty())
    }

    @Test
    fun tokenEstimateDirectIsLargerThanOnDemandAndCompactAddsCost() {
        val all = ReaFamilySelection(families = emptySet())
        val direct = ReaFamilyRules.estimateContextTokens(all, ReaMode.DIRECT)
        val onDemand = ReaFamilyRules.estimateContextTokens(all, ReaMode.ON_DEMAND)
        assertTrue(direct > onDemand)
        val compact = ReaFamilyRules.estimateContextTokens(all.copy(outputSchemaProfile = "compact"), ReaMode.DIRECT)
        assertTrue(compact > direct)
        val fewer = ReaFamilyRules.estimateContextTokens(
            ReaFamilySelection(families = setOf("direct")), ReaMode.DIRECT,
        )
        assertTrue(fewer < direct)
    }

    @Test
    fun selectionFileMergeKeepsUnknownKeys() {
        val existing = "customKey=keepMe\nfamilies=android\nprofile=off\n"
        val merged = ReaSelectionFile.merge(existing, ReaFamilySelection(families = setOf("native")))
        assertTrue(merged.contains("customKey=keepMe"))
        assertTrue(merged.contains("families=native"))
        assertFalse(merged.contains("families=android"))
    }

    @Test
    fun doctorParsing() {
        val ok = DoctorParser.parseRea("""{"ok":true,"missing":[]}""")
        assertTrue(ok.ok)
        assertTrue(ok.missing.isEmpty())

        val missing = DoctorParser.parseRea("""{"ok":false,"missing":["jadx","apktool"]}""")
        assertFalse(missing.ok)
        assertEquals(listOf("jadx", "apktool"), missing.missing)

        val failed = DoctorParser.parseRea("""{"ok":false}""")
        assertTrue(failed.failed)

        assertTrue(DoctorParser.parseCraft("doctor: ok, all engines ready").ok)
        assertFalse(DoctorParser.parseCraft("missing: adb").missing.isEmpty())
        assertTrue(DoctorParser.parseCraft("failed: cannot start engine").failed)
    }

    @Test
    fun skillValidationRejectsTraversalAndOversize() {
        val pinned = SkillSafety.pinnedReaSkill()
        assertTrue(SkillSafety.validate(pinned).valid)

        val traversal = pinned.copy(files = pinned.files + SkillFile("../escape.md", 10, "a".repeat(64)))
        assertFalse(SkillSafety.validate(traversal).valid)

        val oversize = pinned.copy(files = pinned.files + SkillFile("big.md", SkillSafety.MAX_FILE_BYTES + 1, "a".repeat(64)))
        assertFalse(SkillSafety.validate(oversize).valid)
    }

    @Test
    fun wakeLockIsReleasedOnSuccessAndFailure() {
        var acquired = 0
        var released = 0
        val lock = object : ReaWakeLock {
            override fun acquire() { acquired++ }
            override fun release() { released++ }
        }
        ReaTaskRunner.runWithWakeLock(lock) { 42 }
        assertEquals(1, acquired)
        assertEquals(1, released)

        runCatching {
            ReaTaskRunner.runWithWakeLock(lock) { error("boom") }
        }
        assertEquals(2, acquired)
        assertEquals(2, released)
    }
}