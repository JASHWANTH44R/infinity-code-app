package com.infinitycode.model

/**
 * CPU architecture family of the device, derived from `Build.SUPPORTED_ABIS`.
 * Linux (PRoot) runs on both ARM families; the OpenCode agent binary is only
 * published for ARM64, so 32‑bit devices get Linux without the agent server.
 */
enum class DeviceArch {
    ARM64,
    ARMV7,
    UNKNOWN;

    val isLinuxSupported: Boolean
        get() = this == ARM64 || this == ARMV7

    val isOpenCodeSupported: Boolean
        get() = this == ARM64

    companion object {
        fun fromSupportedAbis(abis: List<String>): DeviceArch = when {
            abis.any { it.equals("arm64-v8a", ignoreCase = true) } -> ARM64
            abis.any {
                it.equals("armeabi-v7a", ignoreCase = true) || it.equals("armeabi", ignoreCase = true)
            } -> ARMV7
            else -> UNKNOWN
        }
    }
}

enum class LinuxDistro(
    val id: String,
    val displayName: String,
    val versionLabel: String,
    val tagline: String,
    val badgeLabel: String,
    val isExperimental: Boolean,
    val archiveFileName: String,
    val downloadUrl: String,
    val checksumUrl: String,
    val armV7ArchiveFileName: String,
    val armV7DownloadUrl: String,
    val armV7ChecksumUrl: String,
    val minFreeBytes: Long,
    val rootfsDirName: String,
    /** Immutable upstream SHA-256 when the project publishes no checksum file. */
    val pinnedSha256: String? = null,
    val armV7PinnedSha256: String? = null,
) {
    UBUNTU_24_04(
        id = "ubuntu-24.04",
        displayName = "Ubuntu",
        versionLabel = "24.04 LTS",
        tagline = "Stable & Powerful",
        badgeLabel = "Recommended",
        isExperimental = false,
        archiveFileName = "ubuntu-base-24.04.5-base-arm64.tar.gz",
        downloadUrl = "https://cdimages.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.5-base-arm64.tar.gz",
        checksumUrl = "https://cdimages.ubuntu.com/ubuntu-base/releases/24.04/release/SHA256SUMS",
        armV7ArchiveFileName = "ubuntu-base-24.04.5-base-armhf.tar.gz",
        armV7DownloadUrl = "https://cdimages.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.5-base-armhf.tar.gz",
        armV7ChecksumUrl = "https://cdimages.ubuntu.com/ubuntu-base/releases/24.04/release/SHA256SUMS",
        minFreeBytes = 1_200L * 1024L * 1024L, // 1.2 GB free space for rootfs + apt + OpenCode
        rootfsDirName = "rootfs-ubuntu-24.04",
    ),
    DEBIAN_13(
        id = "debian-13",
        displayName = "Debian",
        versionLabel = "13 (Trixie)",
        tagline = "Rock-solid & universal",
        badgeLabel = "Stable",
        isExperimental = false,
        archiveFileName = "debian-trixie-aarch64-pd-v4.29.0.tar.xz",
        downloadUrl = "https://github.com/termux/proot-distro/releases/download/v4.29.0/debian-trixie-aarch64-pd-v4.29.0.tar.xz",
        // The Termux PRoot-Distro project publishes immutable tarballs with SHA-256
        // values embedded in its distribution plug-in; there is no separate checksum file.
        checksumUrl = "",
        armV7ArchiveFileName = "debian-trixie-arm-pd-v4.29.0.tar.xz",
        armV7DownloadUrl = "https://github.com/termux/proot-distro/releases/download/v4.29.0/debian-trixie-arm-pd-v4.29.0.tar.xz",
        armV7ChecksumUrl = "",
        minFreeBytes = 1_200L * 1024L * 1024L,
        rootfsDirName = "rootfs-debian-13",
        pinnedSha256 = "3834a11cbc6496935760bdc20cca7e2c25724d0cd8f5e4926da8fd5ca1857918",
        armV7PinnedSha256 = "99bcba87d8d1c66c0de06259ac0a270eb0a20f8b4af39beb0705d28846d78b90",
    ),
    ALPINE_EXPERIMENTAL(
        id = "alpine-3.25",
        displayName = "Alpine Linux",
        versionLabel = "3.25 (musl)",
        tagline = "Lightweight & Fast",
        badgeLabel = "Experimental",
        isExperimental = true,
        archiveFileName = "alpine-minirootfs-3.25.0-aarch64.tar.gz",
        downloadUrl = "https://dl-cdn.alpinelinux.org/alpine/latest-stable/releases/aarch64/alpine-minirootfs-3.25.0-aarch64.tar.gz",
        checksumUrl = "https://dl-cdn.alpinelinux.org/alpine/latest-stable/releases/aarch64/alpine-minirootfs-3.25.0-aarch64.tar.gz.sha256",
        armV7ArchiveFileName = "alpine-minirootfs-3.25.0-armv7.tar.gz",
        armV7DownloadUrl = "https://dl-cdn.alpinelinux.org/alpine/latest-stable/releases/armv7/alpine-minirootfs-3.25.0-armv7.tar.gz",
        armV7ChecksumUrl = "https://dl-cdn.alpinelinux.org/alpine/latest-stable/releases/armv7/alpine-minirootfs-3.25.0-armv7.tar.gz.sha256",
        minFreeBytes = 500L * 1024L * 1024L, // 500 MB free space
        rootfsDirName = "rootfs-alpine",
    );

    /** Rootfs archive file name for [arch] (ARM64 values remain the defaults). */
    fun archiveFileNameFor(arch: DeviceArch): String =
        if (arch == DeviceArch.ARMV7) armV7ArchiveFileName else archiveFileName

    fun downloadUrlFor(arch: DeviceArch): String =
        if (arch == DeviceArch.ARMV7) armV7DownloadUrl else downloadUrl

    fun checksumUrlFor(arch: DeviceArch): String =
        if (arch == DeviceArch.ARMV7) armV7ChecksumUrl else checksumUrl

    /** Pinned upstream hash for [arch], or null when a checksum file must be fetched. */
    fun pinnedSha256For(arch: DeviceArch): String? =
        if (arch == DeviceArch.ARMV7) armV7PinnedSha256 else pinnedSha256

    /** True for every glibc Debian/Ubuntu rootfs, which use apt/dpkg. */
    val usesApt: Boolean
        get() = this != ALPINE_EXPERIMENTAL

    val shellName: String
        get() = if (this == ALPINE_EXPERIMENTAL) "ash" else "bash"

    val packageManager: String
        get() = if (this == ALPINE_EXPERIMENTAL) "apk" else "apt"

    companion object {
        fun fromId(id: String?): LinuxDistro =
            entries.firstOrNull { it.id == id } ?: UBUNTU_24_04
    }
}

