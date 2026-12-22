package com.infinitycode.engine

import android.system.ErrnoException
import android.system.Os
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.tukaani.xz.XZInputStream

/**
 * Pure Kotlin streaming POSIX/USTAR/GNU/PAX `.tar.gz` / `.tar.xz` extractor designed for Linux
 * rootfs archives on Android. Enforces strict security invariants:
 *  - Blocks path traversal (`..` or paths resolving outside [destRoot]).
 *  - Blocks unsafe symlinks whose resolved guest path escapes the rootfs root (`/`).
 *  - Never follows an existing symlink on the host while creating directories or writing files.
 *  - Preserves POSIX mode bits via `Os.chmod` and creates symlinks via `Os.symlink`.
 *  - Handles hard links with `Os.link` and falls back to PRoot-compatible symlink/copy if blocked.
 */
object SafeTarGzExtractor {

    private const val BLOCK_SIZE = 512
    private const val MAX_METADATA_BYTES = 16L * 1024L * 1024L

    const val EXTRACT_COMPLETE_MARKER = ".infinity_stage_extract.done"

    data class ExtractionResult(
        val entriesExtracted: Int,
        val symlinksCreated: Int,
        val skippedSpecialEntries: Int,
    )

    /**
     * Extracts [tarGzFile] into a sibling temporary directory first, writes an extraction
     * completion marker inside the staging directory, and atomically renames the staging
     * directory into [destRoot]. Safe to repeat after a mid-extraction crash or reboot.
     */
    suspend fun extractAtomically(
        tarGzFile: File,
        destRoot: File,
        jobId: String,
        onProgress: (extractedCount: Int) -> Unit,
        onLog: (String) -> Unit,
    ): ExtractionResult {
        val parent = destRoot.parentFile
            ?: throw IOException("Destination rootfs has no parent directory: ${destRoot.absolutePath}")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("Could not create parent directory: ${parent.absolutePath}")
        }

        // Remove stale temp staging dirs left over by any earlier crashed extraction.
        val tempPrefix = "${destRoot.name}.tmp-"
        parent.listFiles()?.forEach { candidate ->
            if (candidate.name.startsWith(tempPrefix) || candidate.name.startsWith("${destRoot.name}.old-")) {
                candidate.deleteRecursively()
            }
        }

        val safeJobToken = jobId.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(32).ifBlank { "job" }
        val stagingDir = File(parent, "$tempPrefix$safeJobToken")
        if (stagingDir.exists()) {
            stagingDir.deleteRecursively()
        }

