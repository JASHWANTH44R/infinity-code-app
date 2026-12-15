package com.infinitycode.viewmodel

/**
 * Plain-Kotlin decisions for the OpenCode Skills page: GitHub source parsing, SKILL.md discovery,
 * path-safety, and message selection. No Android imports, tested on plain JVM.
 */

data class GitHubSource(
    val owner: String,
    val repo: String,
    val ref: String? = null,
    val subPath: String = "",
)

data class FoundSkill(
    val folder: String,
    val name: String,
)

sealed interface SkillDiscoveryError {
    data object InvalidSource : SkillDiscoveryError
    data object RateLimited : SkillDiscoveryError
    data object Offline : SkillDiscoveryError
    data class Http(val code: Int) : SkillDiscoveryError
    data object NoSkillsFound : SkillDiscoveryError
}

object OpenCodeSkillsLogic {

    /** Max files copied for one skill and per-file size cap, to keep downloads bounded. */
    const val MAX_FILES_PER_SKILL = 200
    const val MAX_FILE_BYTES = 512 * 1024

    private val OWNER_REPO = Regex("^([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+)(?:/(.+))?$")

    /** Accepts `owner/repo`, `owner/repo/sub/path`, or a github.com URL (tree/blob links included). */
    fun parseSource(raw: String): GitHubSource? {
        val input = raw.trim()
        if (input.isEmpty()) return null
        if (input.startsWith("http://") || input.startsWith("https://")) {
            return parseUrl(input)
        }
        val match = OWNER_REPO.matchEntire(input) ?: return null
        val owner = match.groupValues[1]
        val repo = match.groupValues[2].removeSuffix(".git")
        val rest = match.groupValues[3].trim('/')
        return GitHubSource(owner, repo, ref = null, subPath = rest)
    }

    private fun parseUrl(input: String): GitHubSource? {
        val withoutScheme = input.removePrefix("https://").removePrefix("http://")
        val hostAndPath = withoutScheme.substringBefore('?').substringBefore('#')
        val segments = hostAndPath.split('/').filter { it.isNotBlank() }
        if (segments.size < 3) return null
        val host = segments[0].lowercase()
        if (host != "github.com" && host != "www.github.com") return null
        val owner = segments[1]
        val repo = segments[2].removeSuffix(".git")
        if (owner.isBlank() || repo.isBlank()) return null
        // .../tree/<ref>/<path...> or .../blob/<ref>/<path...>
        val marker = segments.getOrNull(3)
        if (marker == "tree" || marker == "blob") {
            val ref = segments.getOrNull(4)
            val subPath = segments.drop(5).joinToString("/")
            return GitHubSource(owner, repo, ref = ref, subPath = subPath)
        }
        return GitHubSource(owner, repo)
    }

    /** Every folder that contains a SKILL.md, restricted to [subPath] when given. */
    fun skillFoldersFromTree(treePaths: List<String>, subPath: String = ""): List<FoundSkill> {
        val prefix = subPath.trim('/').let { if (it.isEmpty()) "" else "$it/" }
        return treePaths
            .filter { it.endsWith("/SKILL.md") || it == "SKILL.md" }
            .map { it.substringBeforeLast("/").trim('/') }
            .filter { it.isNotEmpty() }
            .filter { prefix.isEmpty() || it == prefix.trimEnd('/') || it.startsWith(prefix) }
            .map { FoundSkill(folder = it, name = it.substringAfterLast('/')) }
            .distinctBy { it.folder }
            .sortedBy { it.name.lowercase() }
    }

    /** Rejects absolute paths and any `..` traversal; allows normal nested relative paths. */
    fun isPathSafe(path: String): Boolean {
        val p = path.trim()
        if (p.isEmpty()) return true
        if (p.startsWith("/") || p.startsWith("\\")) return false
        if (p.contains('\\')) return false
        return p.split('/').none { it == ".." }
    }

    /** The skill's id is its folder name, applied as OpenCode's `skill.use` policy resource. */
    fun policyResource(name: String): String = name.trim()

    fun discoveryErrorFor(httpCode: Int, rateLimitRemainingZero: Boolean): SkillDiscoveryError = when {
        rateLimitRemainingZero -> SkillDiscoveryError.RateLimited
        httpCode == 404 -> SkillDiscoveryError.NoSkillsFound
        httpCode == 403 -> SkillDiscoveryError.RateLimited
        else -> SkillDiscoveryError.Http(httpCode)
    }
}