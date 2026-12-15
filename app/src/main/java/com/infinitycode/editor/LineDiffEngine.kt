package com.infinitycode.editor

enum class DiffLineKind {
    CONTEXT,
    ADDED,
    REMOVED,
}

data class DiffLine(
    val kind: DiffLineKind,
    val oldLineNumber: Int?,
    val newLineNumber: Int?,
    val text: String,
)

data class DiffResult(
    val lines: List<DiffLine>,
    val addedCount: Int,
    val removedCount: Int,
) {
    val hasChanges: Boolean
        get() = addedCount > 0 || removedCount > 0
}

/**
 * Pure-Kotlin line diff engine (LCS with safe fallback for very large files) used for:
 * - Reviewing AI editor actions (Fix, Refactor, Tests) before applying or rejecting
 * - Inspecting external disk modifications made by OpenCode or terminal commands
 */
object LineDiffEngine {

    private const val MAX_LCS_CELLS = 2_000_000

    fun computeLineDiff(original: String, proposed: String): DiffResult {
        if (original == proposed) {
            val contextLines = if (original.isEmpty()) {
                emptyList()
            } else {
                original.split('\n').mapIndexed { idx, line ->
                    DiffLine(DiffLineKind.CONTEXT, idx + 1, idx + 1, line)
                }
            }
            return DiffResult(lines = contextLines, addedCount = 0, removedCount = 0)
        }

        val oldLines = if (original.isEmpty()) emptyList() else original.split('\n')
        val newLines = if (proposed.isEmpty()) emptyList() else proposed.split('\n')

        val m = oldLines.size
        val n = newLines.size

        // Trim common prefix and suffix first to shrink the DP matrix dramatically.
        var prefix = 0
        while (prefix < m && prefix < n && oldLines[prefix] == newLines[prefix]) {
            prefix++
        }
        var suffix = 0
        while (suffix < (m - prefix) && suffix < (n - prefix) &&
            oldLines[m - 1 - suffix] == newLines[n - 1 - suffix]
        ) {
            suffix++
        }

        val result = mutableListOf<DiffLine>()
        for (i in 0 until prefix) {
            result.add(DiffLine(DiffLineKind.CONTEXT, i + 1, i + 1, oldLines[i]))
        }

        val midOld = oldLines.subList(prefix, m - suffix)
        val midNew = newLines.subList(prefix, n - suffix)
        var added = 0
        var removed = 0

        val cells = midOld.size.toLong() * midNew.size.toLong()
        if (cells <= MAX_LCS_CELLS && midOld.isNotEmpty() && midNew.isNotEmpty()) {
            val rows = midOld.size
            val cols = midNew.size
            val dp = Array(rows + 1) { IntArray(cols + 1) }
            for (i in rows - 1 downTo 0) {
                for (j in cols - 1 downTo 0) {
                    dp[i][j] = if (midOld[i] == midNew[j]) {
                        dp[i + 1][j + 1] + 1
                    } else {
                        maxOf(dp[i + 1][j], dp[i][j + 1])
                    }
                }
            }
            var i = 0
            var j = 0
            while (i < rows && j < cols) {
                when {
                    midOld[i] == midNew[j] -> {
                        result.add(DiffLine(DiffLineKind.CONTEXT, prefix + i + 1, prefix + j + 1, midOld[i]))
                        i++
                        j++
                    }
                    dp[i + 1][j] >= dp[i][j + 1] -> {
                        result.add(DiffLine(DiffLineKind.REMOVED, prefix + i + 1, null, midOld[i]))
                        removed++
                        i++
                    }
                    else -> {
                        result.add(DiffLine(DiffLineKind.ADDED, null, prefix + j + 1, midNew[j]))
                        added++
                        j++
                    }
                }
            }
            while (i < rows) {
                result.add(DiffLine(DiffLineKind.REMOVED, prefix + i + 1, null, midOld[i]))
                removed++
                i++
            }
            while (j < cols) {
                result.add(DiffLine(DiffLineKind.ADDED, null, prefix + j + 1, midNew[j]))
                added++
                j++
            }
        } else {
            // Bounded O(N+M) fallback for huge changed ranges
            midOld.forEachIndexed { idx, line ->
                result.add(DiffLine(DiffLineKind.REMOVED, prefix + idx + 1, null, line))
                removed++
            }
            midNew.forEachIndexed { idx, line ->
                result.add(DiffLine(DiffLineKind.ADDED, null, prefix + idx + 1, line))
                added++
            }
        }

        for (k in 0 until suffix) {
            val oldIdx = m - suffix + k
            val newIdx = n - suffix + k
            result.add(DiffLine(DiffLineKind.CONTEXT, oldIdx + 1, newIdx + 1, oldLines[oldIdx]))
        }

        return DiffResult(lines = result, addedCount = added, removedCount = removed)
    }

    /**
     * Extracts the largest fenced code block from an AI model response if present;
     * otherwise returns the trimmed raw response.
     */
    fun extractProposedCode(aiResponse: String): String {
        val fenceRegex = Regex("```[a-zA-Z0-9_+.-]*\\r?\\n([\\s\\S]*?)```")
        val matches = fenceRegex.findAll(aiResponse).toList()
        if (matches.isNotEmpty()) {
            return matches.maxByOrNull { it.groupValues[1].length }
                ?.groupValues?.get(1)
                ?.trimEnd('\r', '\n')
                .orEmpty()
        }
        return aiResponse.trim()
    }
}
