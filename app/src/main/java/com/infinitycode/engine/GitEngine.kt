package com.infinitycode.engine

import android.system.Os
import com.infinitycode.model.LinuxDistro
import com.infinitycode.security.LogRedactor
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class GitCommandResult(
    val exitCode: Int,
    val output: String,
) {
    val isSuccess: Boolean get() = exitCode == 0
}

data class GitFileChange(
    val path: String,
    val indexStatus: Char,
    val workTreeStatus: Char,
    val isConflicted: Boolean = false,
) {
    val isStaged: Boolean
        get() = !isConflicted && indexStatus != ' ' && indexStatus != '?'

    val isUnstaged: Boolean
        get() = !isConflicted && workTreeStatus != ' ' && workTreeStatus != '?'

    val isUntracked: Boolean
        get() = indexStatus == '?' && workTreeStatus == '?'

    val statusBadge: String
        get() = when {
            isConflicted -> "CONFLICT ($indexStatus$workTreeStatus)"
            isUntracked -> "UNTRACKED"
            isStaged && isUnstaged -> "STAGED+MOD"
            isStaged -> when (indexStatus) {
                'A' -> "ADDED"
                'M' -> "STAGED"
                'D' -> "DELETED"
                'R' -> "RENAMED"
                else -> "STAGED"
            }
            else -> when (workTreeStatus) {
                'M' -> "MODIFIED"
                'D' -> "DELETED"
                else -> "$indexStatus$workTreeStatus"
            }
        }
}

data class GitStatusSnapshot(
    val isGitRepo: Boolean,
    val branch: String = "",
    val trackingBranch: String? = null,
    val aheadCount: Int = 0,
    val behindCount: Int = 0,
    val files: List<GitFileChange> = emptyList(),
) {
    val stagedFiles: List<GitFileChange> get() = files.filter { it.isStaged }
    val unstagedFiles: List<GitFileChange> get() = files.filter { it.isUnstaged }
    val untrackedFiles: List<GitFileChange> get() = files.filter { it.isUntracked }
    val conflictedFiles: List<GitFileChange> get() = files.filter { it.isConflicted }
    val hasConflicts: Boolean get() = conflictedFiles.isNotEmpty()
    val isClean: Boolean get() = isGitRepo && files.isEmpty()
}

data class GitBranchInfo(
    val name: String,
    val isCurrent: Boolean,
    val shortCommit: String = "",
    val upstream: String = "",
)

data class GitCommitEntry(
    val hash: String,
    val shortHash: String,
    val authorName: String,
    val authorEmail: String,
    val timestampEpochSec: Long,
    val subject: String,
)

data class GitUserIdentity(
    val name: String = "",
    val email: String = "",
)

data class GitOperationOutcome(
    val success: Boolean,
    val message: String,
    val rawOutput: String = "",
    val workspaceMutated: Boolean = false,
)

interface GitCommandRunner {
    suspend fun run(
        workDir: File,
        args: List<String>,
        extraEnv: Map<String, String> = emptyMap(),
        timeoutSeconds: Long = 120L,
    ): GitCommandResult

    /**
     * Directory where ephemeral `GIT_ASKPASS` helper scripts should be placed so the git
     * process can execute them.
     */
    fun askPassHostDir(): File

    /**
     * Converts the host [scriptFile] path into the path seen by the git process
     * (e.g., `/tmp/git-askpass-xxx.sh` inside PRoot).
     */
    fun askPassProcessPath(scriptFile: File): String
}

