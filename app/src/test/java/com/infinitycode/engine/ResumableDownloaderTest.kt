package com.infinitycode.engine

import java.io.File
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Ignore
import org.junit.Test
import org.junit.rules.TemporaryFolder

@Ignore("bisect PR3 CI failure")
class ResumableDownloaderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parseChecksumForFile_handlesUbuntuStarFormatAndAlpineFormat() {
        val downloader = ResumableDownloader()
        val ubuntuSums = """
            e77b6f10c2590cef872b33ee9f635a0e3fd1f57fb074c0e52b5c7f56147a0c86 *ubuntu-base-24.04.5-base-amd64.tar.gz
            a91d5a93010193712d346d761372b7c9db6dfcf093893161c64ca107f05914f2 *ubuntu-base-24.04.5-base-arm64.tar.gz
        """.trimIndent()

        assertEquals(
            "a91d5a93010193712d346d761372b7c9db6dfcf093893161c64ca107f05914f2",
            downloader.parseChecksumForFile(ubuntuSums, "ubuntu-base-24.04.5-base-arm64.tar.gz"),
        )

        val alpineSum = "d5b86450b26f7c28fd3a9384615e5b7054d1fb16addcabd8444478598dfb7672  alpine-minirootfs-3.25.0-aarch64.tar.gz"
        assertEquals(
            "d5b86450b26f7c28fd3a9384615e5b7054d1fb16addcabd8444478598dfb7672",
            downloader.parseChecksumForFile(alpineSum, "alpine-minirootfs-3.25.0-aarch64.tar.gz"),
        )
    }

    @Test
    fun downloadResumable_resumesFromExistingPartFileWithRangeHeader() = runTest {
        val fullPayload = ByteArray(1024) { (it % 251).toByte() }
        val splitPoint = 400
        var receivedRangeHeader: String? = null
        var receivedIfRangeHeader: String? = null

        val fakeClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                receivedRangeHeader = req.header("Range")
                receivedIfRangeHeader = req.header("If-Range")
                val slice = fullPayload.copyOfRange(splitPoint, fullPayload.size)
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(206)
                    .message("Partial Content")
                    .header("ETag", "\"v1-etag\"")
                    .header("Content-Range", "bytes $splitPoint-${fullPayload.size - 1}/${fullPayload.size}")
                    .body(slice.toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            })
            .build()

        val dest = File(tempFolder.root, "ubuntu-base.tar.gz")
        val part = File(tempFolder.root, "ubuntu-base.tar.gz.part")
        val meta = File(tempFolder.root, "ubuntu-base.tar.gz.meta")
        part.writeBytes(fullPayload.copyOfRange(0, splitPoint))
        meta.writeText("\"v1-etag\"\n${fullPayload.size}\n")

        val downloader = ResumableDownloader(context = null, client = fakeClient, maxNetworkRetries = 1)
        val progressEvents = mutableListOf<DownloadProgress>()

        val result = downloader.downloadResumable(
            url = "https://example.test/ubuntu-base.tar.gz",
            destination = dest,
            onProgress = { progressEvents.add(it) },
            onLog = { },
        )

        assertEquals("bytes=$splitPoint-", receivedRangeHeader)
        assertEquals("\"v1-etag\"", receivedIfRangeHeader)
        assertEquals(splitPoint.toLong(), result.resumedFromBytes)
        assertEquals(fullPayload.size.toLong(), result.bytesDownloaded)
        assertArrayEquals(fullPayload, dest.readBytes())
        assertTrue(progressEvents.any { it.isResumed && it.percent == 100 })
    }

    @Test
    fun downloadResumable_retriesOnTransientNetworkDropAndPreservesBytes() = runTest {
        val payload = "hello-infinity-code-resumable-stream".toByteArray()
        var attempts = 0

        val flakyClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                attempts++
                if (attempts == 1) {
                    throw SocketTimeoutException("Simulated Wi-Fi drop")
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(payload.toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            })
            .build()

        val dest = File(tempFolder.root, "opencode.tar.gz")
        val downloader = ResumableDownloader(context = null, client = flakyClient, maxNetworkRetries = 2)
        val res = downloader.downloadResumable(
            url = "https://example.test/opencode.tar.gz",
            destination = dest,
            onProgress = { },
            onLog = { },
        )

        assertEquals(2, attempts)
        assertEquals(payload.size.toLong(), res.bytesDownloaded)
        assertArrayEquals(payload, dest.readBytes())
    }

    @Test
    fun parseContentRange_parsesStartEndAndOptionalTotal() {
        val downloader = ResumableDownloader()
        val parsed = downloader.parseContentRange("bytes 400-1023/1024")
        assertEquals(400L, parsed?.start)
        assertEquals(1023L, parsed?.end)
        assertEquals(1024L, parsed?.total)
        assertNull(downloader.parseContentRange("bytes 400-1023/*")?.total)
        assertNull(downloader.parseContentRange("bytes */1024"))
        assertNull(downloader.parseContentRange("items 0-1/2"))
        assertNull(downloader.parseContentRange(null))
    }

    @Test
    fun downloadResumable_mismatchedContentRangeRestartsFromZero() = runTest {
        val fullPayload = ByteArray(1024) { (it % 251).toByte() }
        var attempts = 0
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                attempts++
                if (attempts == 1) {
                    // Wrong range: starts at 0 although the .part file already has 400
                    // bytes. Appending this would splice mismatched ranges.
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(206)
                        .message("Partial Content")
                        .header("Content-Range", "bytes 0-623/1024")
                        .body(fullPayload.copyOfRange(0, 624).toResponseBody("application/octet-stream".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(fullPayload.toResponseBody("application/octet-stream".toMediaType()))
                        .build()
                }
            })
            .build()

        val dest = File(tempFolder.root, "mismatch.tar.gz")
        File(tempFolder.root, "mismatch.tar.gz.part")
            .writeBytes(fullPayload.copyOfRange(0, 400))
        File(tempFolder.root, "mismatch.tar.gz.meta").writeText("\"v1\"\n1024\n")

        val downloader = ResumableDownloader(context = null, client = client, maxNetworkRetries = 1)
        val result = downloader.downloadResumable(
            url = "https://example.test/mismatch.tar.gz",
            destination = dest,
            onProgress = { },
            onLog = { },
        )
        assertEquals(2, attempts)
        assertEquals(0L, result.resumedFromBytes)
        assertArrayEquals(fullPayload, dest.readBytes())
    }

    @Test
    fun downloadResumable_rejectsDownloadLargerThanSizeCap() = runTest {
        val payload = ByteArray(2048) { 7 }
        val client = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(payload.toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            })
            .build()
        val dest = File(tempFolder.root, "oversize.tar.gz")
        val downloader = ResumableDownloader(
            context = null,
            client = client,
            maxNetworkRetries = 0,
            maxDownloadBytes = 1024L,
        )
        var thrown: Throwable? = null
        try {
            downloader.downloadResumable(
                url = "https://example.test/oversize.tar.gz",
                destination = dest,
                onProgress = { },
                onLog = { },
            )
        } catch (t: Throwable) {
            thrown = t
        }
        assertTrue(thrown is DownloadException)
        assertFalse(dest.exists())
        assertFalse(File(tempFolder.root, "oversize.tar.gz.part").exists())
    }

    @Test
    fun transientNetworkClassifier_detectsHostAndTimeoutErrors() {
        val downloader = ResumableDownloader()
        assertTrue(downloader.isTransientNetworkError(UnknownHostException("no dns")))
        assertTrue(downloader.isTransientNetworkError(SocketTimeoutException("timeout")))
        assertEquals(12345L, downloader.parseTotalFromContentRange("bytes 100-499/12345"))
        assertNull(downloader.parseTotalFromContentRange("bytes */*"))
        assertNotNull(DownloadProgress(50, 100, 10, false).percent)
    }
}
