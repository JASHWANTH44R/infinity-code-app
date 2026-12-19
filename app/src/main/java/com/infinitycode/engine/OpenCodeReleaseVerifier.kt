package com.infinitycode.engine

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.MessageDigest
import org.json.JSONObject

data class PinnedOpenCodeRelease(
    val version: String,
    val arch: String,
    val libc: String,
    val assetName: String,
    val downloadUrl: String,
    val expectedSha256: String,
    val checksumSource: String,
)

/**
 * Pinned and latest OpenCode release resolution & SHA-256 integrity verifier.
 *
 * Security guarantees:
 * - First-time installs use the app-pinned release and its reviewed SHA-256 checksum.
 * - Manager updates may use the latest stable GitHub release only when its matching Linux asset has
 *   a valid GitHub API SHA-256 digest; the downloaded archive must match before extraction.
 * - Always deletes any archive whose computed SHA-256 does not match before throwing
 *   [ChecksumMismatchException], ensuring unverified binaries are NEVER extracted or executed.
 */
object OpenCodeReleaseVerifier {

    /**
     * Pinned OpenCode v2 release version (`2.4.5`) with SHA-256 digests cross-verified across two
     * independent sources:
     * 1. Primary manifest: `anomalyco/homebrew-tap` (`Formula/opencode-v2.rb` @ `2.4.5`)
     * 2. Secondary asset digest: `https://opencode.ai/files/bin/2.4.5/<asset>` release tarball SHA-256.
     *
     * Note: While `2.4.6` was observed on devices that previously ran the unpinned `curl | bash`
     * script, `2.4.6` does not have dual-source verified SHA-256 hashes available in the build
     * environment, so `2.4.5` is retained as the verified pin per policy.
     */
    const val PINNED_VERSION: String = "2.4.5"

    const val CHECKSUM_SOURCE_HOMEBREW_TAP: String =
        "Primary: anomalyco/homebrew-tap Formula/opencode-v2.rb (v2.4.5); " +
            "Secondary: https://opencode.ai/files/bin/2.4.5/ official release asset SHA-256"

    private val PINNED_RELEASES: List<PinnedOpenCodeRelease> = listOf(
        PinnedOpenCodeRelease(
            version = PINNED_VERSION,
            arch = "arm64",
            libc = "glibc",
            assetName = "opencode-linux-arm64.tar.gz",
            downloadUrl = "https://opencode.ai/files/bin/$PINNED_VERSION/opencode-linux-arm64.tar.gz",
            expectedSha256 = "d9728b00903624972871c9c19d5c66a1851f8499d532c93666acf5a465454a5e",
            checksumSource = CHECKSUM_SOURCE_HOMEBREW_TAP,
        ),
        PinnedOpenCodeRelease(
            version = PINNED_VERSION,
            arch = "x64",
            libc = "glibc",
            assetName = "opencode-linux-x64-baseline.tar.gz",
            downloadUrl = "https://opencode.ai/files/bin/$PINNED_VERSION/opencode-linux-x64-baseline.tar.gz",
            expectedSha256 = "51a439e5522d4dd05c2ac8e97cf3cfddeffdc3d4116f644acb901741d940fdff",
            checksumSource = CHECKSUM_SOURCE_HOMEBREW_TAP,
        ),
    )

    private val HEX_64_REGEX = Regex("^[a-fA-F0-9]{64}$")

    /**
     * Resolves the pinned, checksum-verified OpenCode release for [openCodeArch] (`arm64` or `x64`)
     * and [libc] (`glibc` or `musl`). Returns null if no official SHA-256 hash is pinned for that target.
     */
    fun resolvePinnedRelease(openCodeArch: String, libc: String): PinnedOpenCodeRelease? {
        val normArch = openCodeArch.trim().lowercase()
        val normLibc = libc.trim().lowercase()
        return PINNED_RELEASES.firstOrNull { it.arch == normArch && it.libc == normLibc }
    }

