package com.infinitycode.service

import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import java.io.File

/**
 * Best-effort process-tree termination for processes spawned by this app.
 *
 * Android's [Process.destroyForcibly] only targets the direct child. PRoot spawns the guest
 * `opencode` process as a grandchild, and terminal/install commands can add more descendants.
 * Exit must terminate the whole tree so no PRoot/OpenCode work keeps running after the UI and
 * foreground service are gone.
 */
object ProcessTreeKiller {

    data class ProcEntry(val pid: Int, val ppid: Int)

    /**
     * Kills [rootPid] and all descendants. Sends SIGTERM first, waits [graceMs], then SIGKILLs
     * anything still alive. Returns the PIDs that were targeted.
     */
    fun killTree(rootPid: Int, graceMs: Long = 400L): Set<Int> {
        if (rootPid <= 0 || rootPid == android.os.Process.myPid()) return emptySet()
        val tree = collectTree(rootPid)
        if (tree.isEmpty()) return emptySet()
        signalAll(tree, OsConstants.SIGTERM)
        if (graceMs > 0L) SystemClock.sleep(graceMs)
        signalAll(tree.filter { isAlive(it) }.toSet(), OsConstants.SIGKILL)
        return tree
    }

    /**
     * Kills every process whose parent chain leads to [parentPid], without killing [parentPid]
     * itself. Used on full Exit after the app's own task/notification are gone.
     */
    fun killDescendants(parentPid: Int, graceMs: Long = 200L): Set<Int> {
        if (parentPid <= 0) return emptySet()
        val tree = collectTree(parentPid) - parentPid
        if (tree.isEmpty()) return emptySet()
        signalAll(tree, OsConstants.SIGTERM)
        if (graceMs > 0L) SystemClock.sleep(graceMs)
        signalAll(tree.filter { isAlive(it) }.toSet(), OsConstants.SIGKILL)
        return tree
    }

    /**
     * Android's public [Process] API does not expose `pid()` on every supported API level.
     * Try the implementation method/field first, then fall back to locating the child by cmdline.
     */
    fun pidOf(process: Process): Int? {
        runCatching {
            val method = process.javaClass.getMethod("pid")
            val value = method.invoke(process)
            if (value is Number) return value.toInt()
        }
        for (fieldName in listOf("pid", "mPid")) {
            runCatching {
                val field = process.javaClass.getDeclaredField(fieldName)
                field.isAccessible = true
                val value = field.get(process)
                if (value is Number) return value.toInt()
            }
        }
        return null
    }

    fun findChildPid(parentPid: Int, requiredCmdlineTokens: List<String>): Int? {
        val entries = readProcessEntries()
        return entries.firstOrNull { entry ->
            if (entry.ppid != parentPid) return@firstOrNull false
            val raw = runCatching { File("/proc/${entry.pid}/cmdline").readBytes().toString(Charsets.UTF_8) }
                .getOrNull()
                ?: return@firstOrNull false
            requiredCmdlineTokens.all { raw.contains(it, ignoreCase = true) }
        }?.pid
    }

    fun collectTree(rootPid: Int, procRoot: File = File("/proc")): Set<Int> {
        if (rootPid <= 0) return emptySet()
        val entries = readProcessEntries(procRoot)
        if (entries.none { it.pid == rootPid }) return emptySet()
        val childrenByParent = entries.groupBy { it.ppid }
        val result = LinkedHashSet<Int>()
        val queue = ArrayDeque<Int>()
        queue.add(rootPid)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (!result.add(current)) continue
            childrenByParent[current]?.forEach { child ->
                if (child.pid !in result) queue.add(child.pid)
            }
        }
        return result
    }

    fun readProcessEntries(procRoot: File = File("/proc")): List<ProcEntry> {
        val files = procRoot.listFiles() ?: return emptyList()
        return files.mapNotNull { dir ->
            val pid = dir.name.toIntOrNull() ?: return@mapNotNull null
            val stat = runCatching { File(dir, "stat").readText() }.getOrNull() ?: return@mapNotNull null
            val ppid = parsePpid(stat) ?: return@mapNotNull null
            ProcEntry(pid = pid, ppid = ppid)
        }
    }

    /** `/proc/<pid>/stat` is `pid (comm) state ppid ...`; comm may contain spaces/parentheses. */
    fun parsePpid(stat: String): Int? {
        val afterComm = stat.substringAfterLast(')', missingDelimiterValue = "")
        if (afterComm.isBlank()) return null
        val fields = afterComm.trim().split(Regex("\\s+"))
        return fields.getOrNull(1)?.toIntOrNull()
    }

    fun isAlive(pid: Int): Boolean = File("/proc/$pid").exists()

    private fun signalAll(pids: Set<Int>, signal: Int) {
        pids.forEach { pid ->
            if (pid == android.os.Process.myPid()) return@forEach
            runCatching { Os.kill(pid, signal) }
        }
    }
}