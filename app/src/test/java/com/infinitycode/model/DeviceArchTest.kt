package com.infinitycode.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceArchTest {

    @Test
    fun fromSupportedAbis_mapsArm64First() {
        assertEquals(DeviceArch.ARM64, DeviceArch.fromSupportedAbis(listOf("arm64-v8a")))
        assertEquals(
            DeviceArch.ARM64,
            DeviceArch.fromSupportedAbis(listOf("armeabi-v7a", "arm64-v8a")),
        )
        assertEquals(DeviceArch.ARM64, DeviceArch.fromSupportedAbis(listOf("ARM64-V8A")))
    }

    @Test
    fun fromSupportedAbis_maps32BitArm() {
        assertEquals(DeviceArch.ARMV7, DeviceArch.fromSupportedAbis(listOf("armeabi-v7a", "armeabi")))
        assertEquals(DeviceArch.ARMV7, DeviceArch.fromSupportedAbis(listOf("armeabi")))
    }

    @Test
    fun fromSupportedAbis_unknownForOtherAbis() {
        assertEquals(DeviceArch.UNKNOWN, DeviceArch.fromSupportedAbis(listOf("x86_64")))
        assertEquals(DeviceArch.UNKNOWN, DeviceArch.fromSupportedAbis(emptyList()))
    }

    @Test
    fun supportMatrix_linuxOnBothArmFamiliesOpenCodeOnlyOnArm64() {
        assertTrue(DeviceArch.ARM64.isLinuxSupported)
        assertTrue(DeviceArch.ARM64.isOpenCodeSupported)
        assertTrue(DeviceArch.ARMV7.isLinuxSupported)
        assertFalse(DeviceArch.ARMV7.isOpenCodeSupported)
        assertFalse(DeviceArch.UNKNOWN.isLinuxSupported)
        assertFalse(DeviceArch.UNKNOWN.isOpenCodeSupported)
    }

    @Test
    fun debianArchivesAndPinnedChecksumsPerArch() {
        assertEquals(
            "debian-trixie-aarch64-pd-v4.29.0.tar.xz",
            LinuxDistro.DEBIAN_13.archiveFileNameFor(DeviceArch.ARM64),
        )
        assertEquals(
            "debian-trixie-arm-pd-v4.29.0.tar.xz",
            LinuxDistro.DEBIAN_13.archiveFileNameFor(DeviceArch.ARMV7),
        )
        assertTrue(LinuxDistro.DEBIAN_13.downloadUrlFor(DeviceArch.ARMV7).contains("debian-trixie-arm-pd"))
        assertEquals(
            "3834a11cbc6496935760bdc20cca7e2c25724d0cd8f5e4926da8fd5ca1857918",
            LinuxDistro.DEBIAN_13.pinnedSha256For(DeviceArch.ARM64),
        )
        assertEquals(
            "99bcba87d8d1c66c0de06259ac0a270eb0a20f8b4af39beb0705d28846d78b90",
            LinuxDistro.DEBIAN_13.pinnedSha256For(DeviceArch.ARMV7),
        )
        // Ubuntu/Alpine publish checksum files instead of pinned hashes.
        assertNull(LinuxDistro.UBUNTU_24_04.pinnedSha256For(DeviceArch.ARMV7))
        assertNull(LinuxDistro.ALPINE_EXPERIMENTAL.pinnedSha256For(DeviceArch.ARMV7))
    }

    @Test
    fun distroPackageManagerAndShell() {
        assertTrue(LinuxDistro.UBUNTU_24_04.usesApt)
        assertTrue(LinuxDistro.DEBIAN_13.usesApt)
        assertFalse(LinuxDistro.ALPINE_EXPERIMENTAL.usesApt)
        assertEquals("apt", LinuxDistro.DEBIAN_13.packageManager)
        assertEquals("bash", LinuxDistro.DEBIAN_13.shellName)
        assertEquals("apk", LinuxDistro.ALPINE_EXPERIMENTAL.packageManager)
        assertEquals("ash", LinuxDistro.ALPINE_EXPERIMENTAL.shellName)
    }

    @Test
    fun distroArchivesPerArch() {
        assertEquals(
            "ubuntu-base-24.04.5-base-arm64.tar.gz",
            LinuxDistro.UBUNTU_24_04.archiveFileNameFor(DeviceArch.ARM64),
        )
        assertEquals(
            "ubuntu-base-24.04.5-base-armhf.tar.gz",
            LinuxDistro.UBUNTU_24_04.archiveFileNameFor(DeviceArch.ARMV7),
        )
        assertTrue(
            LinuxDistro.UBUNTU_24_04.downloadUrlFor(DeviceArch.ARMV7).contains("armhf"),
        )
        assertEquals(
            "alpine-minirootfs-3.25.0-armv7.tar.gz",
            LinuxDistro.ALPINE_EXPERIMENTAL.archiveFileNameFor(DeviceArch.ARMV7),
        )
        assertTrue(
            LinuxDistro.ALPINE_EXPERIMENTAL.downloadUrlFor(DeviceArch.ARMV7).contains("/armv7/"),
        )
        assertTrue(
            LinuxDistro.ALPINE_EXPERIMENTAL.checksumUrlFor(DeviceArch.ARMV7).contains("/armv7/"),
        )
        // Unknown arch falls back to the ARM64 defaults.
        assertEquals(
            LinuxDistro.UBUNTU_24_04.archiveFileName,
            LinuxDistro.UBUNTU_24_04.archiveFileNameFor(DeviceArch.UNKNOWN),
        )
    }

    private fun readyPreflight(
        isArm64: Boolean = false,
        arch: DeviceArch = DeviceArch.UNKNOWN,
        abis: List<String>,
    ) = DevicePreflight(
        supportedAbis = abis,
        isArm64 = isArm64,
        freeStorageBytes = 5_000L * 1024L * 1024L,
        requiredStorageBytes = LinuxDistro.UBUNTU_24_04.minFreeBytes,
        hasNetwork = true,
        hasExecutableProot = true,
        hasExecutableLoader = true,
        arch = arch,
    )

    @Test
    fun preflight_armv7IsNotBlockedButOpenCodeUnsupported() {
        val preflight = readyPreflight(arch = DeviceArch.ARMV7, abis = listOf("armeabi-v7a", "armeabi"))
        assertTrue(preflight.canInstall)
        assertFalse(preflight.openCodeSupported)
    }

    @Test
    fun preflight_unknownArchIsBlocked() {
        val preflight = readyPreflight(arch = DeviceArch.UNKNOWN, abis = listOf("x86_64"))
        assertFalse(preflight.canInstall)
        assertTrue(preflight.blockingReasons.any { it.contains("Unsupported CPU ABI") })
    }

    @Test
    fun preflight_legacyIsArm64OnlyConstructionStillPasses() {
        val preflight = readyPreflight(isArm64 = true, abis = listOf("arm64-v8a"))
        assertTrue(preflight.canInstall)
        assertTrue(preflight.openCodeSupported)
    }
}
