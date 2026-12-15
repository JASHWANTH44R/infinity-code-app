package com.infinitycode.rea

/**
 * Pinned third-party facts and the REA/Craft Anything component catalog.
 * Pure Kotlin (no Android imports) so planning and validation run on the plain JVM.
 */

data class PinnedNpmPackage(
    val name: String,
    val version: String,
    val integrity: String,
    val shasum: String,
    val tarballUrl: String,
)

data class PinnedBinaryRelease(
    val version: String,
    val assetName: String,
    val sizeBytes: Long,
    val sha256: String,
    val url: String,
)

data class PinnedSkill(
    val id: String,
    val sourceUrl: String,
    /** Raw-content base URL for the exact repository, e.g. https://raw.githubusercontent.com/owner/repo. */
    val rawBaseUrl: String,
    val commit: String,
    /** Folder that holds SKILL.md inside the repository. */
    val folder: String,
    /** Path relative to [folder] -> SHA-256. */
    val files: Map<String, String>,
)

object ReaPinned {
    /** npm registry `dist.integrity` for rea-agents@7.1.0 (pub: sha512 base64). */
    val reaAgents = PinnedNpmPackage(
        name = "rea-agents",
        version = "7.1.0",
        integrity = "sha512-hUVnKHWF5V2E6S8qFzNsCb80Zy4agVynuv1+4ZzHV0Wt8vVZx2M3OESjrOKORLi5fPYysCnWhAoz4mh+obBkFg==",
        shasum = "03a394ee5552626a66df6e00bcaf3fb16e99b688",
        tarballUrl = "https://registry.npmjs.org/rea-agents/-/rea-agents-7.1.0.tgz",
    )

    /** Craft Anything v0.7.0, linux aarch64 (glibc). Hash from the release SHA256SUMS.txt. */
    val craftAnything = PinnedBinaryRelease(
        version = "0.7.0",
        assetName = "craft-anything-0.7.0-linux-aarch64.tar.gz",
        sizeBytes = 70_447_903L,
        sha256 = "6578e92a0749ddef28a97eac93f7a52d73e8599932b34c9c0a0b0c91a3d0c6a9",
        url = "https://github.com/storytold/craft-anything/releases/download/v0.7.0/craft-anything-0.7.0-linux-aarch64.tar.gz",
    )

    /** Upstream REA skill pinned to an exact commit; every shipped file has a SHA-256. */
    val reaSkill = PinnedSkill(
        id = "reverse-engineer-anything",
        sourceUrl = "https://github.com/morluto/rea",
        rawBaseUrl = "https://raw.githubusercontent.com/morluto/rea",
        commit = "a0c65f23dec85c1091c374f54ffb051d892b02a2",
        folder = ".agents/skills/reverse-engineer-anything",
        files = mapOf(
            "SKILL.md" to "ea422ab849427b83eee8427c8d43033fb1d1c554cd893b480ea161d4909b783c",
            "references/android-applications.md" to "faa7f9a4030e2398d3f0588acab7c9b32ae3d51c3f8c9c3a0df74b243530f4a7",
            "references/connection-and-recovery.md" to "e6c97e026f608d23bb90c1c70a503fbfdd66dd60c75bb764616106b50ff8c119",
            "references/desktop-build.md" to "cebc42b6e07a55d6b66bf245f5910802a339f28476768f3e783fe4326c97a0e3",
            "references/environments.md" to "1be68bc9b15e5ace9b731a64125b64eb457ab0276c7961a41b6fa1240d179007",
            "references/evidence-workflows.md" to "ea6eaf1d11bb6d663503017aabc18e4c82b9f1f0277c35fc41ca63dda26ae602",
            "references/javascript-applications.md" to "2e264fbbb39030affa692553e603f6a28bee0cc822456ebfded836936615fb0c",
            "references/native-and-artifacts.md" to "f506c022ae45c098cf4fbff813c940ef221b5904b2eef6c1ce2bfdc99e5b15dd",
            "references/runtime-observation.md" to "b194179c7fc8d5128b6c77046190a21dbf8c003365e11ad540224f1ddab33a94",
        ),
    )

    /** Tool families exposed by rea-agents 7.1.0 (verified from its toolFamilyIds module). */
    val reaToolFamilies: List<String> = listOf(
        "direct", "enhanced", "native", "artifact", "managed", "firmware", "uefi",
        "android", "pcap", "flutter", "frida", "apktool", "jeb", "adb", "browser",
        "electron", "javascript-runtime", "application", "session",
    )

