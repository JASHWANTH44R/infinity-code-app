package com.infinitycode.engine

import android.content.Context
import com.infinitycode.data.InstallPreferencesRepository
import com.infinitycode.mcp.OpenCodeConfigPaths
import com.infinitycode.viewmodel.FoundSkill
import com.infinitycode.viewmodel.GitHubSource
import com.infinitycode.viewmodel.OpenCodeSkillsLogic
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

data class SkillInfo(
    val id: String,
    val name: String,
    val description: String,
    val source: String,
    val enabled: Boolean,
)

data class SkillDiscovery(
    val skills: List<FoundSkill>,
    val treePaths: List<String>,
    val ref: String,
)

/**
 * Reads, adds, turns off and removes OpenCode skills.
 *
 * Skills live in `<rootfs>/root/.config/opencode/skills/<id>/SKILL.md` (AntiGem's layout). Turning a
 * skill off writes OpenCode's own `policies` config (`{action: "skill.use", resource: id,
 * effect: "deny"}`) through [OpenCodeConfigEditor]; OpenCode rules, verified against the config
 * schema (`policies` with the `skill.use` action).
 *
 * Downloads use the public GitHub API only. Nothing is executed; files are copied.
 */
class SkillRepository(context: Context) {

    private val appContext = context.applicationContext
    private val prefsRepo = InstallPreferencesRepository(appContext)
    private val proot = ProotRunner(appContext)
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private suspend fun rootfs(): File? {
        val prefs = prefsRepo.getSnapshotOrNull() ?: return null
        val dir = proot.rootfsDir(prefs.selectedDistro)
        return dir.takeIf { it.exists() }
    }

    private suspend fun skillsDir(): File? {
        val root = rootfs() ?: return null
        return File(root, "root/.config/opencode/skills")
    }

    suspend fun listSkills(): List<SkillInfo> = withContext(Dispatchers.IO) {
        val dir = skillsDir() ?: return@withContext emptyList()
        val disabled = readDisabledSkills()
        (dir.listFiles() ?: emptyArray())
            .filter { it.isDirectory }
            .mapNotNull { folder ->
                val skillMd = File(folder, "SKILL.md")
                if (!skillMd.isFile) return@mapNotNull null
                val front = parseFrontMatter(skillMd)
                SkillInfo(
                    id = folder.name,
                    name = front.first ?: folder.name,
                    description = front.second,
                    source = readSourceFile(folder),
                    enabled = folder.name !in disabled,
                )
            }
            .sortedBy { it.name.lowercase() }
    }

    suspend fun discover(source: GitHubSource): Result<SkillDiscovery> = withContext(Dispatchers.IO) {
        runCatching {
            val ref = source.ref ?: defaultBranch(source)
            val tree = fetchTree(source, ref)
            val found = OpenCodeSkillsLogic.skillFoldersFromTree(tree, source.subPath)
            if (found.isEmpty()) throw SkillException("No folder with a SKILL.md was found in that repository.")
            SkillDiscovery(skills = found, treePaths = tree, ref = ref)
        }
    }