        return try {
            val result = extract(
                tarGzFile = tarGzFile,
                destRoot = stagingDir,
                onProgress = onProgress,
                onLog = onLog,
            )
            // Some upstream rootfs archives (e.g. Termux PRoot-Distro Debian) wrap the whole
            // filesystem in a single top-level directory. Flatten it so `/bin`, `/etc`, ... are
            // at the rootfs root as PRoot expects.
            hoistSingleRootDirectory(stagingDir, onLog)
            // Write completion marker BEFORE atomic rename so rootfs and marker appear together.
            val markerFile = File(stagingDir, EXTRACT_COMPLETE_MARKER)
            // A planted archive symlink with the marker name must not redirect
            // this write outside the rootfs: remove any existing entry first.
            if (isSymlink(markerFile) || markerFile.exists()) {
                markerFile.delete()
            }
            markerFile.writeText(
                "job_id=$jobId\nentries=${result.entriesExtracted}\ncompleted_at=${System.currentTimeMillis()}\n"
            )

            var backupOld: File? = null
            if (destRoot.exists()) {
                val backup = File(parent, "${destRoot.name}.old-${System.currentTimeMillis()}")
                if (destRoot.renameTo(backup)) {
                    backupOld = backup
                } else {
                    destRoot.deleteRecursively()
                }
            }

            if (!stagingDir.renameTo(destRoot)) {
                // Restore old rootfs if atomic rename unexpectedly failed.
                if (backupOld != null && backupOld.exists()) {
                    backupOld.renameTo(destRoot)
                }
                throw IOException("Atomic rename from ${stagingDir.name} to ${destRoot.name} failed.")
            }

            backupOld?.deleteRecursively()
            onLog("Atomically promoted ${stagingDir.name} -> ${destRoot.name} with completion marker.")
            result
        } catch (t: Throwable) {
            stagingDir.deleteRecursively()
            throw t
        }
    }

    suspend fun extract(
        tarGzFile: File,
        destRoot: File,
        onProgress: (extractedCount: Int) -> Unit,
        onLog: (String) -> Unit,
    ): ExtractionResult {
        if (!destRoot.exists() && !destRoot.mkdirs()) {
            throw IOException("Could not create rootfs directory: ${destRoot.absolutePath}")
        }
        val canonicalRoot = destRoot.canonicalFile

        var extractedCount = 0
        var symlinksCreated = 0
        var skippedSpecial = 0

        var pendingLongName: String? = null
        var pendingLongLink: String? = null
        var paxPath: String? = null
        var paxLinkPath: String? = null
        var paxSize: Long? = null

        val deferredHardLinks = mutableListOf<Pair<File, File>>()

        openTarStream(tarGzFile).use { gzIn ->
            val header = ByteArray(BLOCK_SIZE)
            while (true) {
                currentCoroutineContext().ensureActive()
                val readHeader = readFullyOrEof(gzIn, header)
                if (!readHeader || isAllZero(header)) {
                    break
                }

                val typeFlag = header[156].toInt().toChar()
                val rawName = readHeaderName(header)
                val rawLinkName = readNullTerminatedString(header, 157, 100)
                val rawSize = parseOctalOrBase256(header, 124, 12)
                if (rawSize < 0L) {
                    throw SecurityException("Blocked tar entry with negative size: $rawSize")
                }
                val mode = parseOctalOrBase256(header, 100, 8).toInt() and 0x1FF

                when (typeFlag) {
                    'L' -> { // GNU LongName
                        if (rawSize > MAX_METADATA_BYTES) {
                            throw SecurityException("Blocked oversized GNU LongName header: $rawSize")
                        }
                        val payload = readExactBytes(gzIn, rawSize)
                        skipPadding(gzIn, rawSize)
                        pendingLongName = payload.toString(StandardCharsets.UTF_8).trimEnd('\u0000')
                        continue
                    }
                    'K' -> { // GNU LongLink
                        if (rawSize > MAX_METADATA_BYTES) {
                            throw SecurityException("Blocked oversized GNU LongLink header: $rawSize")
                        }
                        val payload = readExactBytes(gzIn, rawSize)
                        skipPadding(gzIn, rawSize)
                        pendingLongLink = payload.toString(StandardCharsets.UTF_8).trimEnd('\u0000')
                        continue
                    }
                    'x' -> { // PAX extended header for next entry
                        if (rawSize > MAX_METADATA_BYTES) {
                            throw SecurityException("Blocked oversized PAX header: $rawSize")
                        }
                        val payload = readExactBytes(gzIn, rawSize)
                        skipPadding(gzIn, rawSize)
                        val attrs = parsePaxHeaders(payload)
                        paxPath = attrs["path"]
                        paxLinkPath = attrs["linkpath"]
                        val parsedPaxSize = attrs["size"]?.toLongOrNull()
                        if (parsedPaxSize != null && parsedPaxSize < 0L) {
                            throw SecurityException("Blocked PAX entry with negative size: $parsedPaxSize")
                        }
                        paxSize = parsedPaxSize
                        continue
                    }
                    'g' -> { // PAX global header
                        skipExactBytes(gzIn, rawSize)
                        skipPadding(gzIn, rawSize)
                        continue
                    }
                }

                val entryName = (paxPath ?: pendingLongName ?: rawName).trim()
                val linkTarget = paxLinkPath ?: pendingLongLink ?: rawLinkName
                val entrySize = paxSize ?: rawSize

                pendingLongName = null
                pendingLongLink = null
                paxPath = null
                paxLinkPath = null
                paxSize = null

                val normalizedRelPath = sanitizeEntryPath(entryName)
                if (normalizedRelPath == null) {
                    skipExactBytes(gzIn, entrySize)
                    skipPadding(gzIn, entrySize)
                    if (entryName.isNotEmpty() && entryName != "." && entryName != "./") {
                        throw SecurityException("Blocked unsafe tar entry path traversal: '$entryName'")
                    }
                    continue
                }

                val outFile = File(canonicalRoot, normalizedRelPath)
                validateNoHostEscape(canonicalRoot, outFile)

                when (typeFlag) {
                    '5' -> { // Directory
                        skipExactBytes(gzIn, entrySize)
                        skipPadding(gzIn, entrySize)
                        ensureSafeParentDirs(canonicalRoot, outFile.parentFile)
                        if (isSymlink(outFile)) {
                            outFile.delete()
                        }
                        if (!outFile.exists()) {
                            outFile.mkdirs()
                        }
                        applyModeBestEffort(outFile, mode or 0b111_000_000) // Ensure owner rwx
                        extractedCount++
                    }
                    '0', '\u0000' -> { // Regular file
                        ensureSafeParentDirs(canonicalRoot, outFile.parentFile)
                        if (isSymlink(outFile) || outFile.exists()) {
                            outFile.delete()
                        }
                        writeStreamToFile(gzIn, outFile, entrySize)
                        skipPadding(gzIn, entrySize)
                        applyModeBestEffort(outFile, mode or 0b110_000_000) // Ensure owner rw
                        extractedCount++
                    }
                    '2' -> { // Symlink
                        skipExactBytes(gzIn, entrySize)
                        skipPadding(gzIn, entrySize)
                        validateSafeRootfsSymlink(normalizedRelPath, linkTarget)
                        ensureSafeParentDirs(canonicalRoot, outFile.parentFile)
                        if (outFile.exists() || isSymlink(outFile)) {
                            outFile.delete()
                        }
                        try {
                            Os.symlink(linkTarget, outFile.absolutePath)
                            symlinksCreated++
                            extractedCount++
                        } catch (e: ErrnoException) {
                            throw IOException("Failed creating symlink $normalizedRelPath -> $linkTarget: ${e.message}", e)
                        }
                    }
                    '1' -> { // Hard link
                        skipExactBytes(gzIn, entrySize)
                        skipPadding(gzIn, entrySize)
                        val normalizedLink = sanitizeEntryPath(linkTarget)
                            ?: throw SecurityException("Blocked unsafe tar hardlink target: '$linkTarget'")
                        val targetFile = File(canonicalRoot, normalizedLink)
                        validateNoHostEscape(canonicalRoot, targetFile)
                        ensureSafeParentDirs(canonicalRoot, outFile.parentFile)
                        deferredHardLinks.add(outFile to targetFile)
                        extractedCount++
                    }
                    '3', '4', '6' -> { // Char/block devices & FIFOs (not creatable without root)
                        skipExactBytes(gzIn, entrySize)
                        skipPadding(gzIn, entrySize)
                        skippedSpecial++
                    }
                    else -> {
                        skipExactBytes(gzIn, entrySize)
                        skipPadding(gzIn, entrySize)
                        skippedSpecial++
                    }
                }

                if (extractedCount % 150 == 0) {
                    onProgress(extractedCount)
                }
            }
        }

        // Resolve hard links safely inside rootfs (fall back to copy if OS blocks hard links).
        for ((linkFile, targetFile) in deferredHardLinks) {
            currentCoroutineContext().ensureActive()
            if (linkFile.exists() || isSymlink(linkFile)) {
                linkFile.delete()
            }
            if (!targetFile.exists()) continue
            try {
                Os.link(targetFile.absolutePath, linkFile.absolutePath)
            } catch (_: Throwable) {
                if (!isSymlink(targetFile) && targetFile.isFile) {
                    val rootPath = canonicalRoot.path
                    val targetCanonical = runCatching { targetFile.canonicalFile.path }.getOrNull()
                    if (targetCanonical != null &&
                        (targetCanonical == rootPath || targetCanonical.startsWith("$rootPath${File.separator}"))
                    ) {
                        targetFile.copyTo(linkFile, overwrite = true)
                    }
                }
            }
        }

        onProgress(extractedCount)
        onLog("Safely extracted $extractedCount entries ($symlinksCreated symlinks, $skippedSpecial device nodes skipped).")
        return ExtractionResult(extractedCount, symlinksCreated, skippedSpecial)
    }

    /** Opens gzip or xz compressed tar input, detected from the file magic bytes. */
    private fun openTarStream(archive: File): InputStream {
        val buffered = BufferedInputStream(FileInputStream(archive), 64 * 1024)
        buffered.mark(8)
        val magic = ByteArray(6)
        val read = buffered.read(magic)
        buffered.reset()
        val isXz = read == magic.size &&
            magic[0] == 0xFD.toByte() && magic[1] == 0x37.toByte() &&
            magic[2] == 0x7A.toByte() && magic[3] == 0x58.toByte() &&
            magic[4] == 0x5A.toByte() && magic[5] == 0x00.toByte()
        return if (isXz) XZInputStream(buffered) else GZIPInputStream(buffered)
    }

    /**
     * Flattens an archive that contains exactly one top-level directory holding a standard
     * Linux rootfs. No-op for archives that already extract `/bin`, `/etc`, ... at the root.
     */
    private fun hoistSingleRootDirectory(root: File, onLog: (String) -> Unit) {
        val children = root.listFiles()?.toList().orEmpty()
        if (children.size != 1) return
        val only = children.single()
        if (!only.isDirectory || isSymlink(only)) return
        val looksLikeRootfs = listOf("etc", "usr", "bin", "var", "lib")
            .any { File(only, it).exists() }
        if (!looksLikeRootfs) return

        val nested = only.listFiles()?.toList().orEmpty()
        for (child in nested) {
            val target = File(root, child.name)
            if (!child.renameTo(target)) {
                throw IOException("Could not flatten archive root '${only.name}/${child.name}' into rootfs root.")
            }
        }
        only.delete()
        onLog("Flattened single top-level archive directory '${only.name}/' into the rootfs root.")
    }

    /**
     * Normalizes a tar entry path and returns null if it represents `.` or attempts traversal.
     */
    internal fun sanitizeEntryPath(rawPath: String): String? {
        if (rawPath.isEmpty()) return null
        if (rawPath.contains('\u0000')) return null
        val cleaned = rawPath.replace('\\', '/').trimStart('/')
        val parts = cleaned.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty()) return null
        if (parts.any { it == ".." }) return null
        return parts.joinToString("/")
    }

    /**
     * Ensures a symlink target inside the Linux rootfs cannot escape above the rootfs `/` boundary
     * when evaluated relative to [entryRelPath].
     */
    internal fun validateSafeRootfsSymlink(entryRelPath: String, linkTarget: String) {
        if (linkTarget.isEmpty() || linkTarget.contains('\u0000')) {
            throw SecurityException("Blocked empty or null-byte symlink target for '$entryRelPath'")
        }
        // Absolute targets inside a Linux rootfs (e.g. /usr/bin/foo, /proc/self/mounts) are
        // interpreted relative to the PRoot rootfs `/` at runtime; reject only `..` escaping `/`.
        val baseSegments = if (linkTarget.startsWith("/")) {
            mutableListOf<String>()
        } else {
            entryRelPath.split('/').dropLast(1).toMutableList()
        }

        for (seg in linkTarget.split('/')) {
            when (seg) {
                "", "." -> Unit
                ".." -> {
                    if (baseSegments.isEmpty()) {
                        throw SecurityException(
                            "Blocked unsafe symlink escaping rootfs: '$entryRelPath' -> '$linkTarget'"
                        )
                    }
                    baseSegments.removeAt(baseSegments.lastIndex)
                }
                else -> baseSegments.add(seg)
            }
        }
    }

    private fun normalizeLexicalPath(file: File): String {
        val raw = file.absolutePath
        val isAbsolute = raw.startsWith(File.separator)
        val stack = ArrayDeque<String>()
        for (segment in raw.split(File.separatorChar)) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (stack.isNotEmpty() && stack.last() != "..") {
                    stack.removeLast()
                } else if (!isAbsolute) {
                    stack.addLast("..")
                }
                else -> stack.addLast(segment)
            }
        }
        val joined = stack.joinToString(File.separator)
        return if (isAbsolute) "${File.separator}$joined" else joined
    }

    private fun validateNoHostEscape(canonicalRoot: File, candidate: File) {
        val rootPath = canonicalRoot.path
        val normalizedPath = normalizeLexicalPath(candidate)
        if (normalizedPath != rootPath && !normalizedPath.startsWith("$rootPath${File.separator}")) {
            throw SecurityException("Blocked extraction path outside rootfs: $normalizedPath")
        }
    }

    private fun ensureSafeParentDirs(canonicalRoot: File, parentDir: File?) {
        if (parentDir == null) return
        val rel = normalizeLexicalPath(parentDir)
            .removePrefix(canonicalRoot.path)
            .trimStart(File.separatorChar)
        if (rel.isEmpty()) return

        var current = canonicalRoot
        for (segment in rel.split(File.separatorChar)) {
            if (segment.isEmpty()) continue
            current = File(current, segment)
            if (isSymlink(current)) {
                // Allow Linux usrmerge directory symlinks ONLY if they resolve strictly within canonicalRoot.
                val resolved = current.canonicalFile
                val rootPath = canonicalRoot.path
                if (resolved.path != rootPath && !resolved.path.startsWith("$rootPath${File.separator}")) {
                    throw SecurityException("Blocked extraction through unsafe host symlink: ${current.path}")
                }
                current = resolved
            } else if (!current.exists()) {
                current.mkdir()
            }
        }
    }

    private fun isSymlink(file: File): Boolean {
        return try {
            val st = Os.lstat(file.absolutePath)
            (st.st_mode and 0xF000) == 0xA000 // S_IFLNK
        } catch (_: Throwable) {
            false
        }
    }

    private fun applyModeBestEffort(file: File, mode: Int) {
        try {
            Os.chmod(file.absolutePath, mode)
        } catch (_: Throwable) {
            if ((mode and 0b001_000_000) != 0) {
                file.setExecutable(true, false)
            }
        }
    }

    private fun readHeaderName(header: ByteArray): String {
        val name = readNullTerminatedString(header, 0, 100)
        val prefix = readNullTerminatedString(header, 345, 155)
        return if (prefix.isNotEmpty()) "$prefix/$name" else name
    }

    private fun readNullTerminatedString(buf: ByteArray, offset: Int, length: Int): String {
        var end = offset
        val max = offset + length
        while (end < max && buf[end] != 0.toByte()) {
            end++
        }
        return String(buf, offset, end - offset, StandardCharsets.UTF_8)
    }

    private fun parseOctalOrBase256(buf: ByteArray, offset: Int, length: Int): Long {
        if ((buf[offset].toInt() and 0x80) != 0) {
            if ((buf[offset].toInt() and 0x40) != 0) {
                // Negative base-256 value is invalid for tar sizes/modes.
                return -1L
            }
            var value = (buf[offset].toInt() and 0x7F).toLong()
            for (i in 1 until length) {
                if (value > (Long.MAX_VALUE ushr 8)) return -1L
                value = (value shl 8) or (buf[offset + i].toInt() and 0xFF).toLong()
            }
            return value
        }
        val str = readNullTerminatedString(buf, offset, length).trim()
        if (str.isEmpty()) return 0L
        return str.toLongOrNull(8) ?: 0L
    }

    private fun parsePaxHeaders(bytes: ByteArray): Map<String, String> {
        val map = mutableMapOf<String, String>()
        var index = 0
        while (index < bytes.size) {
            var spaceIdx = index
            while (spaceIdx < bytes.size && bytes[spaceIdx] != ' '.code.toByte()) {
                spaceIdx++
            }
            if (spaceIdx >= bytes.size) break
            val recLen = String(bytes, index, spaceIdx - index, StandardCharsets.US_ASCII)
                .toIntOrNull() ?: break
            if (recLen <= (spaceIdx - index + 1)) break
            val end = (index + recLen).coerceAtMost(bytes.size)
            val contentEnd = if (end > spaceIdx + 1 && bytes[end - 1] == '\n'.code.toByte()) {
                end - 1
            } else {
                end
            }
            val record = String(bytes, spaceIdx + 1, contentEnd - (spaceIdx + 1), StandardCharsets.UTF_8)
            val eqIdx = record.indexOf('=')
            if (eqIdx > 0) {
                map[record.substring(0, eqIdx)] = record.substring(eqIdx + 1)
            }
            index = end
        }
        return map
    }

    private fun isAllZero(buf: ByteArray): Boolean {
        for (b in buf) {
            if (b != 0.toByte()) return false
        }
        return true
    }

    private fun readFullyOrEof(input: InputStream, buf: ByteArray): Boolean {
        var offset = 0
        while (offset < buf.size) {
            val n = input.read(buf, offset, buf.size - offset)
            if (n == -1) {
                return if (offset == 0) false else throw EOFException("Truncated tar header")
            }
            offset += n
        }
        return true
    }

    private fun readExactBytes(input: InputStream, size: Long): ByteArray {
        if (size < 0L || size > MAX_METADATA_BYTES) {
            throw SecurityException("Invalid tar metadata size: $size")
        }
        val result = ByteArray(size.toInt())
        var offset = 0
        while (offset < result.size) {
            val n = input.read(result, offset, result.size - offset)
            if (n == -1) throw EOFException("Unexpected EOF reading tar metadata")
            offset += n
        }
        return result
    }

    private fun writeStreamToFile(input: InputStream, outFile: File, size: Long) {
        val buffer = ByteArray(32 * 1024)
        var remaining = size
        FileOutputStream(outFile).use { out ->
            while (remaining > 0L) {
                val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                val n = input.read(buffer, 0, toRead)
                if (n == -1) throw EOFException("Unexpected EOF while extracting ${outFile.name}")
                out.write(buffer, 0, n)
                remaining -= n
            }
        }
    }

    private fun skipExactBytes(input: InputStream, size: Long) {
        var remaining = size
        val scratch = ByteArray(8192)
        while (remaining > 0L) {
            val n = input.read(scratch, 0, minOf(scratch.size.toLong(), remaining).toInt())
            if (n == -1) throw EOFException("Unexpected EOF skipping tar entry payload")
            remaining -= n
        }
    }

    private fun skipPadding(input: InputStream, size: Long) {
        val rem = (size % BLOCK_SIZE).toInt()
        if (rem != 0) {
            skipExactBytes(input, (BLOCK_SIZE - rem).toLong())
        }
    }
}
