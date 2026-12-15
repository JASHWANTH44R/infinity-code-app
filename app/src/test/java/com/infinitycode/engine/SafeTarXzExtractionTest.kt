package com.infinitycode.engine

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream

/**
 * Verifies the installer's Debian path: `.tar.xz` archives whose whole filesystem sits inside a
 * single top-level directory (Termux PRoot-Distro layout) must extract to `/bin`, `/etc`, ... at
 * the rootfs root.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SafeTarXzExtractionTest {

    @Test
    fun extractAtomically_handlesXzArchiveWithSingleTopLevelDirectory() = runBlocking {
        val work = Files.createTempDirectory("infinity-xz-test").toFile()
        try {
            val content = "ID=debian\nPRETTY_NAME=\"Debian GNU/Linux 13 (trixie)\"\n"
            val tar = ByteArrayOutputStream().apply {
                write(tarHeader("debian-trixie-arm/", 0, '5'))
                write(tarHeader("debian-trixie-arm/etc/os-release", content.length.toLong(), '0'))
                write(content.toByteArray(Charsets.UTF_8))
                write(ByteArray(paddingFor(content.length)))
                write(ByteArray(1024))
            }.toByteArray()

            val xzBytes = ByteArrayOutputStream().use { out ->
                XZOutputStream(out, LZMA2Options()).use { it.write(tar) }
                out.toByteArray()
            }
            val archive = File(work, "debian-trixie-arm.tar.xz").apply { writeBytes(xzBytes) }
            val dest = File(work, "rootfs-debian-13")

            val result = SafeTarGzExtractor.extractAtomically(
                tarGzFile = archive,
                destRoot = dest,
                jobId = "xz-job",
                onProgress = {},
                onLog = {},
            )

            assertTrue(result.entriesExtracted >= 2)
            assertEquals(content, File(dest, "etc/os-release").readText())
            assertFalse(File(dest, "debian-trixie-arm").exists())
            assertTrue(File(dest, SafeTarGzExtractor.EXTRACT_COMPLETE_MARKER).exists())
            assertArrayEquals(
                byteArrayOf(0xFD.toByte(), 0x37, 0x7A, 0x58, 0x5A, 0x00),
                xzBytes.copyOfRange(0, 6),
            )
        } finally {
            work.deleteRecursively()
        }
    }

    private fun paddingFor(size: Int): Int {
        val rem = size % 512
        return if (rem == 0) 0 else 512 - rem
    }

    private fun tarHeader(name: String, size: Long, type: Char): ByteArray {
        val header = ByteArray(512)
        fun put(offset: Int, text: String) {
            text.toByteArray(Charsets.US_ASCII).copyInto(header, offset)
        }
        put(0, name)
        put(100, "0000755\u0000")
        put(108, "0000000\u0000")
        put(116, "0000000\u0000")
        put(124, String.format("%011o", size))
        put(136, String.format("%011o", 0))
        put(148, "        ")
        header[156] = type.code.toByte()
        put(257, "ustar")
        put(263, "00")
        var checksum = 0
        header.forEach { checksum += it.toInt() and 0xFF }
        put(148, String.format("%06o\u0000 ", checksum))
        return header
    }
}
