package com.infinitycode.browser

import com.infinitycode.model.DeviceArch
import com.infinitycode.model.LinuxDistro
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BloodBrowserSpecTest {

    @Test
    fun pinnedArm64AssetHasValidSha256() {
        val asset = BloodBrowserSpec.arm64Asset()
        assertEquals("0.1.14", asset.version)
        assertEquals("blood-browser-linux-arm64.gz", asset.assetName)
        assertTrue(asset.downloadUrl.startsWith("https://github.com/context-dot-dev/blood-browser/releases/download/"))
        assertTrue(BloodBrowserSpec.isValidSha256(asset.expectedSha256))
        assertTrue(BloodBrowserSpec.matchesSha256(asset.expectedSha256, asset.expectedSha256.uppercase()))
        assertFalse(BloodBrowserSpec.matchesSha256(asset.expectedSha256, "0".repeat(64)))
    }

    @Test
    fun compatibilityEnforcesArm64GlibcAndDotProduct() {
        val goodCpu = "processor\t: 0\nFeatures\t: fp asimd evtstrm aes asimddp\n"
        val oldCpu = "processor\t: 0\nFeatures\t: fp asimd evtstrm aes\n"

        assertTrue(BloodBrowserSpec.checkCompatibility(DeviceArch.ARM64, LinuxDistro.UBUNTU_24_04, goodCpu).supported)
        assertTrue(BloodBrowserSpec.checkCompatibility(DeviceArch.ARM64, LinuxDistro.DEBIAN_13, goodCpu).supported)
        assertFalse(BloodBrowserSpec.checkCompatibility(DeviceArch.ARM64, LinuxDistro.ALPINE_EXPERIMENTAL, goodCpu).supported)
        assertFalse(BloodBrowserSpec.checkCompatibility(DeviceArch.ARM64, LinuxDistro.UBUNTU_24_04, oldCpu).supported)
        assertFalse(BloodBrowserSpec.checkCompatibility(DeviceArch.ARMV7, LinuxDistro.UBUNTU_24_04, goodCpu).supported)
        assertFalse(BloodBrowserSpec.checkCompatibility(DeviceArch.UNKNOWN, LinuxDistro.UBUNTU_24_04, null).supported)
    }

    @Test
    fun validateTargetUrlAllowsOnlyHttpAndHttps() {
        assertEquals("https://example.com", BloodBrowserSpec.validateTargetUrl("  https://example.com  "))
        assertEquals("http://127.0.0.1:8080/test", BloodBrowserSpec.validateTargetUrl("http://127.0.0.1:8080/test"))
        assertThrowsIllegal { BloodBrowserSpec.validateTargetUrl("file:///etc/passwd") }
        assertThrowsIllegal { BloodBrowserSpec.validateTargetUrl("javascript:alert(1)") }
        assertThrowsIllegal { BloodBrowserSpec.validateTargetUrl("data:text/html,hi") }
        assertThrowsIllegal { BloodBrowserSpec.validateTargetUrl("https://example.com\nrm -rf /") }
        assertThrowsIllegal { BloodBrowserSpec.validateTargetUrl("   ") }
    }

    @Test
    fun buildGuestCommandQuotesArgumentsAndEnforcesScreenshotRoot() {
        val cmd = BloodBrowserSpec.buildGuestCommand(
            action = BloodBrowserAction.MARKDOWN,
            rawUrl = "https://example.com/a'b",
            noJs = true,
        )
        assertEquals(
            "'/opt/blood-browser/blood-browser' 'markdown' '--no-js' 'https://example.com/a'\"'\"'b'",
            cmd,
        )

        val evalCmd = BloodBrowserSpec.buildGuestCommand(
            action = BloodBrowserAction.EVAL,
            rawUrl = "https://example.com",
            script = "document.title",
        )
        assertTrue(evalCmd.contains("'--script' 'document.title'"))

        val shotCmd = BloodBrowserSpec.buildGuestCommand(
            action = BloodBrowserAction.SCREENSHOT,
            rawUrl = "https://example.com",
            screenshotGuestPath = "/root/workspace/screenshots/page.png",
        )
        assertTrue(shotCmd.contains("'-o' '/root/workspace/screenshots/page.png'"))

        assertThrowsIllegal {
            BloodBrowserSpec.buildGuestCommand(
                action = BloodBrowserAction.SCREENSHOT,
                rawUrl = "https://example.com",
                screenshotGuestPath = "/etc/evil.png",
            )
        }
    }

    @Test
    fun buildMcpDraftCreatesLocalStdioEntry() {
        val draft = BloodBrowserSpec.buildMcpDraft()
        assertEquals("blood-browser", draft.name)
        assertFalse(draft.remote)
        assertEquals("/usr/local/bin/blood-browser mcp", draft.command)

        val filtered = BloodBrowserSpec.buildMcpDraft("tabs,tree")
        assertEquals("/usr/local/bin/blood-browser mcp --tools tabs,tree", filtered.command)
    }

    private fun assertThrowsIllegal(block: () -> Unit) {
        val failed = try {
            block()
            false
        } catch (_: IllegalArgumentException) {
            true
        }
        assertTrue("Expected IllegalArgumentException", failed)
    }
}