enum class StageStatus {
    PENDING,
    RUNNING,
    DONE,
    FAILED,
}

enum class LinuxStage(val title: String) {
    DOWNLOAD("Downloading Linux Distribution"),
    VERIFY_CHECKSUM("Verifying Image Integrity"),
    EXTRACT("Extracting Files"),
    CONFIGURE_ENV("Setting up Environment"),
    FINALIZE("Finalizing Setup"),
    SMOKE_TEST("Starting Linux"),
}

enum class OpenCodeStage(val title: String) {
    CHECK_ARCH("Check Architecture"),
    COMPATIBILITY("Check Compatibility"),
    DEPENDENCIES("Install Dependencies"),
    DOWNLOAD("Download OpenCode"),
    INSTALL("Install OpenCode"),
    CONFIGURE_PATH("Configure PATH"),
    CONFIGURE_DIRS("Configure Directories"),
    VERIFY_EXEC("Verify Executable"),
    TEST_STARTUP("Test Loopback Server"),
}

data class StageProgress(
    val key: String,
    val title: String,
    val status: StageStatus = StageStatus.PENDING,
    val detail: String = "",
    /** Non-null ONLY when truly measured (bytes downloaded or files extracted). */
    val measuredFraction: Float? = null,
)

data class DevicePreflight(
    val supportedAbis: List<String> = emptyList(),
    val isArm64: Boolean = false,
    val androidVersion: String = "",
    val sdkInt: Int = 0,
    val deviceModel: String = "",
    val freeStorageBytes: Long = 0L,
    val requiredStorageBytes: Long = LinuxDistro.UBUNTU_24_04.minFreeBytes,
    val hasNetwork: Boolean = false,
    val prootBinaryPath: String = "",
    val hasExecutableProot: Boolean = false,
    val hasExecutableLoader: Boolean = false,
    val arch: DeviceArch = DeviceArch.UNKNOWN,
) {
    /** True on ARM64 devices (legacy constructions that only set [isArm64] count as ARM64). */
    val openCodeSupported: Boolean
        get() = isArm64 || arch == DeviceArch.ARM64

    val hasEnoughStorage: Boolean
        get() = freeStorageBytes >= requiredStorageBytes

    val blockingReasons: List<String>
        get() = buildList {
            if (!isArm64 && arch == DeviceArch.UNKNOWN) {
                add("Unsupported CPU ABI (${supportedAbis.joinToString()}). ARM64 (arm64-v8a) or 32-bit ARM (armeabi-v7a) is required for the Ubuntu/Debian/Alpine rootfs.")
            }
            if (!hasExecutableProot || !hasExecutableLoader) {
                add("Bundled PRoot native binaries were not extracted in nativeLibraryDir ($prootBinaryPath).")
            }
            if (!hasEnoughStorage) {
                val freeMb = freeStorageBytes / (1024 * 1024)
                val reqMb = requiredStorageBytes / (1024 * 1024)
                add("Insufficient storage: ${freeMb} MB free, at least ${reqMb} MB required.")
            }
            if (!hasNetwork) {
                add("No active internet connection detected. Connect to Wi-Fi or mobile data to download the Linux image.")
            }
        }

    val canInstall: Boolean
        get() = blockingReasons.isEmpty()
}

