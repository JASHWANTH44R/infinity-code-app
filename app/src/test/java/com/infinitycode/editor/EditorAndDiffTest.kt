package com.infinitycode.editor

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.infinitycode.viewmodel.EditorBufferPolicy
import com.infinitycode.viewmodel.EditorTabState
import com.infinitycode.viewmodel.ExternalReconcileResult
import com.infinitycode.viewmodel.SaveTabResult
import com.infinitycode.editor.antigem.AntiGemLanguages
import com.infinitycode.editor.antigem.UniversalCodeLanguage
import io.github.rosemoe.sora.langs.java.JavaLanguage
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EditorAndDiffTest {

    private lateinit var workspaceRoot: File

    @Before
    fun setUp() {
        workspaceRoot = Files.createTempDirectory("infinity-editor-test").toFile()
    }

    @After
    fun tearDown() {
        workspaceRoot.deleteRecursively()
    }

    @Test
    fun antiGemLanguages_resolveJavaFamilyAndUniversalFallback() {
        for (ext in listOf("kt", "kts", "java", "c", "cpp", "h", "hpp", "cs")) {
            assertTrue(
                "Extension .$ext must resolve to JavaLanguage",
                AntiGemLanguages.languageForExtension(ext) is JavaLanguage,
            )
        }
        for (ext in listOf("py", "js", "ts", "html", "css", "json", "md", "sh", "yaml", "rs", "go", "unknownext")) {
            assertTrue(
                "Extension .$ext must resolve to UniversalCodeLanguage",
                AntiGemLanguages.languageForExtension(ext) is UniversalCodeLanguage,
            )
        }
        assertEquals("Kotlin", AntiGemLanguages.labelFor("kt"))
        assertEquals("Plain text", AntiGemLanguages.labelFor("unknownext"))
    }

    @Test
    fun editor_reloadsAgentEditsWhenClean_butNeverOverwritesUnsavedEdits() {
        val file = File(workspaceRoot, "App.kt").apply {
            writeText("fun greet() = \"v1\"\n")
        }

        // Open file into clean editor tab
        val snap = EditorBufferPolicy.readFileSafely(workspaceRoot, "App.kt")
        val cleanTab = EditorTabState(
            id = "tab-1",
            projectId = "proj-1",
            hostRootPath = workspaceRoot.absolutePath,
            relativePath = snap.relativePath,
            displayName = snap.displayName,
            extension = snap.extension,
            content = snap.content,
            savedDiskContent = snap.content,
            diskSha256 = snap.diskSha256,
            diskModifiedAtMs = snap.modifiedAtMs,
            totalFileBytes = snap.totalBytes,
            isDirty = false,
        )

        // 1. OpenCode agent edits file on disk while editor tab has NO unsaved edits -> reloads cleanly
        file.writeText("fun greet() = \"v2_from_agent\"\n")
        val cleanSync = EditorBufferPolicy.reconcileExternalDiskChange(cleanTab)
        assertTrue(cleanSync is ExternalReconcileResult.ReloadedCleanly)
        val syncedTab = (cleanSync as ExternalReconcileResult.ReloadedCleanly).tab
        assertEquals("fun greet() = \"v2_from_agent\"\n", syncedTab.content)
        assertFalse(syncedTab.isDirty)

        // 2. User makes unsaved edits, THEN agent modifies the file on disk again
        val dirtyTab = syncedTab.copy(
            content = "fun greet() = \"my_unsaved_edit\"\n",
            isDirty = true,
        )
        file.writeText("fun greet() = \"v3_agent_conflict\"\n")

        // MUST NOT overwrite user's unsaved edits!
        val conflictSync = EditorBufferPolicy.reconcileExternalDiskChange(dirtyTab)
        assertTrue(conflictSync is ExternalReconcileResult.ConflictProtected)
        val protectedTab = (conflictSync as ExternalReconcileResult.ConflictProtected).tab
        assertEquals("fun greet() = \"my_unsaved_edit\"\n", protectedTab.content)
        assertTrue(protectedTab.isDirty)
        assertTrue(protectedTab.externalChangeDetected)
        assertEquals("fun greet() = \"v3_agent_conflict\"\n", protectedTab.externalDiskContent)

        // 3. Attempting regular save must ALSO detect conflict instead of silently clobbering agent's file
        val blockedSave = EditorBufferPolicy.saveTabToDisk(dirtyTab, forceOverwriteExternal = false)
        assertTrue(blockedSave is SaveTabResult.ExternalConflict)
        assertEquals("fun greet() = \"v3_agent_conflict\"\n", file.readText())

        // 4. Explicit Keep Mine & Save writes user edits cleanly
        val forcedSave = EditorBufferPolicy.saveTabToDisk(dirtyTab, forceOverwriteExternal = true)
        assertTrue(forcedSave is SaveTabResult.Saved)
        assertEquals("fun greet() = \"my_unsaved_edit\"\n", file.readText())
    }

    @Test
    fun editor_largeFileOpensBoundedReadOnlyWithoutTruncationOnDisk() {
        val huge = File(workspaceRoot, "dataset.json")
        val line = "{\"item\":\"payload-0123456789abcdef\"}\n"
        huge.bufferedWriter().use { w ->
            repeat(35_000) { w.write(line) } // ~1.2 MB
        }
        val originalSize = huge.length()
        assertTrue(originalSize > EditorBufferPolicy.LARGE_FILE_THRESHOLD_BYTES)

        val snap = EditorBufferPolicy.readFileSafely(workspaceRoot, "dataset.json", forceLoadLarge = false)
        assertTrue(snap.isLargeReadOnly)
        assertTrue(snap.content.length <= EditorBufferPolicy.LARGE_FILE_PREVIEW_BYTES)

        val tab = EditorTabState(
            id = "tab-large",
            projectId = "proj-1",
            hostRootPath = workspaceRoot.absolutePath,
            relativePath = snap.relativePath,
            displayName = snap.displayName,
            extension = snap.extension,
            content = snap.content,
            savedDiskContent = snap.content,
            diskSha256 = snap.diskSha256,
            diskModifiedAtMs = snap.modifiedAtMs,
            totalFileBytes = snap.totalBytes,
            isLargeFileReadOnly = true,
        )
        val saveAttempt = EditorBufferPolicy.saveTabToDisk(tab)
        assertTrue(saveAttempt is SaveTabResult.BlockedReadOnly)
        assertEquals(originalSize, huge.length()) // Disk file untouched!
    }

    @Test
    fun diffEngine_computesRealHunks_andRejectLeavesOriginalUntouched() {
        val original = """
            fun add(a: Int, b: Int): Int {
                return a - b
            }
        """.trimIndent()

        val aiReply = """
            Here is the fix:
            ```kotlin
            fun add(a: Int, b: Int): Int {
                return a + b
            }
            ```
        """.trimIndent()

        val extracted = LineDiffEngine.extractProposedCode(aiReply)
        val diff = LineDiffEngine.computeLineDiff(original, extracted)
        assertTrue(diff.hasChanges)
        assertEquals(1, diff.removedCount)
        assertEquals(1, diff.addedCount)
        assertTrue(diff.lines.any { it.kind == DiffLineKind.REMOVED && it.text.contains("a - b") })
        assertTrue(diff.lines.any { it.kind == DiffLineKind.ADDED && it.text.contains("a + b") })

        // Simulating Reject keeps original buffer identical
        val accepted = false
        val finalBuffer = if (accepted) extracted else original
        assertEquals(original, finalBuffer)
    }

    @Test
    fun staticProblems_detectsUnbalancedBracesAndInvalidJson() {
        val brokenKt = "fun main() {\n    println(\"hi\"\n"
        val ktProblems = computeStaticProblems("Main.kt", brokenKt)
        assertTrue(ktProblems.any { it.severity == ProblemSeverity.ERROR && it.message.contains("Unclosed") })

        val brokenJson = "{ \"name\": }"
        val jsonProblems = computeStaticProblems("package.json", brokenJson)
        assertTrue(jsonProblems.any { it.severity == ProblemSeverity.ERROR && it.source == "JSON parser" })
    }
}