    /**
     * Parses a GitHub Release API JSON object for a pinned tag and extracts an official asset
     * `digest` (`"sha256:<64-hex>"`) and `browser_download_url` for [assetName], if present.
     */
    fun resolveFromGitHubReleaseDigest(
        releaseJson: String,
        expectedTag: String,
        assetName: String,
        arch: String,
        libc: String,
    ): PinnedOpenCodeRelease? {
        return runCatching {
            val root = JSONObject(releaseJson)
            val tag = root.optString("tag_name", "").trim()
            if (tag.isBlank() || (!tag.equals(expectedTag, ignoreCase = true) && !tag.equals("v$expectedTag", ignoreCase = true))) {
                return null
            }
            val assets = root.optJSONArray("assets") ?: return null
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                if (asset.optString("name", "") == assetName) {
                    val url = asset.optString("browser_download_url", "").trim()
                    val digest = asset.optString("digest", "").trim()
                    val sha = digest.removePrefix("sha256:").trim()
                    if (url.startsWith("https://github.com/anomalyco/opencode/releases/download/") && HEX_64_REGEX.matches(sha)) {
                        return PinnedOpenCodeRelease(
                            version = expectedTag.removePrefix("v"),
                            arch = arch,
                            libc = libc,
                            assetName = assetName,
                            downloadUrl = url,
                            expectedSha256 = sha.lowercase(),
                            checksumSource = "GitHub Release $tag asset digest",
                        )
                    }
                }
            }
            null
        }.getOrNull()
    }

    /**
     * Resolves the latest stable GitHub release for a supported Linux target, requiring GitHub's
     * per-asset SHA-256 digest. Unsupported architectures, prereleases, and assets without a digest
     * are rejected rather than downloaded without integrity verification.
     */
    fun resolveLatestFromGitHubReleaseDigest(
        releaseJson: String,
        arch: String,
        libc: String,
    ): PinnedOpenCodeRelease? {
        return runCatching {
            val root = JSONObject(releaseJson)
            val tag = root.optString("tag_name", "").trim()
            if (tag.isBlank() || root.optBoolean("draft", true) || root.optBoolean("prerelease", true)) {
                return null
            }
            val version = tag.removePrefix("v")
            if (!Regex("^\\d+\\.\\d+\\.\\d+(?:[-+][A-Za-z0-9.-]+)?$").matches(version)) {
                return null
            }

            val normalizedArch = arch.trim().lowercase()
            val normalizedLibc = libc.trim().lowercase()
            if (normalizedArch !in setOf("arm64", "x64") || normalizedLibc !in setOf("glibc", "musl")) {
                return null
            }
            val suffix = if (normalizedLibc == "musl") "-musl" else ""
            val candidates = buildList {
                add("opencode-linux-$normalizedArch$suffix.tar.gz")
                if (normalizedArch == "x64") add("opencode-linux-x64-baseline$suffix.tar.gz")
            }
            candidates.firstNotNullOfOrNull { assetName ->
                resolveFromGitHubReleaseDigest(
                    releaseJson = releaseJson,
                    expectedTag = tag,
                    assetName = assetName,
                    arch = normalizedArch,
                    libc = normalizedLibc,
                )
            }
        }.getOrNull()
    }

    /**
     * Computes SHA-256 of [archiveFile] and verifies exact match with [expectedSha256].
     * On mismatch, deletes [archiveFile] immediately and throws [ChecksumMismatchException]
     * so extraction is aborted cleanly.
     */
    fun verifyArchiveSha256OrAbort(
        archiveFile: File,
        expectedSha256: String,
        onLog: (String) -> Unit = {},
    ): String {
        val cleanExpected = expectedSha256.trim().lowercase()
        if (!HEX_64_REGEX.matches(cleanExpected)) {
            throw IOException("Invalid pinned SHA-256 format for OpenCode verification: '$expectedSha256'")
        }
        if (!archiveFile.exists() || !archiveFile.isFile || archiveFile.length() == 0L) {
            throw IOException("OpenCode archive missing or empty before SHA-256 verification: ${archiveFile.name}")
        }
        onLog("Expected SHA-256: $cleanExpected")
        val actual = computeSha256Hex(archiveFile)
        onLog("Computed SHA-256: $actual")
        if (!actual.equals(cleanExpected, ignoreCase = true)) {
            archiveFile.delete()
            onLog("ABORTED: SHA-256 mismatch for ${archiveFile.name}. Corrupt/tampered archive deleted.")
            throw ChecksumMismatchException(cleanExpected, actual)
        }
        return actual
    }

    fun computeSha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buf)
                if (read == -1) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