enum class AppThemeMode(val id: String, val label: String) {
    SYSTEM("system", "System"),
    LIGHT("light", "Light"),
    DARK("dark", "Dark");

    companion object {
        fun fromId(id: String?): AppThemeMode =
            entries.firstOrNull { it.id == id } ?: SYSTEM
    }
}

data class ApprovedAndroidFolder(
    val uri: String,
    val label: String,
)

enum class OpenCodeLifecyclePhase(val label: String) {
    STOPPED("Stopped"),
    STARTING("Starting"),
    READY("Ready"),
    RECOVERING("Recovering"),
    FAILED("Failed"),
}

data class PersistedInstallState(
    val isLoaded: Boolean = false,
    val setupComplete: Boolean = false,
    val selectedDistro: LinuxDistro = LinuxDistro.UBUNTU_24_04,
    val linuxInstalled: Boolean = false,
    val linuxPrettyName: String = "",
    val linuxArch: String = "",
    val openCodeInstalled: Boolean = false,
    val openCodeVersion: String = "",
    val workspaceFolderUri: String = "",
    val workspaceFolderLabel: String = "",
    val backgroundGuidanceSeen: Boolean = false,
    val serverPassword: String = "",
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val activeChatLocalId: String = "",
    val activeProjectId: String = "",
    val approvedAndroidFolders: List<ApprovedAndroidFolder> = emptyList(),
    val runtimeDesiredRunning: Boolean = false,
    val customEnvVars: Map<String, String> = emptyMap(),
    val defaultCatalogProviderId: String = "",
    val defaultCatalogModelId: String = "",
    val editorFontSizeSp: Int = 14,
    val terminalFontSizeSp: Int = 12,
    val hapticsEnabled: Boolean = true,
    val notificationsEnabled: Boolean = true,
    val announcementBannersEnabled: Boolean = true,
    val pushAnnouncementsEnabled: Boolean = false,
    val pushPermissionAsked: Boolean = false,
    val dismissedAnnouncementIds: Set<String> = emptySet(),
    val chatAgentModeId: String = "agent",
    val chatPermissionPolicyId: String = "approve_for_me",
    val customAgents: List<CustomAgentConfig> = emptyList(),
    val selectedCustomAgentId: String = "",
    /** Provider ids hidden from the model picker (OpenCode Custom providers → Models). */
    val modelPickerProviderId: String = "",
    val reaInstalledComponents: Set<String> = emptySet(),
    val reaSelection: String = "",
    val reaCraftToolsets: List<String> = emptyList(),
    /** Fingerprints of the MCP entries the app last wrote, so user edits can be detected. */
    val reaMcpFingerprints: Map<String, String> = emptyMap(),
    val hiddenProviderIds: Set<String> = emptySet(),
    /** Single model ids ("provider/model") hidden from the model picker. */
    val hiddenModelIds: Set<String> = emptySet(),
    /** Signature of the last acknowledged suspicious-startup notice so it shows once per incident. */
    val dismissedSuspiciousStateSignature: String = "",
    /** True once the pinned static-analysis tools (JADX/apktool/binutils) are installed in Linux. */
    val analysisToolsInstalled: Boolean = false,
    /** Human-readable summary/version of the installed analysis tools. */
    val analysisInstallSummary: String = "",
    /** True once the user acknowledged the authorized-analysis notice (required before first use). */
    val analysisAcknowledged: Boolean = false,
    /** Stall-watchdog silence limit while waiting for the model, seconds; 0 = off. Default 90. */
    val responseTimeoutSec: Int = 90,
) {
    override fun toString(): String =
        "PersistedInstallState(isLoaded=$isLoaded, setupComplete=$setupComplete, distro=${selectedDistro.id}, " +
            "linuxInstalled=$linuxInstalled, openCodeInstalled=$openCodeInstalled, openCodeVersion=$openCodeVersion, " +
            "serverPassword=[REDACTED])"
}

