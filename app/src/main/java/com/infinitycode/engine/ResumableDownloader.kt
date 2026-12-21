package com.infinitycode.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.StatFs
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Request

enum class DownloadFailureReason {
    NO_NETWORK,
    NETWORK_LOST,
    HTTP_ERROR,
    STORAGE_FULL,
    CHECKSUM_MISMATCH,
    IO_ERROR,
}

class DownloadException(
    val reason: DownloadFailureReason,
    override val message: String,
    val bytesSaved: Long = 0L,
    cause: Throwable? = null,
) : IOException(message, cause)

data class DownloadProgress(
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val bytesPerSecond: Long,
    val isResumed: Boolean,
    val retryAttempt: Int = 0,
) {
    /** Measured fraction in [0f, 1f], or null if Content-Length was not provided by the server. */
    val fraction: Float?
        get() = if (totalBytes > 0L) {
            (bytesDownloaded.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
        } else {
            null
        }

    /** Integer percentage [0, 100], or null when indeterminate. */
    val percent: Int?
        get() = fraction?.let { (it * 100f).toInt().coerceIn(0, 100) }

    val etaSeconds: Long?
        get() = if (totalBytes > 0L && bytesPerSecond > 0L && bytesDownloaded < totalBytes) {
            (totalBytes - bytesDownloaded) / bytesPerSecond
        } else {
            null
        }

    fun formattedSummary(): String {
        val dl = DevicePreflightChecker.formatBytes(bytesDownloaded)
        val base = if (totalBytes > 0L) {
            val tot = DevicePreflightChecker.formatBytes(totalBytes)
            val pct = percent ?: 0
            "$dl / $tot ($pct%)"
        } else {
            dl
        }
        val speedPart = if (bytesPerSecond > 0L) {
            " • ${DevicePreflightChecker.formatBytes(bytesPerSecond)}/s"
        } else {
            ""
        }
        return base + speedPart
    }
}

/**
 * Robust OkHttp download utility supporting:
 * - Resuming interrupted downloads via HTTP `Range` and `If-Range` ETag validation (persisted `.part` + `.meta`).
 * - Real-time measured progress (bytes, percentage, speed, ETA).
 * - Automatic transient network-loss retry with exponential backoff while preserving downloaded bytes.
 * - Pre-flight storage and network checks.
 * - Live upstream SHA-256 verification (Ubuntu `SHA256SUMS` / Alpine `.sha256`).
 */
class ResumableDownloader(
    private val context: Context? = null,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(false) // never downgrade https -> http
        .retryOnConnectionFailure(true)
        .build(),
    private val maxNetworkRetries: Int = 3,
    private val maxDownloadBytes: Long = MAX_DOWNLOAD_BYTES,
) {

    companion object {
        /** Hard ceiling for one archive download (rootfs/OpenCode archives are far smaller). */
        const val MAX_DOWNLOAD_BYTES: Long = 1L shl 30 // 1 GiB

        /** Ceiling for [fetchText] payloads (release metadata JSON). */
        const val MAX_TEXT_BYTES: Long = 4L shl 20 // 4 MiB

        /** Ceiling for upstream checksum files. */
        const val MAX_CHECKSUM_BYTES: Long = 1L shl 20 // 1 MiB

        private val CONTENT_RANGE_REGEX = Regex("bytes (\\d+)-(\\d+)/(\\d+|\\*)")
    }

    data class DownloadResult(
        val file: File,
        val bytesDownloaded: Long,
        val resumedFromBytes: Long,
    )

    private data class ResumeMeta(
        val etagOrLastMod: String,
        val totalBytes: Long,
        /** SHA-256 of the URL the .part file belongs to; blank in legacy meta files. */
        val urlHash: String = "",
    )

    suspend fun downloadResumable(
        url: String,
        destination: File,
        onProgress: (DownloadProgress) -> Unit,
        onLog: (String) -> Unit,
    ): DownloadResult {
        destination.parentFile?.mkdirs()
        val partFile = File(destination.parentFile, "${destination.name}.part")
        val metaFile = File(destination.parentFile, "${destination.name}.meta")

        // If a complete file already exists, reuse it and let checksum verify integrity.
        if (destination.exists() && destination.length() > 0L) {
            val size = destination.length()
            onProgress(DownloadProgress(size, size, 0L, isResumed = true))
            onLog("Existing archive found (${DevicePreflightChecker.formatBytes(size)}); skipping transfer and proceeding to checksum verification.")
            return DownloadResult(destination, size, size)
        }

        if (context != null && !isNetworkOnline(context)) {
            val saved = if (partFile.exists()) partFile.length() else 0L
            throw DownloadException(
                reason = DownloadFailureReason.NO_NETWORK,
                message = "No active internet connection. Connect to Wi-Fi or mobile data and tap Retry to resume" +
                    if (saved > 0L) " from ${DevicePreflightChecker.formatBytes(saved)}." else ".",
                bytesSaved = saved,
            )
        }

        var attempt = 0
        var lastError: Throwable? = null

        while (attempt <= maxNetworkRetries) {
            currentCoroutineContext().ensureActive()
            try {
                return executeSingleAttempt(
                    url = url,
                    destination = destination,
                    partFile = partFile,
                    metaFile = metaFile,
                    attempt = attempt,
                    onProgress = onProgress,
                    onLog = onLog,
                )
            } catch (e: CancellationException) {
                // Keep .part and .meta intact so user can resume later!
                throw e
            } catch (e: DownloadException) {
                if (e.reason != DownloadFailureReason.NETWORK_LOST || attempt >= maxNetworkRetries) {
                    throw e
                }
                lastError = e
            } catch (e: IOException) {
                if (!isTransientNetworkError(e) || attempt >= maxNetworkRetries) {
                    val saved = if (partFile.exists()) partFile.length() else 0L
                    val reason = when {
                        isOutOfSpaceError(e) -> DownloadFailureReason.STORAGE_FULL
                        isTransientNetworkError(e) -> DownloadFailureReason.NETWORK_LOST
                        else -> DownloadFailureReason.IO_ERROR
                    }
                    throw DownloadException(
                        reason = reason,
                        message = buildActionableErrorMessage(reason, e, saved),
                        bytesSaved = saved,
                        cause = e,
                    )
                }
                lastError = e
            }

            attempt++
            val backoffMs = (1_500L shl (attempt - 1)).coerceAtMost(8_000L)
            val savedNow = if (partFile.exists()) partFile.length() else 0L
            onLog("Network interrupted (${lastError.message}). Saved ${DevicePreflightChecker.formatBytes(savedNow)}; retrying ($attempt/$maxNetworkRetries) in ${backoffMs / 1000.0}s…")
            delay(backoffMs)

            if (context != null && !isNetworkOnline(context)) {
                throw DownloadException(
                    reason = DownloadFailureReason.NO_NETWORK,
                    message = "Connection lost during download. ${DevicePreflightChecker.formatBytes(savedNow)} saved locally — reconnect and tap Retry to resume.",
                    bytesSaved = savedNow,
                    cause = lastError,
                )
            }
        }

        val saved = if (partFile.exists()) partFile.length() else 0L
        throw DownloadException(
            reason = DownloadFailureReason.NETWORK_LOST,
            message = "Download failed after $maxNetworkRetries retries (${lastError?.message}). ${DevicePreflightChecker.formatBytes(saved)} saved for resume.",
            bytesSaved = saved,
            cause = lastError,
        )
    }

    private suspend fun executeSingleAttempt(
        url: String,
        destination: File,
        partFile: File,
        metaFile: File,
        attempt: Int,
        onProgress: (DownloadProgress) -> Unit,
        onLog: (String) -> Unit,
    ): DownloadResult {
        var existingBytes = if (partFile.exists()) partFile.length() else 0L
        var savedMeta = readMeta(metaFile)
        if (existingBytes > 0L && savedMeta != null && savedMeta.urlHash.isNotBlank() &&
            savedMeta.urlHash != urlHash(url)
        ) {
            // The .part file is a prefix of a different URL's payload (e.g. the pinned
            // version changed); resuming it against this URL would splice two archives.
            onLog("Discarding partial download from a different URL; restarting from byte 0.")
            partFile.delete()
            metaFile.delete()
            existingBytes = 0L
            savedMeta = null
        }
        if (existingBytes > maxDownloadBytes) {
            onLog("Discarding oversized partial download; restarting from byte 0.")
            partFile.delete()
            metaFile.delete()
            existingBytes = 0L
            savedMeta = null
        }

        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", "InfinityCode-Android/1.0")
            .header("Accept-Encoding", "identity") // Preserve exact Content-Length for accurate byte percentages.

        if (existingBytes > 0L) {
            reqBuilder.header("Range", "bytes=$existingBytes-")
            if (savedMeta != null && savedMeta.etagOrLastMod.isNotBlank()) {
                reqBuilder.header("If-Range", savedMeta.etagOrLastMod)
            }
            onLog("Resuming transfer from ${DevicePreflightChecker.formatBytes(existingBytes)}…")
        } else {
            onLog("Downloading $url")
        }

        val call = client.newCall(reqBuilder.build())
        try {
            call.executeCancellable { response ->
                currentCoroutineContext().ensureActive()

                if (response.code == 416 && existingBytes > 0L) {
                    // Already complete or stale range — reset partial state cleanly.
                    if (savedMeta != null && savedMeta.totalBytes > 0L &&
                        existingBytes == savedMeta.totalBytes && existingBytes <= maxDownloadBytes
                    ) {
                        if (destination.exists()) destination.delete()
                        if (partFile.renameTo(destination)) {
                            metaFile.delete()
                            onProgress(DownloadProgress(existingBytes, existingBytes, 0L, isResumed = true))
                            return DownloadResult(destination, existingBytes, existingBytes)
                        }
                    }
                    partFile.delete()
                    metaFile.delete()
                    onLog("Server rejected Range offset (HTTP 416); restarting clean transfer from byte 0.")
                    return executeSingleAttempt(url, destination, partFile, metaFile, attempt, onProgress, onLog)
                }

                if (!response.isSuccessful && response.code != 206) {
                    throw DownloadException(
                        reason = DownloadFailureReason.HTTP_ERROR,
                        message = "Server returned HTTP ${response.code} (${response.message}) for $url",
                        bytesSaved = existingBytes,
                    )
                }

                val body = response.body ?: throw IOException("Server returned an empty response body.")
                val contentLength = body.contentLength()
                val contentRange = parseContentRange(response.header("Content-Range"))
                if (response.code == 206) {
                    // A 206 is only safe to append when its Content-Range starts exactly
                    // where our .part file ends and agrees with the recorded total.
                    // Anything else would silently splice mismatched byte ranges.
                    val rangeValid = existingBytes > 0L && contentRange != null &&
                        contentRange.start == existingBytes &&
                        contentRange.end >= contentRange.start &&
                        (contentRange.total == null || contentRange.total > contentRange.end) &&
                        (contentLength < 0L ||
                            contentLength == contentRange.end - contentRange.start + 1L) &&
                        (savedMeta == null || savedMeta.totalBytes <= 0L ||
                            contentRange.total == null || savedMeta.totalBytes == contentRange.total)
                    if (!rangeValid) {
                        if (existingBytes > 0L) {
                            partFile.delete()
                            metaFile.delete()
                            onLog("Server returned a mismatched Content-Range for resume; restarting clean transfer from byte 0.")
                            return executeSingleAttempt(url, destination, partFile, metaFile, attempt, onProgress, onLog)
                        }
                        throw DownloadException(
                            reason = DownloadFailureReason.HTTP_ERROR,
                            message = "Server returned HTTP 206 without a valid Content-Range for $url",
                            bytesSaved = 0L,
                        )
                    }
                }
                val isPartial = response.code == 206
                val totalBytes = when {
                    isPartial && contentRange?.total != null -> contentRange.total
                    isPartial && contentLength > 0L -> existingBytes + contentLength
                    isPartial && contentRange != null ->
                        existingBytes + (contentRange.end - contentRange.start + 1L)
                    contentLength > 0L -> contentLength
                    else -> -1L
                }
                if (totalBytes > maxDownloadBytes) {
                    partFile.delete()
                    metaFile.delete()
                    throw DownloadException(
                        reason = DownloadFailureReason.IO_ERROR,
                        message = "Download from $url is ${DevicePreflightChecker.formatBytes(totalBytes)}, " +
                            "larger than the ${DevicePreflightChecker.formatBytes(maxDownloadBytes)} safety limit; aborting.",
                        bytesSaved = 0L,
                    )
                }

                // Verify free disk space before writing remaining bytes.
                val remainingNeeded = if (totalBytes > 0L) (totalBytes - if (isPartial) existingBytes else 0L).coerceAtLeast(0L) else 0L
                if (remainingNeeded > 0L) {
                    val parentDir = destination.parentFile ?: destination
                    val available = runCatching { StatFs(parentDir.absolutePath).availableBytes }.getOrDefault(Long.MAX_VALUE)
                    if (available < remainingNeeded + 16L * 1024L * 1024L) {
                        throw DownloadException(
                            reason = DownloadFailureReason.STORAGE_FULL,
                            message = "Not enough storage space to finish download (${DevicePreflightChecker.formatBytes(available)} free, need ${DevicePreflightChecker.formatBytes(remainingNeeded)}).",
                            bytesSaved = existingBytes,
                        )
                    }
                }

                val validator = response.header("ETag") ?: response.header("Last-Modified") ?: ""
                writeMeta(metaFile, ResumeMeta(validator, totalBytes, urlHash(url)))

                if (!isPartial && existingBytes > 0L) {
                    onLog("Server sent HTTP 200 (full file or updated ETag); restarting from byte 0.")
                }

                var downloaded = if (isPartial) existingBytes else 0L
                val startTimeMs = System.currentTimeMillis()
                var lastReportMs = 0L
                var sessionBytes = 0L
                val buffer = ByteArray(64 * 1024)

                onProgress(DownloadProgress(downloaded, totalBytes, 0L, isResumed = isPartial, retryAttempt = attempt))

                FileOutputStream(partFile, isPartial).use { out ->
                    body.byteStream().use { input ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read == -1) break
                            // Bound the transfer even when the server sent no (or a lying)
                            // Content-Length: never write past the declared total or the
                            // hard size cap, so a hostile/broken endpoint cannot fill disk.
                            val byteLimit = if (totalBytes > 0L) {
                                minOf(totalBytes, maxDownloadBytes)
                            } else {
                                maxDownloadBytes
                            }
                            if (downloaded + read > byteLimit) {
                                partFile.delete()
                                metaFile.delete()
                                throw DownloadException(
                                    reason = DownloadFailureReason.IO_ERROR,
                                    message = "Download from $url exceeded its declared size / safety limit; aborting and discarding the partial file.",
                                    bytesSaved = 0L,
                                )
                            }
                            out.write(buffer, 0, read)
                            downloaded += read
                            sessionBytes += read

                            val now = System.currentTimeMillis()
                            if (now - lastReportMs >= 200L || (totalBytes > 0L && downloaded >= totalBytes)) {
                                lastReportMs = now
                                val elapsedMs = (now - startTimeMs).coerceAtLeast(1L)
                                val bps = (sessionBytes * 1000L) / elapsedMs
                                onProgress(
                                    DownloadProgress(
                                        bytesDownloaded = downloaded,
                                        totalBytes = totalBytes,
                                        bytesPerSecond = bps,
                                        isResumed = isPartial,
                                        retryAttempt = attempt,
                                    )
                                )
                            }
                        }
                        out.flush()
                    }
                }

                if (totalBytes > 0L && downloaded < totalBytes) {
                    throw DownloadException(
                        reason = DownloadFailureReason.NETWORK_LOST,
                        message = "Connection closed prematurely at ${DevicePreflightChecker.formatBytes(downloaded)} / ${DevicePreflightChecker.formatBytes(totalBytes)}.",
                        bytesSaved = downloaded,
                    )
                }

                val finalTotal = if (totalBytes > 0L) totalBytes else downloaded
                val elapsedMs = (System.currentTimeMillis() - startTimeMs).coerceAtLeast(1L)
                onProgress(
                    DownloadProgress(
                        bytesDownloaded = downloaded,
                        totalBytes = finalTotal,
                        bytesPerSecond = (sessionBytes * 1000L) / elapsedMs,
                        isResumed = isPartial,
                        retryAttempt = attempt,
                    )
                )

                if (destination.exists()) destination.delete()
                if (!partFile.renameTo(destination)) {
                    throw IOException("Failed to rename completed archive into ${destination.absolutePath}")
                }
                metaFile.delete()

                return DownloadResult(
                    file = destination,
                    bytesDownloaded = downloaded,
                    resumedFromBytes = if (isPartial) existingBytes else 0L,
                )
            }
        } catch (e: CancellationException) {
            call.cancel()
            throw e
        }
    }

    /**
     * Fetches official upstream SHA256SUMS (Ubuntu) or .sha256 (Alpine), extracts the expected hash
     * for [expectedFileName], computes SHA-256 of [archiveFile], and verifies an exact match.
     */
    suspend fun verifyOfficialSha256(
        checksumUrl: String,
        expectedFileName: String,
        archiveFile: File,
        onLog: (String) -> Unit,
    ): String {
        currentCoroutineContext().ensureActive()
        onLog("Fetching official checksum from $checksumUrl")

        val request = Request.Builder()
            .url(checksumUrl)
            .header("User-Agent", "InfinityCode-Android/1.0")
            .build()

        val checksumText = try {
            client.newCall(request).executeCancellable { response ->
                if (!response.isSuccessful) {
                    throw DownloadException(
                        reason = DownloadFailureReason.HTTP_ERROR,
                        message = "Failed to fetch official checksums (HTTP ${response.code}): ${response.message}",
                    )
                }
                response.body?.let { readTextCapped(it, MAX_CHECKSUM_BYTES, checksumUrl) }
                    ?: throw IOException("Empty checksum response from $checksumUrl")
            }
        } catch (e: DownloadException) {
            throw e
        } catch (e: IOException) {
            throw DownloadException(
                reason = if (isTransientNetworkError(e)) DownloadFailureReason.NETWORK_LOST else DownloadFailureReason.IO_ERROR,
                message = "Could not fetch official checksums: ${e.message}",
                cause = e,
            )
        }

        val expectedHash = parseChecksumForFile(checksumText, expectedFileName)
            ?: throw IOException("Checksum entry for '$expectedFileName' was not found in $checksumUrl")

        onLog("Expected SHA-256: $expectedHash")
        val actualHash = computeFileSha256(archiveFile)
        onLog("Computed SHA-256: $actualHash")

        if (!actualHash.equals(expectedHash, ignoreCase = true)) {
            archiveFile.delete()
            throw ChecksumMismatchException(expectedHash, actualHash)
        }
        return actualHash
    }

    /**
     * Verifies a hash that is pinned in the app (used when upstream publishes no checksum file).
     */
    suspend fun verifyPinnedSha256(
        expectedSha256: String,
        archiveFile: File,
        onLog: (String) -> Unit,
    ): String {
        currentCoroutineContext().ensureActive()
        onLog("Using pinned upstream SHA-256 for ${archiveFile.name}")
        val actualHash = computeFileSha256(archiveFile)
        onLog("Expected SHA-256: $expectedSha256")
        onLog("Computed SHA-256: $actualHash")
        if (!actualHash.equals(expectedSha256, ignoreCase = true)) {
            archiveFile.delete()
            throw ChecksumMismatchException(expectedSha256, actualHash)
        }
        return actualHash
    }

    /**
     * Fetches plain UTF-8 text over HTTPS (e.g. GitHub release metadata or OpenCode install script).
     */
    suspend fun fetchText(url: String): String {
        currentCoroutineContext().ensureActive()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "InfinityCode-Android/1.0")
            .build()
        return try {
            client.newCall(request).executeCancellable { response ->
                if (!response.isSuccessful) {
                    throw DownloadException(
                        reason = DownloadFailureReason.HTTP_ERROR,
                        message = "HTTP ${response.code} fetching $url",
                    )
                }
                response.body?.let { readTextCapped(it, MAX_TEXT_BYTES, url) }.orEmpty()
            }
        } catch (e: DownloadException) {
            throw e
        } catch (e: IOException) {
            throw DownloadException(
                reason = if (isTransientNetworkError(e)) DownloadFailureReason.NETWORK_LOST else DownloadFailureReason.IO_ERROR,
                message = "Network error fetching $url: ${e.message}",
                cause = e,
            )
        }
    }

    internal fun parseChecksumForFile(checksumContent: String, targetFileName: String): String? {
        val hexRegex = Regex("^[a-fA-F0-9]{64}$")
        val lines = checksumContent.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()

        for (line in lines) {
            val parts = line.split(Regex("\\s+"), limit = 2)
            if (parts.isEmpty()) continue
            val candidateHash = parts[0]
            if (!hexRegex.matches(candidateHash)) continue

            if (parts.size == 1 && lines.size == 1) {
                return candidateHash.lowercase()
            }
            if (parts.size == 2) {
                val fileToken = parts[1].trim().removePrefix("*").substringAfterLast('/')
                if (fileToken == targetFileName) {
                    return candidateHash.lowercase()
                }
            }
        }
        return null
    }

    internal data class ParsedContentRange(
        val start: Long,
        val end: Long,
        /** Null when the server sent a star total (unknown total). */
        val total: Long?,
    )

    internal fun parseContentRange(header: String?): ParsedContentRange? {
        if (header.isNullOrBlank()) return null
        // Format: bytes 100-499/12345  (total may be *)
        val match = CONTENT_RANGE_REGEX.matchEntire(header.trim()) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val total = match.groupValues[3].takeIf { it != "*" }?.toLongOrNull()
        if (match.groupValues[3] != "*" && total == null) return null
        return ParsedContentRange(start = start, end = end, total = total)
    }

    internal fun parseTotalFromContentRange(header: String?): Long? =
        parseContentRange(header)?.total

    private fun readTextCapped(body: okhttp3.ResponseBody, maxBytes: Long, url: String): String {
        val charset = body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
        val out = ByteArrayOutputStream()
        body.byteStream().use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                if (out.size().toLong() + read > maxBytes) {
                    throw DownloadException(
                        reason = DownloadFailureReason.IO_ERROR,
                        message = "Response from $url exceeded the ${DevicePreflightChecker.formatBytes(maxBytes)} safety limit; aborting.",
                    )
                }
                out.write(buffer, 0, read)
            }
        }
        return out.toString(charset.name())
    }

    private fun urlHash(url: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(url.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    suspend fun computeFileSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        FileInputStream(file).use { input ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read == -1) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun readMeta(metaFile: File): ResumeMeta? {
        if (!metaFile.exists()) return null
        return runCatching {
            val lines = metaFile.readLines()
            val etag = lines.getOrNull(0)?.trim().orEmpty()
            val total = lines.getOrNull(1)?.trim()?.toLongOrNull() ?: -1L
            val hash = lines.getOrNull(2)?.trim().orEmpty()
            ResumeMeta(etag, total, hash)
        }.getOrNull()
    }

    private fun writeMeta(metaFile: File, meta: ResumeMeta) {
        runCatching {
            metaFile.writeText("${meta.etagOrLastMod}\n${meta.totalBytes}\n${meta.urlHash}\n")
        }
    }

    private fun isNetworkOnline(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return true
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    internal fun isTransientNetworkError(t: Throwable): Boolean =
        t is UnknownHostException ||
            t is SocketTimeoutException ||
            t is ConnectException ||
            t is SocketException ||
            t is EOFException ||
            t is InterruptedIOException ||
            t is SSLException

    private fun isOutOfSpaceError(t: Throwable): Boolean {
        val msg = t.message?.lowercase().orEmpty()
        return msg.contains("enospc") || msg.contains("no space left")
    }

    private fun buildActionableErrorMessage(
        reason: DownloadFailureReason,
        cause: Throwable,
        bytesSaved: Long,
    ): String {
        val savedNote = if (bytesSaved > 0L) {
            " ${DevicePreflightChecker.formatBytes(bytesSaved)} preserved locally for resume."
        } else {
            ""
        }
        return when (reason) {
            DownloadFailureReason.NO_NETWORK -> "No internet connection.$savedNote"
            DownloadFailureReason.NETWORK_LOST -> "Network connection dropped (${cause.message}).$savedNote Tap Retry to resume."
            DownloadFailureReason.STORAGE_FULL -> "Device storage ran out while writing the download. Free up space and retry."
            DownloadFailureReason.HTTP_ERROR -> "Server error during download: ${cause.message}"
            DownloadFailureReason.CHECKSUM_MISMATCH -> cause.message ?: "Checksum verification failed."
            DownloadFailureReason.IO_ERROR -> "I/O error during download: ${cause.message}.$savedNote"
        }
    }
}

class ChecksumMismatchException(
    val expected: String,
    val actual: String,
) : IOException("SHA-256 checksum mismatch! Expected $expected but got $actual. Corrupt archive was removed.")