    suspend fun addSkills(
        source: GitHubSource,
        discovery: SkillDiscovery,
        selectedFolders: List<String>,
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = skillsDir() ?: throw SkillException("Linux environment is not ready.")
            val added = mutableListOf<String>()
            selectedFolders.forEach { folderPath ->
                if (!OpenCodeSkillsLogic.isPathSafe(folderPath)) {
                    throw SkillException("Rejected an unsafe skill path: $folderPath")
                }
                val id = folderPath.trim('/').substringAfterLast('/')
                val target = File(dir, id)
                val files = discovery.treePaths.filter { it == folderPath || it.startsWith("$folderPath/") }
                    .filter { !it.endsWith("/") }
                if (files.isEmpty()) throw SkillException("Skill '$id' has no files.")
                if (files.size > OpenCodeSkillsLogic.MAX_FILES_PER_SKILL) {
                    throw SkillException("Skill '$id' has too many files (${files.size}).")
                }
                files.forEach { path ->
                    val relative = path.removePrefix("$folderPath/").ifBlank { path.substringAfterLast('/') }
                    if (!OpenCodeSkillsLogic.isPathSafe(relative)) {
                        throw SkillException("Rejected an unsafe file path: $path")
                    }
                    val bytes = downloadRaw(source, discovery.ref, path)
                    if (bytes.size > OpenCodeSkillsLogic.MAX_FILE_BYTES) {
                        throw SkillException("File '$path' is too large (${bytes.size} bytes).")
                    }
                    val out = File(target, relative)
                    out.parentFile?.mkdirs()
                    out.writeBytes(bytes)
                }
                val sourcePage = "https://github.com/${source.owner}/${source.repo}/tree/${discovery.ref}/$folderPath"
                File(target, ".infinity-source.json").writeText(
                    JSONObject()
                        .put("owner", source.owner)
                        .put("repo", source.repo)
                        .put("ref", discovery.ref)
                        .put("folder", folderPath)
                        .put("source", "${source.owner}/${source.repo}")
                        .put("html_url", sourcePage)
                        .toString(),
                )
                added += id
            }
            added
        }
    }

    /** Re-downloads a skill from the source recorded when it was added. */
    suspend fun resync(id: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = skillsDir() ?: throw SkillException("Linux environment is not ready.")
            val folder = File(dir, id)
            val sourceFile = File(folder, ".infinity-source.json")
            if (!sourceFile.isFile) throw SkillException("This skill has no saved source link to update from.")
            val obj = JSONObject(sourceFile.readText())
            val source = GitHubSource(
                owner = obj.optString("owner"),
                repo = obj.optString("repo"),
                ref = obj.optString("ref").ifBlank { null },
                subPath = "",
            )
            val folderPath = obj.optString("folder")
            if (!OpenCodeSkillsLogic.isPathSafe(folderPath)) throw SkillException("Saved source path is unsafe.")
            val discovery = discover(source).getOrThrow()
            folder.deleteRecursively()
            addSkills(source, discovery, listOf(folderPath)).getOrThrow()
            Unit
        }
    }

    /** Writes or clears the OpenCode `skill.use` deny policy for [id]. */
    suspend fun setEnabled(id: String, enabled: Boolean): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val root = rootfs() ?: throw SkillException("Linux environment is not ready.")
            val config = OpenCodeConfigPaths.defaultConfig(root)
            OpenCodeSkillPolicies.setEnabled(config, id, enabled).getOrThrow()
        }
    }

    suspend fun removeSkill(id: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = skillsDir() ?: throw SkillException("Linux environment is not ready.")
            File(dir, id).deleteRecursively()
            setEnabled(id, true).getOrThrow()
        }
    }

    private suspend fun readDisabledSkills(): Set<String> {
        val root = rootfs() ?: return emptySet()
        val config = OpenCodeConfigPaths.defaultConfig(root)
        return OpenCodeSkillPolicies.disabledIds(config)
    }

    private fun parseFrontMatter(file: File): Pair<String?, String> {
        val text = runCatching { file.readText().take(4096) }.getOrDefault("")
        var name: String? = null
        var description = ""
        text.lineSequence().take(40).forEach { line ->
            val trimmed = line.trim()
            when {
                trimmed.startsWith("name:", ignoreCase = true) && name == null ->
                    name = trimmed.substringAfter(':').trim().trim('"')
                trimmed.startsWith("description:", ignoreCase = true) && description.isBlank() ->
                    description = trimmed.substringAfter(':').trim().trim('"')
            }
        }
        return name to description
    }

    private fun readSourceFile(folder: File): String {
        val file = File(folder, ".infinity-source.json")
        if (!file.isFile) return ""
        return runCatching {
            val obj = JSONObject(file.readText())
            obj.optString("source", "").ifBlank {
                val owner = obj.optString("owner", "")
                val repo = obj.optString("repo", "")
                if (owner.isNotBlank() && repo.isNotBlank()) "$owner/$repo" else obj.optString("html_url", "")
            }
        }.getOrDefault("")
    }

    private fun defaultBranch(source: GitHubSource): String {
        val body = githubGet("https://api.github.com/repos/${source.owner}/${source.repo}") ?: return "main"
        return JSONObject(body).optString("default_branch", "main").ifBlank { "main" }
    }

    private fun fetchTree(source: GitHubSource, ref: String): List<String> {
        val body = githubGet("https://api.github.com/repos/${source.owner}/${source.repo}/git/trees/$ref?recursive=1")
            ?: return emptyList()
        val tree = JSONObject(body).optJSONArray("tree") ?: return emptyList()
        val paths = mutableListOf<String>()
        for (i in 0 until tree.length()) {
            val item = tree.optJSONObject(i) ?: continue
            if (item.optString("type") == "blob") paths.add(item.optString("path"))
        }
        return paths
    }

    private fun downloadRaw(source: GitHubSource, ref: String, path: String): ByteArray {
        val url = "https://raw.githubusercontent.com/${source.owner}/${source.repo}/$ref/$path"
        val req = Request.Builder().url(url).header("Accept", "application/vnd.github.raw").get().build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw SkillException("Could not download $path (HTTP ${resp.code}).")
            return resp.body?.bytes() ?: ByteArray(0)
        }
    }

    private fun githubGet(url: String): String? {
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .get()
            .build()
        http.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val rateLimited = resp.header("X-RateLimit-Remaining") == "0"
                throw SkillException(
                    if (rateLimited) {
                        "GitHub rate limit reached. Try again later."
                    } else {
                        "GitHub returned HTTP ${resp.code}."
                    },
                )
            }
            return body
        }
    }

    class SkillException(message: String) : Exception(message)
}

private suspend fun InstallPreferencesRepository.getSnapshotOrNull() =
    runCatching { getSnapshot() }.getOrNull()