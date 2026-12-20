package com.infinitycode.service

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProcessTreeKillerTest {

    private val tempRoots = mutableListOf<File>()

    @After
    fun tearDown() {
        tempRoots.forEach { it.deleteRecursively() }
    }

    @Test
    fun parsePpid_handlesCommContainingSpacesAndParens() {
        assertEquals(4321, ProcessTreeKiller.parsePpid("123 (opencode (guest)) S 4321 120 0 0"))
        assertEquals(1, ProcessTreeKiller.parsePpid("42 (libproot.so) R 1 42 42"))
        assertNull(ProcessTreeKiller.parsePpid("not a proc stat"))
    }

    @Test
    fun collectTree_includesNestedChildrenAndSkipsUnrelatedProcesses() {
        val root = Files.createTempDirectory("proc-tree-test").toFile()
        tempRoots += root
        fun process(pid: Int, ppid: Int, name: String = "proc") {
            File(root, "$pid").apply { mkdirs() }
            File(root, "$pid/stat").writeText("$pid ($name) S $ppid 0 0")
        }
        process(100, 1, "app")
        process(101, 100, "libproot.so")
        process(102, 101, "opencode serve")
        process(103, 100, "sh")
        process(200, 1, "unrelated")

        assertEquals(setOf(100, 101, 102, 103), ProcessTreeKiller.collectTree(100, root))
        assertTrue(ProcessTreeKiller.collectTree(999, root).isEmpty())
    }
}