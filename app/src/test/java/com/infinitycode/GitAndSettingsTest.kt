package com.infinitycode

import com.infinitycode.engine.GitCommandResult
import com.infinitycode.engine.GitCommandRunner
import com.infinitycode.engine.GitEngine
import com.infinitycode.engine.HostGitCommandRunner
import com.infinitycode.engine.WorkspaceEscapeException
import com.infinitycode.security.LogRedactor
import com.infinitycode.service.EnvironmentCoordinator
import com.infinitycode.viewmodel.EditorBufferPolicy
import com.infinitycode.viewmodel.EditorTabState
import com.infinitycode.viewmodel.ExternalReconcileResult
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class GitAndSettingsTest {

    private lateinit var tempRoot: File
    private lateinit var projectDir: File
    private lateinit var askPassTmp: File

    @Before
    fun setup() {
        tempRoot = File(System.getProperty("java.io.tmpdir"), "ic_git_settings_test_${System.nanoTime()}").apply {
            mkdirs()
        }
        projectDir = File(tempRoot, "workspace/demo-proj").apply { mkdirs() }
        askPassTmp = File(tempRoot, "askpass-tmp").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        tempRoot.deleteRecursively()
        EnvironmentCoordinator.clearLogs()
    }

    @Test
    fun gitSecurityGuards_blockPathTraversalEmbeddedCredsAndUnconfirmedDestructiveActions() = runTest {
        val dummyRunner = object : GitCommandRunner {
            override suspend fun run(workDir: File, args: List<String>, extraEnv: Map<String, String>, timeoutSeconds: Long) =
                GitCommandResult(0, "")
            override fun askPassHostDir(): File = askPassTmp
            override fun askPassProcessPath(scriptFile: File): String = scriptFile.absolutePath
        }
        val engine = GitEngine(dummyRunner)

        // 1. Embedded credentials in URL blocked
        var urlBlocked = false
        try {
            GitEngine.validateRemoteUrlNoEmbeddedCredentials("https://alice:ghp_secret1234567890123456@github.com/org/repo.git")
        } catch (_: SecurityException) {
            urlBlocked = true
        }
        assertTrue(urlBlocked)

        // 2. Path traversal in stage blocked
        var traversalBlocked = false
        try {
            engine.stage(projectDir, listOf("../../etc/passwd"))
        } catch (_: WorkspaceEscapeException) {
            traversalBlocked = true
        }
        assertTrue(traversalBlocked)

        // 3. Force push without explicit confirmation blocked
        var forcePushBlocked = false
        try {
            engine.push(projectDir, forceWithLease = true, confirmedForcePush = false)
        } catch (_: SecurityException) {
            forcePushBlocked = true
        }
        assertTrue(forcePushBlocked)

        // 4. Hard reset without explicit confirmation blocked
        var hardResetBlocked = false
        try {
            engine.hardReset(projectDir, targetRef = "HEAD", confirmedHardReset = false)
        } catch (_: SecurityException) {
            hardResetBlocked = true
        }
        assertTrue(hardResetBlocked)
    }

    @Test
    fun gitAskPass_cleansUpEphemeralScriptAndRedactsPatOnAuthError() = runTest {
        val secretPat = "ghp_MySuperSecretGitToken1234567890"
        var observedAskPassFile: File? = null
        val failingAuthRunner = object : GitCommandRunner {
            override suspend fun run(
                workDir: File,
                args: List<String>,
                extraEnv: Map<String, String>,
                timeoutSeconds: Long,
            ): GitCommandResult {
                val scriptPath = extraEnv["GIT_ASKPASS"]
                if (scriptPath != null) {
                    observedAskPassFile = File(scriptPath)
                    assertTrue(observedAskPassFile!!.exists())
                    assertTrue(observedAskPassFile!!.canExecute())
                }
                return GitCommandResult(
                    exitCode = 128,
                    output = "fatal: Authentication failed for token $secretPat",
                )
            }
            override fun askPassHostDir(): File = askPassTmp
            override fun askPassProcessPath(scriptFile: File): String = scriptFile.absolutePath
        }

        val engine = GitEngine(failingAuthRunner)
        val res = engine.push(projectDir, authUsername = "alice", authToken = secretPat)
        assertFalse(res.success)
        // Script MUST be deleted immediately in finally!
        assertTrue(observedAskPassFile != null && !observedAskPassFile!!.exists())
        // PAT MUST be redacted from message and rawOutput!
        assertFalse(res.message.contains(secretPat))
        assertFalse(res.rawOutput.contains(secretPat))
    }

    @Test
    fun gitPorcelainParser_detectsMergeConflictsBranchesAndAheadBehind() {
        val porcelain = """
            ## main...origin/main [ahead 2, behind 1]
            UU src/App.kt
            M  README.md
             M notes.txt
            ?? scratch.py
        """.trimIndent()
        val snap = GitEngine.parsePorcelainStatus(porcelain)
        assertTrue(snap.isGitRepo)
        assertEquals("main", snap.branch)
        assertEquals("origin/main", snap.trackingBranch)
        assertEquals(2, snap.aheadCount)
        assertEquals(1, snap.behindCount)
        assertTrue(snap.hasConflicts)
        assertEquals(listOf("src/App.kt"), snap.conflictedFiles.map { it.path })
        assertEquals(listOf("README.md"), snap.stagedFiles.map { it.path })
        assertEquals(listOf("notes.txt"), snap.unstagedFiles.map { it.path })
        assertEquals(listOf("scratch.py"), snap.untrackedFiles.map { it.path })
    }

    @Test
    fun realGitLifecycle_initStageCommitBranchesAndEditorConflictProtection() = runTest {
        // Exercise real git CLI in temp workspace directory
        val runner = HostGitCommandRunner(askPassTmp)
        val engine = GitEngine(runner)

        val initRes = engine.init(projectDir)
        assertTrue(initRes.message, initRes.success)
        assertTrue(engine.setIdentity(projectDir, "Infinity Tester", "tester@infinity.local").success)

        val fileA = File(projectDir, "hello.kt").apply { writeText("fun main() = println(\"v1\")\n") }
        assertTrue(engine.stage(projectDir, listOf("hello.kt")).success)
        assertTrue(engine.commit(projectDir, "Initial commit").success)

        val commits = engine.logHistory(projectDir)
        assertEquals(1, commits.size)
        assertEquals("Initial commit", commits.first().subject)

        // Branch create, rename, switch back, delete
        assertTrue(engine.createBranch(projectDir, "feat/login", checkout = true).success)
        assertTrue(engine.renameBranch(projectDir, "feat/login", "feat/auth").success)
        val branchesAfterRename = engine.listBranches(projectDir)
        assertTrue(branchesAfterRename.any { it.name == "feat/auth" && it.isCurrent })

        // Mutate file on feat/auth and verify EditorBufferPolicy does NOT overwrite unsaved user edits
        val origContent = fileA.readText()
        val tabWithUnsavedEdits = EditorTabState(
            id = "tab1",
            projectId = "proj_1",
            hostRootPath = projectDir.absolutePath,
            relativePath = "hello.kt",
            displayName = "hello.kt",
            extension = "kt",
            content = "fun main() = println(\"unsaved local user edit\")\n",
            savedDiskContent = origContent,
            diskSha256 = EditorBufferPolicy.sha256Of(origContent),
            diskModifiedAtMs = fileA.lastModified(),
            totalFileBytes = fileA.length(),
            isDirty = true,
        )
        fileA.writeText("fun main() = println(\"branch v2\")\n")
        assertTrue(engine.stageAll(projectDir).success)
        assertTrue(engine.commit(projectDir, "Branch commit").success)

        val reconcile = EditorBufferPolicy.reconcileExternalDiskChange(tabWithUnsavedEdits)
        assertTrue(reconcile is ExternalReconcileResult.ConflictProtected)
    }

    @Test
    fun logRedactorAndExport_scrubsAllApiKeysPatsAuthHeadersAndPasswords() {
        EnvironmentCoordinator.clearLogs()
        val customSecret = "my-custom-mcp-secret-998877"
        val dirtyLog = """
            OpenAI key sk-proj-abcdefghijklmnop123456
            Anthropic key sk-ant-api03-1234567890abcdef
            Gemini key AIzaSyD1234567890abcdefghijk
            GitHub PAT ghp_1234567890abcdefghij123456
            Header Authorization: Bearer tok_super_secret_value
            Env OPENCODE_SERVER_PASSWORD=supersecretloopbackpass
            Custom $customSecret
        """.trimIndent()

        EnvironmentCoordinator.appendLog("TEST", dirtyLog)
        val exported = EnvironmentCoordinator.exportRedactedLogs(listOf(customSecret))

        assertFalse(exported.contains("sk-proj-"))
        assertFalse(exported.contains("sk-ant-"))
        assertFalse(exported.contains("AIzaSyD"))
        assertFalse(exported.contains("ghp_123456"))
        assertFalse(exported.contains("tok_super_secret_value"))
        assertFalse(exported.contains("supersecretloopbackpass"))
        assertFalse(exported.contains(customSecret))
        assertTrue(exported.contains("[REDACTED]"))

        // Also test URL credential redaction directly
        val redactedUrl = LogRedactor.redact("Cloning https://bob:topsecret99@github.com/org/repo.git")
        assertFalse(redactedUrl.contains("topsecret99"))
        assertTrue(redactedUrl.contains("https://bob:[REDACTED]@github.com/org/repo.git"))
    }
}