class ProotGitCommandRunner(
    private val prootRunner: ProotRunner,
    private val distroProvider: () -> LinuxDistro,
) : GitCommandRunner {

    override fun askPassHostDir(): File {
        val rootfs = prootRunner.rootfsDir(distroProvider())
        return File(rootfs, "tmp").apply { mkdirs() }
    }

    override fun askPassProcessPath(scriptFile: File): String {
        val rootfs = prootRunner.rootfsDir(distroProvider())
        return WorkspacePathGuard.toGuestLinuxPath(rootfs, scriptFile)
    }

    override suspend fun run(
        workDir: File,
        args: List<String>,
        extraEnv: Map<String, String>,
        timeoutSeconds: Long,
    ): GitCommandResult = withContext(Dispatchers.IO) {
        val distro = distroProvider()
        val rootfs = prootRunner.rootfsDir(distro)
        val guestWorkDir = WorkspacePathGuard.toGuestLinuxPath(rootfs, workDir)
        val pb = prootRunner.buildProcessBuilder(
            distro = distro,
            guestCommand = listOf("git") + args,
            extraEnv = extraEnv + mapOf("GIT_TERMINAL_PROMPT" to "0"),
            workingDirectory = guestWorkDir,
            mergeStderr = true,
        )
        val process = pb.start()
        val output = StringBuilder()
        try {
            BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    output.appendLine(line)
                }
            }
            val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                throw IOException("Git command timed out after ${timeoutSeconds}s.")
            }
            GitCommandResult(exitCode = process.exitValue(), output = output.toString().trim())
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }
}

class HostGitCommandRunner(
    private val tempDir: File,
    private val gitExecutable: String = "git",
) : GitCommandRunner {

    override fun askPassHostDir(): File = tempDir.apply { mkdirs() }

    override fun askPassProcessPath(scriptFile: File): String = scriptFile.absolutePath

    override suspend fun run(
        workDir: File,
        args: List<String>,
        extraEnv: Map<String, String>,
        timeoutSeconds: Long,
    ): GitCommandResult = withContext(Dispatchers.IO) {
        val pb = ProcessBuilder(listOf(gitExecutable) + args).apply {
            directory(workDir)
            redirectErrorStream(true)
            environment()["GIT_TERMINAL_PROMPT"] = "0"
            extraEnv.forEach { (k, v) -> environment()[k] = v }
        }
        val process = pb.start()
        val output = StringBuilder()
        try {
            BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    output.appendLine(line)
                }
            }
            val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                throw IOException("Git command timed out after ${timeoutSeconds}s.")
            }
            GitCommandResult(exitCode = process.exitValue(), output = output.toString().trim())
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }
}

/**
 * Workspace-confined Git client engine.
 *
 * Security guarantees:
 * 1. Every operation and file path is strictly verified inside the active project root via
 *    [WorkspacePathGuard] — relative traversal (`..`) and symlink escapes are rejected.
 * 2. Credentials are NEVER embedded in remote URLs or written to `.git/config`. HTTPS PATs
 *    are passed strictly via an ephemeral `chmod 700` `GIT_ASKPASS` script deleted in `finally`.
 * 3. All command outputs and error messages are redacted through [LogRedactor] using the
 *    active credential as an explicit secret.
 * 4. Destructive operations (`push --force-with-lease` and `reset --hard`) require explicit
 *    boolean confirmation flags or fail closed with [SecurityException].
 */
