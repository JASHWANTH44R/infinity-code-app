package com.infinitycode.rea

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaCommandsTest {

    @Test
    fun nodeSelectionUsesOfficialArm64OnGlibcOnly() {
        val gnu = ReaNodeRelease.select(DeviceCpu.AARCH64, DeviceLibc.GNU)
        assertEquals("26.15.0", gnu?.version)
        assertTrue(gnu!!.assetName.endsWith("linux-arm64.tar.xz"))
        assertNull(ReaNodeRelease.select(DeviceCpu.AARCH64, DeviceLibc.MUSL))
        assertNull(ReaNodeRelease.select(DeviceCpu.X86_64, DeviceLibc.GNU))
    }

    @Test
    fun nodeExtractAndReaInstallCommandsAreExact() {
        val extract = ReaCommands.extractNode(ReaNodeRelease.pinned.assetName)
        assertTrue(extract.contains("tar -xJf ${ReaPaths.NODE_DIR}/${ReaNodeRelease.pinned.assetName}"))
        assertTrue(extract.contains("--strip-components=1"))
        assertTrue(extract.endsWith("${ReaPaths.NODE_BIN}/node --version"))

        val npm = ReaCommands.npmInstallRea("7.1.0")
        assertTrue(npm.contains("npm install -g --prefix ${ReaPaths.REA_NPM_PREFIX} rea-agents@7.1.0 --ignore-scripts"))
        assertTrue(npm.contains(ReaPaths.REA_WRAPPER))
        assertTrue(npm.contains("rea --version"))
    }

    @Test
    fun craftExtractAndDoctorCommandsAreExact() {
        val extract = ReaCommands.extractCraft("craft-anything-0.7.0-linux-aarch64.tar.gz")
        assertTrue(extract.contains("tar -xzf ${ReaPaths.CRAFT_DIR}/craft-anything-0.7.0-linux-aarch64.tar.gz"))
        assertTrue(extract.contains("chmod +x"))
        assertTrue(extract.contains(ReaPaths.CRAFT_BIN))
        assertEquals("craft-anything-cli doctor", ReaCommands.craftDoctor())
    }

    @Test
    fun reaSmokeTestSendsMcpInitialize() {
        val smoke = ReaCommands.reaMcpSmoke()
        assertTrue(smoke.contains("rea mcp"))
        assertTrue(smoke.contains("initialize"))
        assertTrue(smoke.contains("2024-11-05"))
    }

    @Test
    fun uninstallPathsCoverOurFoldersAndNeverAnalysisTools() {
        val all = ReaCommands.uninstallAll()
        ReaCommands.uninstallPaths().forEach { assertTrue("missing $it", all.contains(it)) }
        assertFalse(all.contains(ReaPaths.ANALYSIS_DIR))
        assertFalse(ReaCommands.uninstallRea().contains(ReaPaths.ANALYSIS_DIR))
        assertFalse(ReaCommands.uninstallCraft().contains(ReaPaths.ANALYSIS_DIR))
    }

    @Test
    fun hashMismatchDeletesTheDownload() {
        var deleted = false
        val verdict = ReaFileSafety.verifyAndDelete("a".repeat(64), "b".repeat(64)) { deleted = true }
        assertEquals(ReaFileSafety.HashVerdict.MISMATCH, verdict)
        assertTrue(deleted)

        deleted = false
        ReaFileSafety.verifyAndDelete("a".repeat(64), "a".repeat(64)) { deleted = true }
        assertFalse(deleted)
    }

    @Test
    fun craftToolsetsParserReadsDocumentedShapes() {
        val sample = """
            craft-anything-cli commands
            toolset: web
              web_fetch  Fetch a page
              web_dom    Inspect the DOM
            toolset: android
              apk_manifest  Read the manifest
            Native (toolset):
              native_symbols
        """.trimIndent()
        val toolsets = CraftToolsetsParser.parse(sample)
        assertEquals(listOf("web", "android", "native"), toolsets)
    }

    @Test
    fun doctorParsesRealRea71Shape() {
        val json = """
            {"healthy":false,"environment_healthy":false,"checks":[{"name":"node","ok":true},{"name":"host","ok":false}],
             "providerInspections":[{"id":"jadx","checks":[{"name":"configuration","ok":false,"code":"unsupported_host"}]}]}
        """.trimIndent()
        val report = DoctorParser.parseRea(json)
        assertFalse(report.ok)
        assertTrue(report.missing.contains("host"))
        assertTrue(report.missing.contains("configuration"))

        val healthy = DoctorParser.parseRea("""{"healthy":true,"environment_healthy":true,"checks":[]}""")
        assertTrue(healthy.ok)
        assertTrue(healthy.missing.isEmpty())
    }
}