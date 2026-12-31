package com.infinitycode.browser

import com.infinitycode.mcp.McpDraft
import com.infinitycode.model.DeviceArch
import com.infinitycode.model.LinuxDistro
import java.net.URI
import java.util.Locale

enum class BloodBrowserAction(val subcommand: String, val label: String) {
    MARKDOWN("markdown", "Markdown"),
    HTML("html", "HTML"),
    TEXT("text", "Text"),
    LINKS("links", "Links"),
    EVAL("eval", "Eval JS"),
    SCREENSHOT("screenshot", "Screenshot"),
}

data class BloodBrowserAsset(
    val version: String,
    val assetName: String,
    val downloadUrl: String,
    val expectedSha256: String,
    val compressedSizeBytes: Long,
)

data class BloodBrowserCompatibility(
    val supported: Boolean,
    val reason: String? = null,
)

/**
 * Pure, unit-testable specification for integrating Blood Browser (`context-dot-dev/blood-browser`)
 * inside Infinity Code's Linux (PRoot) environment.
 *
 * All release URLs and SHA-256 digests are pinned directly from upstream GitHub Releases
 * (`v0.1.14`, MIT License). Installation fails closed if the SHA-256 does not match.
 */
object BloodBrowserSpec {
    const val VERSION = "0.1.14"
    const val REPO_URL = "https://github.com/context-dot-dev/blood-browser"
    const val MCP_SERVER_NAME = "blood-browser"
    const val GUEST_INSTALL_DIR = "/opt/blood-browser"
    const val GUEST_BINARY_PATH = "$GUEST_INSTALL_DIR/blood-browser"
    const val GUEST_SYMLINK_PATH = "/usr/local/bin/blood-browser"
    const val WORKSPACE_GUEST_ROOT = "/root/workspace"
    const val MAX_OUTPUT_BYTES = 256 * 1024

    const val SECURITY_NOTICE =
        "Blood Browser has not had a security audit. Only open pages you trust inside the Linux environment."

    const val ARM64_ASSET_NAME = "blood-browser-linux-arm64.gz"
    const val ARM64_DOWNLOAD_URL =
        "https://github.com/context-dot-dev/blood-browser/releases/download/v$VERSION/$ARM64_ASSET_NAME"
    const val ARM64_SHA256 =
        "f3b0df5dc4b78b1e15170cfdef8dfdad90ca0632b6ed51c59e82dc6a634d992d"
    const val ARM64_COMPRESSED_BYTES = 13_749_960L

    const val X64_ASSET_NAME = "blood-browser-linux-x64.gz"
    const val X64_DOWNLOAD_URL =
        "https://github.com/context-dot-dev/blood-browser/releases/download/v$VERSION/$X64_ASSET_NAME"
    const val X64_SHA256 =
        "415e7da0b603b87ada0b6d73ee000b3125f3924b2be27360ba12cc6a5bdd13cd"
    const val X64_COMPRESSED_BYTES = 14_058_673L

    private val HEX_64_REGEX = Regex("^[a-fA-F0-9]{64}$")

    fun arm64Asset(): BloodBrowserAsset = BloodBrowserAsset(
        version = VERSION,
        assetName = ARM64_ASSET_NAME,
        downloadUrl = ARM64_DOWNLOAD_URL,
        expectedSha256 = ARM64_SHA256,
        compressedSizeBytes = ARM64_COMPRESSED_BYTES,
    )

    fun x64Asset(): BloodBrowserAsset = BloodBrowserAsset(
        version = VERSION,
        assetName = X64_ASSET_NAME,
        downloadUrl = X64_DOWNLOAD_URL,
        expectedSha256 = X64_SHA256,
        compressedSizeBytes = X64_COMPRESSED_BYTES,
    )

    /**
     * Checks device ABI, distro libc, and ARM64 Armv8.2 dot-product (`asimddp`) support required
     * by the official `blood-browser-linux-arm64.gz` binary.
     */
    fun checkCompatibility(
        arch: DeviceArch,
        distro: LinuxDistro,
        procCpuInfo: String?,
    ): BloodBrowserCompatibility {
        if (arch != DeviceArch.ARM64) {
            return BloodBrowserCompatibility(
                supported = false,
                reason = "Blood Browser publishes no 32-bit ARM binary. An ARM64 (arm64-v8a) device is required.",
            )
        }
        if (!distro.usesApt) {
            return BloodBrowserCompatibility(
                supported = false,
                reason = "Blood Browser requires glibc 2.28+ (Ubuntu 24.04 LTS or Debian 13). Alpine (musl) is not supported by the release binary.",
            )
        }
        if (procCpuInfo != null && procCpuInfo.isNotBlank() && !hasArmDotProduct(procCpuInfo)) {
            return BloodBrowserCompatibility(
                supported = false,
                reason = "This ARM64 CPU does not advertise Armv8.2 dot-product (asimddp) instructions required by the Blood Browser release binary.",
            )
        }
        return BloodBrowserCompatibility(supported = true)
    }