    /** Families whose tools can change the device or the analysed app. */
    val reaChangingFamilies: Set<String> = setOf("frida", "adb", "jeb")

    /** REA_MCP_OUTPUT_SCHEMA_PROFILE accepted values (7.1.0: "full" was removed). */
    val reaOutputSchemaProfiles: List<String> = listOf("off", "compact")

    /** REA_MCP_MAX_RESPONSE_BYTES floor from the package (10 MiB). */
    const val REA_MIN_RESPONSE_BYTES: Long = 10L * 1024L * 1024L

    /** Verified MCP start command: package mcp.json uses `npx -y rea-agents@7.1.0 mcp`. */
    val reaMcpCommand: List<String> = listOf("rea", "mcp")
    val craftMcpCommand: List<String> = listOf("craft-anything-cli", "mcp")
}

enum class ReaDistro { UBUNTU, ALPINE }

enum class ReaInstallKind { ANALYSIS_REUSE, NPM, APT, PIP, BINARY, SKILL }

data class ReaComponent(
    val id: String,
    val label: String,
    val description: String,
    val required: Boolean,
    val kind: ReaInstallKind,
    val dependsOn: List<String>,
    val sizeBytes: Long,
    val supportedDistros: Set<ReaDistro> = setOf(ReaDistro.UBUNTU, ReaDistro.ALPINE),
    val changesThings: Boolean = false,
)

object ReaCatalog {
    private val both = setOf(ReaDistro.UBUNTU, ReaDistro.ALPINE)

    val components: List<ReaComponent> = listOf(
        ReaComponent(
            id = "base",
            label = "Container / base environment",
            description = "The PRoot Linux rootfs and its basic shell environment.",
            required = true,
            kind = ReaInstallKind.ANALYSIS_REUSE,
            dependsOn = emptyList(),
            sizeBytes = 120L * 1024L * 1024L,
        ),
        ReaComponent(
            id = "base-tools",
            label = "Base tools",
            description = "curl, python3, git, unzip and procps used by the other components.",
            required = true,
            kind = ReaInstallKind.APT,
            dependsOn = listOf("base"),
            sizeBytes = 40L * 1024L * 1024L,
        ),
        ReaComponent(
            id = "java",
            label = "Java 21 (headless)",
            description = "Headless OpenJDK used by JADX and apktool. Reused from the analysis tools when present.",
            required = true,
            kind = ReaInstallKind.ANALYSIS_REUSE,
            dependsOn = listOf("base-tools"),
            sizeBytes = 180L * 1024L * 1024L,
        ),
        ReaComponent(
            id = "node",
            label = "Node.js 24",
            description = "Node.js runtime for REA and its MCP server.",
            required = true,
            kind = ReaInstallKind.APT,
            dependsOn = listOf("base-tools"),
            sizeBytes = 90L * 1024L * 1024L,
            supportedDistros = setOf(ReaDistro.UBUNTU),
        ),
        ReaComponent(
            id = "rea",
            label = "REA",
            description = "rea-agents 7.1.0 (npm, integrity-pinned). Provides `rea mcp` and the REA tools.",
            required = true,
            kind = ReaInstallKind.NPM,
            dependsOn = listOf("node"),
            sizeBytes = 60L * 1024L * 1024L,
        ),
        ReaComponent(
            id = "jadx",
            label = "JADX headless MCP",
            description = "Dex to Java decompiler. Reused from the analysis tools when present.",
            required = true,
            kind = ReaInstallKind.ANALYSIS_REUSE,
            dependsOn = listOf("java"),
            sizeBytes = 45L * 1024L * 1024L,
        ),
        ReaComponent(
            id = "apktool",
            label = "apktool",
            description = "APK unpacking/repacking. Reused from the analysis tools when present.",
            required = true,
            kind = ReaInstallKind.ANALYSIS_REUSE,
            dependsOn = listOf("java"),
            sizeBytes = 12L * 1024L * 1024L,
        ),
        ReaComponent(
            id = "mcp-launcher",
            label = "MCP launcher",
            description = "Wrapper that starts REA from the installed npm package.",
            required = true,
            kind = ReaInstallKind.NPM,
            dependsOn = listOf("rea"),
            sizeBytes = 2L * 1024L * 1024L,
        ),
        ReaComponent(
            id = "native",
            label = "Native tools (objdump, rizin)",
            description = "binutils objdump/readelf and rizin for native binaries.",
            required = false,
            kind = ReaInstallKind.APT,
            dependsOn = listOf("base-tools"),
            sizeBytes = 60L * 1024L * 1024L,
            changesThings = false,
        ),
        ReaComponent(
            id = "adb",
            label = "ADB",
            description = "Android platform tools for on-device inspection (changes things when used).",
            required = false,
            kind = ReaInstallKind.APT,
            dependsOn = listOf("base"),
            sizeBytes = 6L * 1024L * 1024L,
            changesThings = true,
        ),
        ReaComponent(
            id = "hermes",
            label = "Hermes decompiler",
            description = "hermes-dec for React Native bytecode.",
            required = false,
            kind = ReaInstallKind.PIP,
            dependsOn = listOf("base-tools"),
            sizeBytes = 8L * 1024L * 1024L,
        ),
        ReaComponent(
            id = "gdb",
            label = "Debugger (gdb)",
            description = "gdb for native debugging (changes things when used).",
            required = false,
            kind = ReaInstallKind.APT,
            dependsOn = listOf("base-tools"),
            sizeBytes = 60L * 1024L * 1024L,
            changesThings = true,
        ),
        ReaComponent(
            id = "binwalk",
            label = "Firmware tools (binwalk)",
            description = "binwalk for firmware/image extraction.",
            required = false,
            kind = ReaInstallKind.APT,
            dependsOn = listOf("base-tools"),
            sizeBytes = 15L * 1024L * 1024L,
        ),
        ReaComponent(
            id = "craft",
            label = "Craft Anything",
            description = "Pinned craft-anything-cli 0.7.0 binary (evidence/craft engine). Independent of REA.",
            required = false,
            kind = ReaInstallKind.BINARY,
            dependsOn = emptyList(),
            sizeBytes = ReaPinned.craftAnything.sizeBytes,
            supportedDistros = setOf(ReaDistro.UBUNTU),
        ),
    ).also { list ->
        val ids = list.map { it.id }.toSet()
        require(list.size == ids.size) { "duplicate component id" }
        require(list.all { c -> c.dependsOn.all { it in ids } }) { "unknown dependency" }
    }

