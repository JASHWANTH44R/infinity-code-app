package com.infinitycode.browser

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BloodBrowserInstallTest {

    @Test
    fun extractVerifiedGzipSucceedsEvenIfArchivePathIsUnlinkedWhileOpen() {
        val tempDir = createTempDirCompat("bb-extract-test")
        try {
            val payload = ByteArray(256 * 1024) { (it * 31 + 7).toByte() }
            val gzBytes = ByteArrayOutputStream().use { baos ->
                GZIPOutputStream(baos).use { it.write(payload) }
                baos.toByteArray()
            }
            val gzFile = File(tempDir, "blood-browser-linux-arm64.gz.part")
            val outBin = File(tempDir, "blood-browser")

            RandomAccessFile(gzFile, "rw").use { raf ->
                raf.write(gzBytes)
                // Simulate the exact POSIX race from v1.0.43: another actor deletes the path
                // after writing finishes and before extraction begins.
                assertTrue(gzFile.delete())
                assertFalse(gzFile.exists())

                val written = BloodBrowserManager.extractVerifiedGzip(raf, outBin, maxBytes = 1024L * 1024L)
                assertTrue(written == payload.size.toLong())
            }

            assertArrayEquals(payload, outBin.readBytes())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun extractVerifiedGzipEnforcesMaxBytesLimit() {
        val tempDir = createTempDirCompat("bb-limit-test")
        try {
            val payload = ByteArray(8192) { 0x42 }
            val gzBytes = ByteArrayOutputStream().use { baos ->
                GZIPOutputStream(baos).use { it.write(payload) }
                baos.toByteArray()
            }
            val gzFile = File(tempDir, "archive.gz.part")
            val outBin = File(tempDir, "out")

            var threw = false
            RandomAccessFile(gzFile, "rw").use { raf ->
                raf.write(gzBytes)
                try {
                    BloodBrowserManager.extractVerifiedGzip(raf, outBin, maxBytes = 1024L)
                } catch (_: IllegalStateException) {
                    threw = true
                }
            }
            assertTrue("Expected IllegalStateException when exceeding maxBytes", threw)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun cleanupStaleStagingRemovesOnlyTemporaryFilesAndPreservesBinary() {
        val installDir = createTempDirCompat("bb-cleanup-test")
        try {
            val finalBin = File(installDir, "blood-browser").apply { writeText("valid") }
            val legacyPart = File(installDir, "blood-browser-linux-arm64.gz.part").apply { writeText("part") }
            val legacyTmp = File(installDir, "blood-browser.tmp").apply { writeText("tmp") }
            val staleStaging = File(installDir, ".staging-1234").apply { mkdirs() }
            File(staleStaging, "nested").writeText("stale")

            BloodBrowserManager.cleanupStaleStaging(installDir, "blood-browser-linux-arm64.gz.part")

            assertTrue(finalBin.isFile)
            assertFalse(legacyPart.exists())
            assertFalse(legacyTmp.exists())
            assertFalse(staleStaging.exists())
        } finally {
            installDir.deleteRecursively()
        }
    }

    private fun createTempDirCompat(prefix: String): File =
        java.nio.file.Files.createTempDirectory(prefix).toFile()
}