class GitEngine(
    private val runner: GitCommandRunner,
) {

    companion object {
        private val BRANCH_NAME_REGEX = Regex("""^[A-Za-z0-9._/\-]{1,120}$""")
        private val CONFLICT_CODES = setOf("UU", "AA", "DD", "AU", "UA", "DU", "UD")
        private val EMBEDDED_URL_CREDS = Regex("""^[a-zA-Z][a-zA-Z0-9+.\-]*://[^/\s@]+@""")

        fun validateRemoteUrlNoEmbeddedCredentials(rawUrl: String): String {
            val url = rawUrl.trim()
            if (url.isEmpty()) throw IllegalArgumentException("Repository URL cannot be empty.")
            if (url.startsWith("-")) throw IllegalArgumentException("Repository URL cannot start with '-'.")
            if (EMBEDDED_URL_CREDS.containsMatchIn(url)) {
                throw SecurityException(
                    "Do not embed usernames, passwords, or tokens in the Git URL. Store your PAT in Git Credentials so it is passed securely via ephemeral GIT_ASKPASS."
                )
            }
            val lower = url.lowercase()
            val allowedScheme = lower.startsWith("https://") ||
                lower.startsWith("http://") ||
                lower.startsWith("ssh://") ||
                lower.startsWith("git@") ||
                lower.startsWith("file://")
            if (!allowedScheme) {
                throw IllegalArgumentException("Unsupported Git remote URL scheme. Use https://, ssh://, or git@.")
            }
            return url
        }

        fun validateBranchName(rawName: String): String {
            val name = rawName.trim()
            if (name.isEmpty()) throw IllegalArgumentException("Branch name cannot be empty.")
            if (name.startsWith("-") || name.contains("..") || name.endsWith("/") || name.endsWith(".lock")) {
                throw IllegalArgumentException("Invalid Git branch name: '$name'.")
            }
            if (!BRANCH_NAME_REGEX.matches(name)) {
                throw IllegalArgumentException("Branch name contains unsupported characters.")
            }
            return name
        }

        fun parsePorcelainStatus(output: String): GitStatusSnapshot {
            if (output.isBlank()) {
                return GitStatusSnapshot(isGitRepo = true)
            }
            var branch = ""
            var tracking: String? = null
            var ahead = 0
            var behind = 0
            val files = mutableListOf<GitFileChange>()

            for (rawLine in output.lines()) {
                if (rawLine.isEmpty()) continue
                if (rawLine.startsWith("## ")) {
                    val header = rawLine.removePrefix("## ").trim()
                    val withoutNoCommits = header.removePrefix("No commits yet on ").removePrefix("Initial commit on ")
                    val bracketIdx = withoutNoCommits.indexOf(" [")
                    val branchPart = if (bracketIdx >= 0) withoutNoCommits.substring(0, bracketIdx) else withoutNoCommits
                    val statsPart = if (bracketIdx >= 0) withoutNoCommits.substring(bracketIdx + 2).trimEnd(']') else ""

                    val dotsIdx = branchPart.indexOf("...")
                    if (dotsIdx >= 0) {
                        branch = branchPart.substring(0, dotsIdx).trim()
                        tracking = branchPart.substring(dotsIdx + 3).trim().ifBlank { null }
                    } else {
                        branch = branchPart.trim()
                    }
                    Regex("""ahead\s+(\d+)""").find(statsPart)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { ahead = it }
                    Regex("""behind\s+(\d+)""").find(statsPart)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { behind = it }
                    continue
                }
                if (rawLine.length < 4) continue
                val x = rawLine[0]
                val y = rawLine[1]
                val rawPath = rawLine.substring(3).trim().removeSurrounding("\"")
                val code = "$x$y"
                val conflicted = code in CONFLICT_CODES
                files.add(
                    GitFileChange(
                        path = rawPath,
                        indexStatus = x,
                        workTreeStatus = y,
                        isConflicted = conflicted,
                    )
                )
            }

            return GitStatusSnapshot(
                isGitRepo = true,
                branch = branch.ifBlank { "HEAD" },
                trackingBranch = tracking,
                aheadCount = ahead,
                behindCount = behind,
                files = files,
            )
        }

        fun parseBranches(output: String): List<GitBranchInfo> {
            if (output.isBlank()) return emptyList()
            return output.lines().mapNotNull { line ->
                val trimmed = line.trim()
                if (trimmed.isEmpty()) return@mapNotNull null
                val parts = trimmed.split("|")
                val headMark = parts.getOrNull(0).orEmpty().trim()
                val name = parts.getOrNull(1).orEmpty().trim()
                if (name.isEmpty()) return@mapNotNull null
                GitBranchInfo(
                    name = name,
                    isCurrent = headMark == "*",
                    shortCommit = parts.getOrNull(2).orEmpty().trim(),
                    upstream = parts.getOrNull(3).orEmpty().trim(),
                )
            }
        }

        fun parseLog(output: String): List<GitCommitEntry> {
            if (output.isBlank()) return emptyList()
            return output.lines().mapNotNull { line ->
                if (line.isBlank()) return@mapNotNull null
                val parts = line.split('\u001f')
                if (parts.size < 6) return@mapNotNull null
                GitCommitEntry(
                    hash = parts[0],
                    shortHash = parts[1],
                    authorName = parts[2],
                    authorEmail = parts[3],
                    timestampEpochSec = parts[4].toLongOrNull() ?: 0L,
                    subject = parts[5],
                )
            }
        }
    }

    private fun requireProjectRoot(projectRoot: File): File {
        val canonical = WorkspacePathGuard.normalizeRoot(projectRoot)
        if (!canonical.isDirectory) {
            throw IOException("Project workspace directory does not exist: ${canonical.path}")
        }
        return canonical
    }

    private fun validateProjectRelativePaths(projectRoot: File, paths: List<String>): List<String> {
        val canonicalRoot = requireProjectRoot(projectRoot)
        return paths.map { rawPath ->
            val trimmed = rawPath.trim()
            if (trimmed.isEmpty()) throw IllegalArgumentException("File path cannot be empty.")
            if (trimmed.startsWith("-")) throw WorkspaceEscapeException("Path cannot start with '-': $trimmed")
            // Handle rename syntax "old -> new" by checking both sides if present
            val targetPaths = if (trimmed.contains(" -> ")) trimmed.split(" -> ") else listOf(trimmed)
            val resolvedRelatives = targetPaths.map { part ->
                val target = WorkspacePathGuard.resolveInside(canonicalRoot, part.trim())
                WorkspacePathGuard.relativePathFromRoot(canonicalRoot, target)
            }
            resolvedRelatives.last()
        }
    }

    private suspend fun <T> withEphemeralAskPass(
        username: String?,
        token: String?,
        block: suspend (extraEnv: Map<String, String>, knownSecrets: List<String>) -> T,
    ): T {
        val cleanToken = token?.trim().orEmpty()
        if (cleanToken.isEmpty()) {
            return block(emptyMap(), emptyList())
        }
        val cleanUser = username?.trim().orEmpty().ifBlank { "x-access-token" }
        val askPassDir = runner.askPassHostDir().apply { mkdirs() }
        val scriptFile = File(askPassDir, "git-askpass-${UUID.randomUUID()}.sh")
        val envSecretUser = "IC_GIT_USER_${UUID.randomUUID().toString().replace("-", "").take(8)}"
        val envSecretToken = "IC_GIT_TOKEN_${UUID.randomUUID().toString().replace("-", "").take(8)}"

        val scriptContent = """
            #!/bin/sh
            case "$1" in
              *Username*|*username*) printf '%s\n' "${'$'}$envSecretUser" ;;
              *) printf '%s\n' "${'$'}$envSecretToken" ;;
            esac
        """.trimIndent() + "\n"

        try {
            scriptFile.writeText(scriptContent)
            scriptFile.setReadable(false, false)
            scriptFile.setWritable(false, false)
            scriptFile.setExecutable(false, false)
            scriptFile.setReadable(true, true)
            scriptFile.setWritable(true, true)
            scriptFile.setExecutable(true, true)
            runCatching { Os.chmod(scriptFile.absolutePath, 0b111_000_000) }

            val processPath = runner.askPassProcessPath(scriptFile)
            val env = mapOf(
                "GIT_ASKPASS" to processPath,
                "GIT_TERMINAL_PROMPT" to "0",
                "GCM_INTERACTIVE" to "never",
                envSecretUser to cleanUser,
                envSecretToken to cleanToken,
            )
            return block(env, listOf(cleanToken))
        } finally {
            runCatching {
                if (scriptFile.exists()) {
                    scriptFile.writeText("")
                    scriptFile.delete()
                }
            }
        }
    }

    suspend fun init(projectRoot: File): GitOperationOutcome {
        val root = requireProjectRoot(projectRoot)
        val res = runner.run(root, listOf("init", "-b", "main"))
        val finalRes = if (!res.isSuccess && res.output.contains("unknown switch", ignoreCase = true)) {
            runner.run(root, listOf("init"))
        } else {
            res
        }
        val safeOut = LogRedactor.redact(finalRes.output)
        return GitOperationOutcome(
            success = finalRes.isSuccess,
            message = if (finalRes.isSuccess) "Initialized Git repository." else "Git init failed: $safeOut",
            rawOutput = safeOut,
            workspaceMutated = finalRes.isSuccess,
        )
    }

    suspend fun cloneIntoProject(
        projectRoot: File,
        remoteUrl: String,
        targetSubdir: String = ".",
        authUsername: String? = null,
        authToken: String? = null,
    ): GitOperationOutcome {
        val root = requireProjectRoot(projectRoot)
        val validatedUrl = validateRemoteUrlNoEmbeddedCredentials(remoteUrl)
        val targetDir = WorkspacePathGuard.resolveInside(root, targetSubdir)
        val relTarget = WorkspacePathGuard.relativePathFromRoot(root, targetDir).ifBlank { "." }

        return withEphemeralAskPass(authUsername, authToken) { extraEnv, secrets ->
            val res = runner.run(
                workDir = root,
                args = listOf("clone", "--", validatedUrl, relTarget),
                extraEnv = extraEnv,
                timeoutSeconds = 240L,
            )
            val safeOut = LogRedactor.redact(res.output, secrets)
            GitOperationOutcome(
                success = res.isSuccess,
                message = if (res.isSuccess) "Cloned repository into workspace." else "Git clone failed: $safeOut",
                rawOutput = safeOut,
                workspaceMutated = res.isSuccess,
            )
        }
    }

    suspend fun status(projectRoot: File): GitStatusSnapshot {
        val root = requireProjectRoot(projectRoot)
        val check = runner.run(root, listOf("rev-parse", "--is-inside-work-tree"))
        if (!check.isSuccess || !check.output.trim().equals("true", ignoreCase = true)) {
            return GitStatusSnapshot(isGitRepo = false)
        }
        val res = runner.run(root, listOf("status", "--porcelain=v1", "-b", "-uall"))
        if (!res.isSuccess) {
            return GitStatusSnapshot(isGitRepo = false)
        }
        return parsePorcelainStatus(res.output)
    }

    suspend fun stage(projectRoot: File, paths: List<String>): GitOperationOutcome {
        val root = requireProjectRoot(projectRoot)
        val safePaths = validateProjectRelativePaths(root, paths)
        if (safePaths.isEmpty()) return GitOperationOutcome(false, "No files selected to stage.")
        val res = runner.run(root, listOf("add", "--") + safePaths)
        val safeOut = LogRedactor.redact(res.output)
        return GitOperationOutcome(
            success = res.isSuccess,
            message = if (res.isSuccess) "Staged ${safePaths.size} file(s)." else "Stage failed: $safeOut",
            rawOutput = safeOut,
        )
    }

    suspend fun stageAll(projectRoot: File): GitOperationOutcome {
        val root = requireProjectRoot(projectRoot)
        val res = runner.run(root, listOf("add", "-A"))
        val safeOut = LogRedactor.redact(res.output)
        return GitOperationOutcome(
            success = res.isSuccess,
            message = if (res.isSuccess) "Staged all workspace changes." else "Stage all failed: $safeOut",
            rawOutput = safeOut,
        )
    }

    suspend fun unstage(projectRoot: File, paths: List<String>): GitOperationOutcome {
        val root = requireProjectRoot(projectRoot)
        val safePaths = validateProjectRelativePaths(root, paths)
        if (safePaths.isEmpty()) return GitOperationOutcome(false, "No files selected to unstage.")
        // Try `git restore --staged`, fallback to `git reset HEAD --` or `git rm --cached` for unborn HEAD
        var res = runner.run(root, listOf("restore", "--staged", "--") + safePaths)
        if (!res.isSuccess) {
            res = runner.run(root, listOf("reset", "HEAD", "--") + safePaths)
        }
        if (!res.isSuccess) {
            res = runner.run(root, listOf("rm", "--cached", "--") + safePaths)
        }
        val safeOut = LogRedactor.redact(res.output)
        return GitOperationOutcome(
            success = res.isSuccess,
            message = if (res.isSuccess) "Unstaged ${safePaths.size} file(s)." else "Unstage failed: $safeOut",
            rawOutput = safeOut,
        )
    }

    suspend fun commit(projectRoot: File, message: String): GitOperationOutcome {
        val root = requireProjectRoot(projectRoot)
        val cleanMsg = message.trim()
        if (cleanMsg.isEmpty()) return GitOperationOutcome(false, "Commit message cannot be empty.")
        val res = runner.run(root, listOf("commit", "-m", cleanMsg))
        val safeOut = LogRedactor.redact(res.output)
        return GitOperationOutcome(
            success = res.isSuccess,
            message = if (res.isSuccess) "Commit created." else "Commit failed: $safeOut",
            rawOutput = safeOut,
            workspaceMutated = res.isSuccess,
        )
    }

    suspend fun listBranches(projectRoot: File): List<GitBranchInfo> {
        val root = requireProjectRoot(projectRoot)
        val res = runner.run(
            root,
            listOf("branch", "--format=%(HEAD)|%(refname:short)|%(objectname:short)|%(upstream:short)"),
        )
        if (!res.isSuccess) return emptyList()
        return parseBranches(res.output)
    }

    suspend fun createBranch(projectRoot: File, name: String, checkout: Boolean = true): GitOperationOutcome {
        val root = requireProjectRoot(projectRoot)
        val safeName = validateBranchName(name)
        val args = if (checkout) listOf("checkout", "-b", safeName) else listOf("branch", safeName)
        val res = runner.run(root, args)
        val safeOut = LogRedactor.redact(res.output)
        return GitOperationOutcome(
            success = res.isSuccess,
            message = if (res.isSuccess) {
                if (checkout) "Created and switched to '$safeName'." else "Created branch '$safeName'."
            } else {
                "Branch create failed: $safeOut"
            },
            rawOutput = safeOut,
            workspaceMutated = res.isSuccess && checkout,
        )
    }

    suspend fun switchBranch(projectRoot: File, name: String): GitOperationOutcome {
        val root = requireProjectRoot(projectRoot)
        val safeName = validateBranchName(name)
        val res = runner.run(root, listOf("checkout", safeName))
        val safeOut = LogRedactor.redact(res.output)
        return GitOperationOutcome(
            success = res.isSuccess,
            message = if (res.isSuccess) "Switched to branch '$safeName'." else "Switch branch failed: $safeOut",
            rawOutput = safeOut,
            workspaceMutated = res.isSuccess,
        )
    }

    suspend fun renameBranch(projectRoot: File, oldName: String, newName: String): GitOperationOutcome {
        val root = requireProjectRoot(projectRoot)
        val safeOld = validateBranchName(oldName)
        val safeNew = validateBranchName(newName)
        val res = runner.run(root, listOf("branch", "-m", safeOld, safeNew))
        val safeOut = LogRedactor.redact(res.output)
        return GitOperationOutcome(
            success = res.isSuccess,
            message = if (res.isSuccess) "Renamed '$safeOld' to '$safeNew'." else "Rename branch failed: $safeOut",
            rawOutput = safeOut,
        )
    }

    suspend fun deleteBranch(projectRoot: File, name: String, force: Boolean = false): GitOperationOutcome {
        val root = requireProjectRoot(projectRoot)
        val safeName = validateBranchName(name)
        val flag = if (force) "-D" else "-d"
        val res = runner.run(root, listOf("branch", flag, safeName))
        val safeOut = LogRedactor.redact(res.output)
        return GitOperationOutcome(
            success = res.isSuccess,
            message = if (res.isSuccess) "Deleted branch '$safeName'." else "Delete branch failed: $safeOut",
            rawOutput = safeOut,
        )
    }

    suspend fun logHistory(projectRoot: File, limit: Int = 40): List<GitCommitEntry> {
        val root = requireProjectRoot(projectRoot)
        val safeLimit = limit.coerceIn(1, 200)
        val res = runner.run(
            root,
            listOf("log", "-n", safeLimit.toString(), "--format=%H%x1f%h%x1f%an%x1f%ae%x1f%at%x1f%s"),
        )
        if (!res.isSuccess) return emptyList()
        return parseLog(res.output)
    }

    suspend fun getIdentity(projectRoot: File): GitUserIdentity {
        val root = requireProjectRoot(projectRoot)
        val nameRes = runner.run(root, listOf("config", "--get", "user.name"))
        val emailRes = runner.run(root, listOf("config", "--get", "user.email"))
        return GitUserIdentity(
            name = if (nameRes.isSuccess) nameRes.output.trim() else "",
            email = if (emailRes.isSuccess) emailRes.output.trim() else "",
        )
    }

    suspend fun setIdentity(projectRoot: File, name: String, email: String): GitOperationOutcome {
        val root = requireProjectRoot(projectRoot)
        val cleanName = name.trim()
        val cleanEmail = email.trim()
        if (cleanName.isEmpty() || cleanEmail.isEmpty()) {
            return GitOperationOutcome(false, "Both user.name and user.email are required.")
        }
        val r1 = runner.run(root, listOf("config", "--local", "user.name", cleanName))
        val r2 = runner.run(root, listOf("config", "--local", "user.email", cleanEmail))
        val ok = r1.isSuccess && r2.isSuccess
        return GitOperationOutcome(
            success = ok,
            message = if (ok) "Saved repository Git identity." else "Failed to save identity: ${LogRedactor.redact(r1.output + " " + r2.output)}",
        )
    }

    suspend fun getRemoteOriginUrl(projectRoot: File): String {
        val root = requireProjectRoot(projectRoot)
        val res = runner.run(root, listOf("remote", "get-url", "origin"))
        return if (res.isSuccess) LogRedactor.redact(res.output.trim()) else ""
    }

    suspend fun setRemoteOriginUrl(projectRoot: File, url: String): GitOperationOutcome {
        val root = requireProjectRoot(projectRoot)
        val validated = validateRemoteUrlNoEmbeddedCredentials(url)
        val existing = runner.run(root, listOf("remote", "get-url", "origin"))
        val res = if (existing.isSuccess) {
            runner.run(root, listOf("remote", "set-url", "origin", validated))
        } else {
            runner.run(root, listOf("remote", "add", "origin", validated))
        }
        return GitOperationOutcome(
            success = res.isSuccess,
            message = if (res.isSuccess) "Updated origin remote." else "Remote update failed: ${LogRedactor.redact(res.output)}",
        )
    }

    suspend fun pull(
        projectRoot: File,
        authUsername: String? = null,
        authToken: String? = null,
    ): GitOperationOutcome {
        val root = requireProjectRoot(projectRoot)
        return withEphemeralAskPass(authUsername, authToken) { extraEnv, secrets ->
            val res = runner.run(
                workDir = root,
                args = listOf("pull", "--no-edit"),
                extraEnv = extraEnv,
                timeoutSeconds = 180L,
            )
            val safeOut = LogRedactor.redact(res.output, secrets)
            GitOperationOutcome(
                success = res.isSuccess,
                message = if (res.isSuccess) "Pulled latest changes." else "Pull failed: $safeOut",
                rawOutput = safeOut,
                workspaceMutated = true,
            )
        }
    }

    suspend fun push(
        projectRoot: File,
        authUsername: String? = null,
        authToken: String? = null,
        forceWithLease: Boolean = false,
        confirmedForcePush: Boolean = false,
    ): GitOperationOutcome {
        if (forceWithLease && !confirmedForcePush) {
            throw SecurityException("Explicit user confirmation is required before force-pushing.")
        }
        val root = requireProjectRoot(projectRoot)
        return withEphemeralAskPass(authUsername, authToken) { extraEnv, secrets ->
            val args = if (forceWithLease) listOf("push", "--force-with-lease") else listOf("push")
            val res = runner.run(
                workDir = root,
                args = args,
                extraEnv = extraEnv,
                timeoutSeconds = 180L,
            )
            val safeOut = LogRedactor.redact(res.output, secrets)
            GitOperationOutcome(
                success = res.isSuccess,
                message = if (res.isSuccess) {
                    if (forceWithLease) "Force-pushed with lease." else "Pushed commits to remote."
                } else {
                    "Push failed: $safeOut"
                },
                rawOutput = safeOut,
            )
        }
    }

    suspend fun hardReset(
        projectRoot: File,
        targetRef: String = "HEAD",
        confirmedHardReset: Boolean = false,
    ): GitOperationOutcome {
        if (!confirmedHardReset) {
            throw SecurityException("Explicit user confirmation is required before running git reset --hard.")
        }
        val root = requireProjectRoot(projectRoot)
        val cleanRef = targetRef.trim().ifBlank { "HEAD" }
        if (cleanRef.startsWith("-")) {
            throw IllegalArgumentException("Invalid reset target: '$cleanRef'.")
        }
        val res = runner.run(root, listOf("reset", "--hard", cleanRef))
        val safeOut = LogRedactor.redact(res.output)
        return GitOperationOutcome(
            success = res.isSuccess,
            message = if (res.isSuccess) "Hard reset to $cleanRef completed." else "Hard reset failed: $safeOut",
            rawOutput = safeOut,
            workspaceMutated = res.isSuccess,
        )
    }
}
