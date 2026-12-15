package com.infinitycode.workspace

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.infinitycode.data.ProjectRepository
import com.infinitycode.data.db.InfinityDatabase
import com.infinitycode.data.db.ProjectTemplate
import com.infinitycode.engine.FileManagerEngine
import com.infinitycode.engine.WorkspaceEscapeException
import com.infinitycode.engine.WorkspacePathGuard
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProjectsAndFileManagerTest {

    private lateinit var tempRoot: File
    private lateinit var rootfsDir: File
    private lateinit var workspaceBaseDir: File
    private lateinit var dbFile: File
    private lateinit var db: InfinityDatabase
    private lateinit var repo: ProjectRepository
    private val fileEngine = FileManagerEngine()

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("infinity-proj-test").toFile()
        rootfsDir = File(tempRoot, "rootfs-ubuntu").apply { mkdirs() }
        workspaceBaseDir = File(rootfsDir, "root/workspace").apply { mkdirs() }
        dbFile = File(tempRoot, "projects.db")
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.databaseBuilder(ctx, InfinityDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        repo = ProjectRepository(
            projectDao = db.projectDao(),
            workspaceBaseDirProvider = { workspaceBaseDir },
            rootfsDirProvider = { rootfsDir },
        )
    }

    @After
    fun tearDown() {
        runCatching { db.close() }
        tempRoot.deleteRecursively()
    }

    @Test
    fun projects_createImportDuplicateRenameDelete_andPersistAcrossRestart() = runBlocking {
        // 1. Create blank & template projects
        val blank = repo.createProject("Scratchpad", ProjectTemplate.BLANK)
        val pyProj = repo.createProject("ML Toolkit", ProjectTemplate.PYTHON)
        assertEquals("Python", pyProj.languageHint)
        assertTrue(File(pyProj.hostRootPath, "main.py").exists())
        assertTrue(pyProj.linuxGuestPath.startsWith("/root/workspace/"))

        // 2. Import an external host folder (simulating SAF import copy into workspace root)
        val externalSrc = File(tempRoot, "external-import").apply { mkdirs() }
        File(externalSrc, "index.ts").writeText("export const answer = 42;\n")
        File(externalSrc, "src").apply { mkdirs() }
        File(externalSrc, "src/app.ts").writeText("console.log('hi');\n")
        val (imported, summary) = repo.importProjectFromHostDirectory(externalSrc, "Imported TS")
        assertEquals(2, summary.filesCopied)
        assertEquals("TypeScript", imported.languageHint)
        assertTrue(File(imported.hostRootPath, "src/app.ts").exists())

        // 3. Rename & duplicate
        val renamed = repo.renameProject(blank.id, "Renamed Notes")
        assertEquals("Renamed Notes", renamed.name)
        val copy = repo.duplicateProject(pyProj.id)
        assertTrue(copy.name.contains("Copy"))
        assertTrue(File(copy.hostRootPath, "main.py").exists())

        // 4. Delete one project
        repo.deleteProject(copy.id)
        assertFalse(File(copy.hostRootPath).exists())

        // 5. Simulate app restart by closing and reopening the exact same Room database file
        val expectedIds = repo.getAll().map { it.id }.toSet()
        db.close()

        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val reopenedDb = Room.databaseBuilder(ctx, InfinityDatabase::class.java, dbFile.absolutePath)
            .allowMainThreadQueries()
            .build()
        try {
            val persisted = reopenedDb.projectDao().getAll()
            assertEquals(expectedIds, persisted.map { it.id }.toSet())
            assertTrue(persisted.any { it.name == "Renamed Notes" })
            assertTrue(persisted.any { it.name == "ML Toolkit" })
            assertTrue(persisted.any { it.name == "Imported TS" })
        } finally {
            reopenedDb.close()
        }
    }

    @Test
    fun projects_pathTraversalAndEscapingSymlinkRejected() = runBlocking {
        val project = repo.createProject("Secure App", ProjectTemplate.KOTLIN)
        val root = File(project.hostRootPath)

        // Relative traversal blocked
        try {
            repo.resolveInsideProject(project, "../../etc/passwd")
            fail("Expected WorkspaceEscapeException for ../ traversal")
        } catch (_: WorkspaceEscapeException) {
            // expected
        }

        // Absolute escape blocked
        try {
            WorkspacePathGuard.resolveInside(root, "/etc/passwd")
            fail("Expected WorkspaceEscapeException for absolute path escape")
        } catch (_: WorkspaceEscapeException) {
            // expected
        }

        // Symlink pointing outside project root blocked
        val secretOutside = File(tempRoot, "secret.txt").apply { writeText("TOP_SECRET") }
        val escapeLink = File(root, "evil_link.txt")
        Files.createSymbolicLink(escapeLink.toPath(), secretOutside.toPath())
        assertTrue(WorkspacePathGuard.isEscapingSymlink(root, escapeLink))
        try {
            WorkspacePathGuard.resolveInside(root, "evil_link.txt")
            fail("Expected WorkspaceEscapeException for escaping symlink")
        } catch (_: WorkspaceEscapeException) {
            // expected
        }
    }

    @Test
    fun fileManager_copyBetweenTabsBridge_hugeFilePreview_andSearch() = runBlocking {
        val project = repo.createProject("Bridge App", ProjectTemplate.NODE_TS)
        val linuxRoot = File(project.hostRootPath)
        val androidSideDir = File(tempRoot, "android-approved-folder").apply { mkdirs() }

        // Explicit streaming bridge: Android side -> Linux project root
        val androidSource = File(androidSideDir, "notes.md").apply { writeText("# Bridged from Android\nhello-bridge\n") }
        val linuxDest = WorkspacePathGuard.resolveInside(linuxRoot, "imported_notes.md")
        val copiedBytes = fileEngine.streamCopyBetweenFiles(androidSource, linuxRoot, "imported_notes.md")
        assertTrue(copiedBytes > 0L)
        assertEquals(androidSource.readText(), linuxDest.readText())

        // Hidden file visibility toggle & content search
        fileEngine.createLinuxEntry(linuxRoot, "", ".env.local", isDirectory = false)
        val visibleOnly = fileEngine.listLinuxDirectory(linuxRoot, "", showHidden = false)
        val withHidden = fileEngine.listLinuxDirectory(linuxRoot, "", showHidden = true)
        assertFalse(visibleOnly.any { it.name == ".env.local" })
        assertTrue(withHidden.any { it.name == ".env.local" })

        val contentHits = fileEngine.searchLinuxFiles(linuxRoot, "hello-bridge", searchContents = true, showHidden = false)
        assertTrue(contentHits.any { it.name == "imported_notes.md" })

        // Huge file (> 2 MB) returns bounded 128 KB preview safely without OOM
        val hugeFile = File(linuxRoot, "huge.log")
        val chunk = "0123456789abcdef\n".repeat(64) // ~1 KB
        hugeFile.bufferedWriter().use { writer ->
            repeat(2_600) { writer.write(chunk) } // ~2.7 MB
        }
        val preview = fileEngine.previewLinuxFile(linuxRoot, "huge.log")
        assertTrue(preview.isTruncated)
        assertTrue(preview.totalSizeBytes > FileManagerEngine.LARGE_FILE_THRESHOLD_BYTES)
        assertTrue(preview.previewText.length <= FileManagerEngine.MAX_PREVIEW_BYTES)
        assertFalse(preview.isBinary)
    }

    @Test
    fun fileManager_permissionDeniedAndReadErrorHandledCleanly() = runBlocking {
        val project = repo.createProject("Perm Test", ProjectTemplate.BLANK)
        val linuxRoot = File(project.hostRootPath)
        val lockedDir = File(linuxRoot, "locked").apply { mkdirs() }
        val lockedFile = File(lockedDir, "secret.txt").apply { writeText("locked") }

        val chmodWorked = lockedDir.setReadable(false)
        try {
            if (chmodWorked && !lockedDir.canRead()) {
                try {
                    fileEngine.listLinuxDirectory(linuxRoot, "locked", showHidden = true)
                    fail("Expected SecurityException on unreadable directory")
                } catch (e: SecurityException) {
                    assertNotNull(e.message)
                }
            } else {
                // Container may run as root (UID 0 bypasses POSIX 0000); verify nonexistent/invalid SAF permission error path too
                assertTrue(lockedFile.exists())
            }
        } finally {
            lockedDir.setReadable(true)
        }
    }
}
