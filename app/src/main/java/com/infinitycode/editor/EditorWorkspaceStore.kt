package com.infinitycode.editor

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class PersistedEditorPreferences(
    val themePreset: EditorThemePreset = EditorThemePreset.DARCULA,
    val fontFamily: EditorFontFamily = EditorFontFamily.JETBRAINS_MONO,
    val fontSizeSp: Float = 14f,
    val tabWidth: Int = 4,
    val wordWrap: Boolean = false,
    val showWhitespace: Boolean = false,
    val showLineNumbers: Boolean = true,
)

data class PersistedProjectEditorState(
    val expandedDirs: Set<String> = emptySet(),
    val recentFiles: List<String> = emptyList(),
    val openTabPaths: List<String> = emptyList(),
    val activeTabPath: String? = null,
)

/**
 * Lightweight persistent store for editor appearance settings and per-project explorer state
 * (expanded folders, recent files up to [MAX_RECENT_FILES], open tabs, and active tab).
 */
class EditorWorkspaceStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE,
    )

    suspend fun loadPreferences(): PersistedEditorPreferences = withContext(Dispatchers.IO) {
        PersistedEditorPreferences(
            themePreset = EditorThemePreset.fromId(prefs.getString(KEY_THEME, null)),
            fontFamily = EditorFontFamily.fromId(prefs.getString(KEY_FONT_FAMILY, null)),
            fontSizeSp = prefs.getFloat(KEY_FONT_SIZE_SP, 14f).coerceIn(10f, 28f),
            tabWidth = prefs.getInt(KEY_TAB_WIDTH, 4).coerceIn(2, 8),
            wordWrap = prefs.getBoolean(KEY_WORD_WRAP, false),
            showWhitespace = prefs.getBoolean(KEY_SHOW_WHITESPACE, false),
            showLineNumbers = prefs.getBoolean(KEY_SHOW_LINE_NUMBERS, true),
        )
    }

    suspend fun savePreferences(state: PersistedEditorPreferences) = withContext(Dispatchers.IO) {
        prefs.edit()
            .putString(KEY_THEME, state.themePreset.id)
            .putString(KEY_FONT_FAMILY, state.fontFamily.id)
            .putFloat(KEY_FONT_SIZE_SP, state.fontSizeSp.coerceIn(10f, 28f))
            .putInt(KEY_TAB_WIDTH, state.tabWidth.coerceIn(2, 8))
            .putBoolean(KEY_WORD_WRAP, state.wordWrap)
            .putBoolean(KEY_SHOW_WHITESPACE, state.showWhitespace)
            .putBoolean(KEY_SHOW_LINE_NUMBERS, state.showLineNumbers)
            .apply()
    }

    suspend fun loadProjectState(projectId: String): PersistedProjectEditorState =
        withContext(Dispatchers.IO) {
            val raw = prefs.getString("$KEY_PROJECT_PREFIX$projectId", null)
            if (raw.isNullOrBlank()) return@withContext PersistedProjectEditorState()
            runCatching {
                val obj = JSONObject(raw)
                val expanded = jsonArrayToList(obj.optJSONArray("expandedDirs")).toSet()
                val recent = jsonArrayToList(obj.optJSONArray("recentFiles")).take(MAX_RECENT_FILES)
                val tabs = jsonArrayToList(obj.optJSONArray("openTabPaths"))
                val active = obj.optString("activeTabPath", "").ifBlank { null }
                PersistedProjectEditorState(
                    expandedDirs = expanded,
                    recentFiles = recent,
                    openTabPaths = tabs,
                    activeTabPath = active,
                )
            }.getOrDefault(PersistedProjectEditorState())
        }

    suspend fun saveProjectState(
        projectId: String,
        state: PersistedProjectEditorState,
    ) = withContext(Dispatchers.IO) {
        val obj = JSONObject().apply {
            put("expandedDirs", JSONArray(state.expandedDirs.toList()))
            put("recentFiles", JSONArray(state.recentFiles.take(MAX_RECENT_FILES)))
            put("openTabPaths", JSONArray(state.openTabPaths))
            if (!state.activeTabPath.isNullOrBlank()) {
                put("activeTabPath", state.activeTabPath)
            }
        }
        prefs.edit().putString("$KEY_PROJECT_PREFIX$projectId", obj.toString()).apply()
    }

    private fun jsonArrayToList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "")
                if (s.isNotEmpty()) add(s)
            }
        }
    }

    companion object {
        const val MAX_RECENT_FILES = 10
        private const val PREFS_NAME = "infinity_editor_workspace_prefs"
        private const val KEY_THEME = "editor_theme_preset"
        private const val KEY_FONT_FAMILY = "editor_font_family"
        private const val KEY_FONT_SIZE_SP = "editor_font_size_sp"
        private const val KEY_TAB_WIDTH = "editor_tab_width"
        private const val KEY_WORD_WRAP = "editor_word_wrap"
        private const val KEY_SHOW_WHITESPACE = "editor_show_whitespace"
        private const val KEY_SHOW_LINE_NUMBERS = "editor_show_line_numbers"
        private const val KEY_PROJECT_PREFIX = "editor_proj_state_"
    }
}
