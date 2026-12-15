package com.infinitycode.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SafeTarGzExtractorTest {

    @Test
    fun sanitizeEntryPath_blocksPathTraversalAndNormalizesValidPaths() {
        assertNull(SafeTarGzExtractor.sanitizeEntryPath("../etc/passwd"))
        assertNull(SafeTarGzExtractor.sanitizeEntryPath("usr/../../etc/shadow"))
        assertNull(SafeTarGzExtractor.sanitizeEntryPath("."))
        assertNull(SafeTarGzExtractor.sanitizeEntryPath("./"))
        assertEquals("usr/bin/bash", SafeTarGzExtractor.sanitizeEntryPath("./usr/bin/bash"))
        assertEquals("etc/os-release", SafeTarGzExtractor.sanitizeEntryPath("/etc/os-release"))
    }

    @Test
    fun validateSafeRootfsSymlink_allowsInRootfsLinksAndBlocksEscapes() {
        // Legitimate Ubuntu usrmerge and relative library symlinks inside rootfs:
        SafeTarGzExtractor.validateSafeRootfsSymlink("bin", "usr/bin")
        SafeTarGzExtractor.validateSafeRootfsSymlink("usr/lib/aarch64-linux-gnu/libfoo.so", "libfoo.so.1")
        SafeTarGzExtractor.validateSafeRootfsSymlink("etc/mtab", "/proc/self/mounts")

        // Unsafe symlink traversing above rootfs root:
        var blocked = false
        try {
            SafeTarGzExtractor.validateSafeRootfsSymlink("usr/bin/evil", "../../../../data/data/secret")
        } catch (_: SecurityException) {
            blocked = true
        }
        assertEquals(true, blocked)
    }
}