    fun byId(id: String): ReaComponent? = components.firstOrNull { it.id == id }

    val requiredIds: Set<String> get() = components.filter { it.required }.map { it.id }.toSet()
}

data class ReaInstallPlan(
    /** Steps in dependency order (dependencies first), excluding already-installed ones. */
    val steps: List<ReaComponent>,
    val skippedInstalled: List<String>,
    val unsupportedForDistro: List<String>,
    val totalDownloadBytes: Long,
)

data class ReaFreeSpaceCheck(
    val fits: Boolean,
    val requiredBytes: Long,
    val availableBytes: Long,
)

object ReaInstallPlanner {

    /** Extra room for extraction and caches. */
    const val DISK_HEADROOM_RATIO: Double = 1.25

    fun plan(
        selectedIds: Set<String>,
        installedIds: Set<String>,
        distro: ReaDistro,
    ): ReaInstallPlan {
        val order = mutableListOf<String>()
        val visiting = mutableSetOf<String>()
        val visited = mutableSetOf<String>()

        fun visit(id: String) {
            if (id in visited) return
            if (!visiting.add(id)) return // cycle guard
            val component = ReaCatalog.byId(id) ?: return
            component.dependsOn.forEach(::visit)
            visiting.remove(id)
            visited.add(id)
            order += id
        }
        selectedIds.forEach(::visit)

        val steps = mutableListOf<ReaComponent>()
        val skipped = mutableListOf<String>()
        val unsupported = mutableListOf<String>()
        for (id in order) {
            val component = ReaCatalog.byId(id) ?: continue
            if (component.id in installedIds) {
                skipped += id
                continue
            }
            if (distro !in component.supportedDistros) {
                unsupported += id
                continue
            }
            steps += component
        }
        return ReaInstallPlan(
            steps = steps,
            skippedInstalled = skipped,
            unsupportedForDistro = unsupported,
            totalDownloadBytes = steps.sumOf { it.sizeBytes },
        )
    }

    fun checkFreeSpace(requiredBytes: Long, availableBytes: Long): ReaFreeSpaceCheck {
        val needed = (requiredBytes * DISK_HEADROOM_RATIO).toLong()
        return ReaFreeSpaceCheck(
            fits = availableBytes >= needed,
            requiredBytes = needed,
            availableBytes = availableBytes,
        )
    }
}