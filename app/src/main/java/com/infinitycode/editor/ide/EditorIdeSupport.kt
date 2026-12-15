package com.infinitycode.editor.ide

/**
 * Pure editor support decisions: file-type to language, atomic save planning, draft recovery and
 * migration of the current editor settings/open files. No Android imports so it is JVM-testable.
 */

object EditorLanguageMap {
    private val BY_EXTENSION = mapOf(
        "kt" to "kotlin", "kts" to "kotlin",
        "java" to "java",
        "js" to "javascript", "mjs" to "javascript", "cjs" to "javascript", "jsx" to "javascriptreact",
        "ts" to "typescript", "tsx" to "typescriptreact",
        "py" to "python",
        "rb" to "ruby",
        "go" to "go",
        "rs" to "rust",
        "c" to "c", "h" to "c",
        "cpp" to "cpp", "cc" to "cpp", "cxx" to "cpp", "hpp" to "cpp",
        "cs" to "csharp",
        "php" to "php",
        "swift" to "swift",
        "sh" to "shellscript", "bash" to "shellscript", "zsh" to "shellscript",
        "json" to "json", "json5" to "json5",
        "xml" to "xml", "html" to "html", "htm" to "html",
        "css" to "css", "scss" to "scss", "less" to "less",
        "md" to "markdown", "markdown" to "markdown",
        "yml" to "yaml", "yaml" to "yaml",
        "toml" to "toml", "ini" to "ini", "properties" to "properties",
        "gradle" to "gradle",
        "sql" to "sql", "lua" to "lua", "dart" to "dart",
        "txt" to "plaintext", "log" to "log",
    )

    private val BY_FILE_NAME = mapOf(
        "makefile" to "makefile", "gnumakefile" to "makefile",
        "dockerfile" to "dockerfile",
        "cmakelists.txt" to "cmake",
        "androidmanifest.xml" to "xml",
        "build.gradle" to "gradle", "build.gradle.kts" to "kotlin",
        "settings.gradle" to "gradle", "settings.gradle.kts" to "kotlin",
        ".gitignore" to "gitignore", ".gitattributes" to "gitattributes",
        "readme" to "markdown", "readme.md" to "markdown",
    )

    /** Language id for a path; falls back to "plaintext" so the editor is never left without one. */
    fun languageFor(path: String): String {
        val name = path.substringAfterLast('/').lowercase()
        BY_FILE_NAME[name]?.let { return it }
        val extension = name.substringAfterLast('.', "")
        return BY_EXTENSION[extension] ?: "plaintext"
    }

    fun isTextPreviewable(path: String): Boolean = languageFor(path) != "plaintext" || path.substringAfterLast('.', "") in BY_EXTENSION
}

enum class SaveRejection { READ_ONLY, EXTERNAL_CONFLICT, TOO_LARGE }

sealed class SavePlan {
    /** Write to a sibling temp file, then rename over the target, keeping the original permissions. */
    data class AtomicWrite(val target: String, val tempSibling: String) : SavePlan()
    data class Rejected(val reason: SaveRejection) : SavePlan()
}

object EditorSavePlanner {
    const val DEFAULT_MAX_BYTES = 4L * 1024L * 1024L

    fun tempPathFor(targetPath: String): String = "$targetPath.infinity-tmp"

    fun plan(
        targetPath: String,
        contentBytes: Long,
        isReadOnly: Boolean,
        externalChangeDetected: Boolean,
        forceOverwriteExternal: Boolean = false,
        maxBytes: Long = DEFAULT_MAX_BYTES,
    ): SavePlan {
        if (isReadOnly) return SavePlan.Rejected(SaveRejection.READ_ONLY)
        if (contentBytes > maxBytes) return SavePlan.Rejected(SaveRejection.TOO_LARGE)
        if (externalChangeDetected && !forceOverwriteExternal) return SavePlan.Rejected(SaveRejection.EXTERNAL_CONFLICT)
        return SavePlan.AtomicWrite(target = targetPath, tempSibling = tempPathFor(targetPath))
    }
}

enum class RecoveryChoice { NOTHING_TO_RECOVER, RESTORE_DRAFT, KEEP_DISK, CONFLICT }

object EditorDraftRecovery {
    /**
     * Decides what to do with a persisted draft after a crash or process death:
     * - draft equals the disk text: nothing to recover;
     * - draft differs from the last saved text but the disk is unchanged: restore the draft;
     * - draft equals the last saved text: the disk already has it;
     * - disk changed as well: conflict, the user must choose.
     */
    fun decide(draft: String, lastSavedContent: String, diskContent: String): RecoveryChoice = when {
        draft == diskContent -> RecoveryChoice.NOTHING_TO_RECOVER
        draft == lastSavedContent -> RecoveryChoice.KEEP_DISK
        diskContent != lastSavedContent -> RecoveryChoice.CONFLICT
        else -> RecoveryChoice.RESTORE_DRAFT
    }
}

data class LegacyEditorSettings(
    val themeId: String?,
    val fontFamilyId: String?,
    val fontSizeSp: Float,
    val tabWidth: Int,
    val wordWrap: Boolean,
    val showWhitespace: Boolean,
    val showLineNumbers: Boolean,
)

data class IdeEditorSettings(
    val themeId: String,
    val fontFamilyId: String,
    val fontSizeSp: Float,
    val tabWidth: Int,
    val wordWrap: Boolean,
    val showWhitespace: Boolean,
    val showLineNumbers: Boolean,
)

object EditorSettingsMigration {
    const val DEFAULT_THEME = "default"
    const val DEFAULT_FONT = "jetbrains-mono"

    /** Clamps and defaults the legacy values so a bad stored value can never crash the new editor. */
    fun migrate(legacy: LegacyEditorSettings): IdeEditorSettings = IdeEditorSettings(
        themeId = legacy.themeId?.takeIf { it.isNotBlank() } ?: DEFAULT_THEME,
        fontFamilyId = legacy.fontFamilyId?.takeIf { it.isNotBlank() } ?: DEFAULT_FONT,
        fontSizeSp = legacy.fontSizeSp.coerceIn(10f, 28f),
        tabWidth = legacy.tabWidth.coerceIn(2, 8),
        wordWrap = legacy.wordWrap,
        showWhitespace = legacy.showWhitespace,
        showLineNumbers = legacy.showLineNumbers,
    )
}

data class OpenFilesPlan(val reopen: List<String>, val missing: List<String>)

object EditorSessionMigration {
    /** Reopens saved files that still exist, in order, capped; reports the ones that vanished. */
    fun planOpenFiles(savedPaths: List<String>, availablePaths: Set<String>, maxTabs: Int = 16): OpenFilesPlan {
        val reopen = ArrayList<String>()
        val missing = ArrayList<String>()
        for (path in savedPaths.distinct()) {
            if (reopen.size >= maxTabs) {
                missing += path
            } else if (path in availablePaths) {
                reopen += path
            } else {
                missing += path
            }
        }
        return OpenFilesPlan(reopen = reopen, missing = missing)
    }
}