    /** Matches `/proc/cpuinfo` `Features` token `asimddp` as a whole word. */
    fun hasArmDotProduct(procCpuInfo: String): Boolean =
        procCpuInfo.lineSequence().any { line ->
            val trimmed = line.trim()
            if (!trimmed.startsWith("Features", ignoreCase = true)) {
                false
            } else {
                val values = trimmed.substringAfter(':', "").trim()
                values.split(Regex("\\s+")).any { it.equals("asimddp", ignoreCase = true) }
            }
        }

    fun isValidSha256(digest: String): Boolean = HEX_64_REGEX.matches(digest.trim())

    fun matchesSha256(expected: String, actual: String): Boolean =
        isValidSha256(expected) &&
            isValidSha256(actual) &&
            expected.trim().equals(actual.trim(), ignoreCase = true)

    /**
     * Strictly allows `http://` and `https://` target URLs without control characters or userinfo
     * tricks, preventing `file://` local-file reads and shell injection.
     */
    fun validateTargetUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        require(trimmed.isNotEmpty()) { "Enter an http:// or https:// URL." }
        require('\u0000' !in trimmed && '\n' !in trimmed && '\r' !in trimmed) {
            "URL cannot contain control characters or newlines."
        }
        val uri = runCatching { URI(trimmed) }.getOrElse {
            throw IllegalArgumentException("Invalid URL format.")
        }
        val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
        require(scheme == "http" || scheme == "https") {
            "Only http:// and https:// URLs are allowed (blocked '$scheme')."
        }
        require(!uri.host.isNullOrBlank()) { "URL must include a host name." }
        return trimmed
    }

    /** Single-quote POSIX shell escaping. */
    fun shQuote(value: String): String = "'" + value.replace("'", "'\"'\"'") + "'"

    /**
     * Builds the guest `/bin/sh -c` command string for running Blood Browser safely.
     * For [BloodBrowserAction.SCREENSHOT], [screenshotGuestPath] must already be validated inside
     * `/root/workspace`.
     */
    fun buildGuestCommand(
        action: BloodBrowserAction,
        rawUrl: String,
        noJs: Boolean = false,
        script: String = "",
        screenshotGuestPath: String? = null,
    ): String {
        val safeUrl = validateTargetUrl(rawUrl)
        val parts = mutableListOf(GUEST_BINARY_PATH, action.subcommand)
        if (noJs && action != BloodBrowserAction.EVAL) {
            parts.add("--no-js")
        }
        parts.add(safeUrl)
        when (action) {
            BloodBrowserAction.EVAL -> {
                val trimmedScript = script.trim()
                require(trimmedScript.isNotEmpty()) { "Enter a JavaScript expression to evaluate." }
                require('\u0000' !in trimmedScript) { "Script cannot contain null bytes." }
                parts.add("--script")
                parts.add(trimmedScript)
            }
            BloodBrowserAction.SCREENSHOT -> {
                val outPath = screenshotGuestPath?.trim().orEmpty()
                require(outPath.startsWith("$WORKSPACE_GUEST_ROOT/")) {
                    "Screenshot output must stay inside $WORKSPACE_GUEST_ROOT."
                }
                parts.add("-o")
                parts.add(outPath)
            }
            else -> Unit
        }
        return parts.joinToString(" ") { shQuote(it) }
    }

    /** Builds the OpenCode MCP server draft for `blood-browser mcp`. */
    fun buildMcpDraft(toolsFilter: String = ""): McpDraft {
        val cmd = if (toolsFilter.isBlank()) {
            "$GUEST_SYMLINK_PATH mcp"
        } else {
            "$GUEST_SYMLINK_PATH mcp --tools ${toolsFilter.trim()}"
        }
        return McpDraft(
            name = MCP_SERVER_NAME,
            remote = false,
            command = cmd,
        )
    }
}