data class RuntimeHealthState(
    val isServiceRunning: Boolean = false,
    val isServerAlive: Boolean = false,
    val lifecyclePhase: OpenCodeLifecyclePhase = OpenCodeLifecyclePhase.STOPPED,
    val port: Int = 4096,
    val serverStartedAtMs: Long = 0L,
    val startupStartedAtMs: Long = 0L,
    val startupStageLabel: String = "",
    val lastHttpCode: Int? = null,
    val lastHealthBody: String = "",
    val lastError: String? = null,
    val lastStartupLogExcerpt: String = "",
    val watchdogAttempts: Int = 0,
    val maxWatchdogAttempts: Int = 3,
    val recoveredAfterProcessDeath: Boolean = false,
    val activeMaintenanceTask: String? = null,
)

data class DiagnosticStepState(
    val number: Int,
    val title: String,
    val subtitle: String,
    val status: StageStatus = StageStatus.PENDING,
    val output: String = "",
    val error: String? = null,
    val durationMs: Long? = null,
)

data class LogEntry(
    val timestamp: String,
    val tag: String,
    val message: String,
    val isError: Boolean = false,
)

data class InstallSessionUiState(
    val isLinuxInstalling: Boolean = false,
    val linuxStages: List<StageProgress> = defaultLinuxStages(),
    val linuxError: String? = null,
    val linuxBytesDownloaded: Long = 0L,
    val linuxBytesTotal: Long = 0L,
    val linuxFilesExtracted: Int = 0,
    val activeLinuxJobId: String? = null,
    val interruptedLinuxStage: String? = null,
    val isOpenCodeInstalling: Boolean = false,
    val openCodeStages: List<StageProgress> = defaultOpenCodeStages(),
    val openCodeError: String? = null,
    val activeOpenCodeJobId: String? = null,
    val interruptedOpenCodeStage: String? = null,
    val installMismatchMessage: String? = null,
    val isDiagnosticsRunning: Boolean = false,
    val diagnosticSteps: List<DiagnosticStepState> = defaultDiagnosticSteps(),
    val runtimeHealth: RuntimeHealthState = RuntimeHealthState(),
    val lastCatalogCapture: String = "",
    val lastCatalogCapturedAtMs: Long = 0L,
)

fun defaultLinuxStages(): List<StageProgress> =
    LinuxStage.entries.map { StageProgress(key = it.name, title = it.title) }

fun defaultOpenCodeStages(): List<StageProgress> =
    OpenCodeStage.entries.map { StageProgress(key = it.name, title = it.title) }

fun defaultDiagnosticSteps(): List<DiagnosticStepState> = listOf(
    DiagnosticStepState(1, "PRoot Native Binaries", "Verify libproot.so & libproot-loader.so in nativeLibraryDir"),
    DiagnosticStepState(2, "Ubuntu 24.04.5 ARM64 Download", "Download official rootfs tarball with HTTP Range resume"),
    DiagnosticStepState(3, "SHA-256 & Safe Extraction", "Verify official SHA256SUMS and extract blocking traversal/unsafe symlinks"),
    DiagnosticStepState(4, "PRoot Boot & Smoke Test", "Run uname -m and cat /etc/os-release inside PRoot"),
    DiagnosticStepState(5, "DNS & apt update", "Configure /etc/resolv.conf and run apt-get update inside Linux"),
    DiagnosticStepState(6, "Install OpenCode (Pinned + SHA-256)", "Download pinned OpenCode release, verify SHA-256 before extract, and run opencode --version"),
    DiagnosticStepState(7, "Loopback Server & Health", "Start opencode serve on 127.0.0.1:4096 with Basic Auth and GET /api/info or /global/health"),
    DiagnosticStepState(8, "Foreground Service Alive Check", "Verify specialUse foreground service uptime & live loopback health probe"),
)
