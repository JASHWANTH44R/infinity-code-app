package com.infinitycode.terminal.keys

import android.content.Context

/**
 * Persists the user's extra-keys layout as the compact text format understood by [ExtraKeysModel].
 * Kept separate from the editor preferences so the terminal layout survives independently.
 */
class TerminalExtraKeysStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): List<List<ExtraKey>> {
        val saved = prefs.getString(KEY_LAYOUT, null)
        return ExtraKeysModel.parseOrDefault(saved)
    }

    fun save(rows: List<List<ExtraKey>>) {
        prefs.edit().putString(KEY_LAYOUT, ExtraKeysModel.export(rows)).apply()
    }

    fun reset(): List<List<ExtraKey>> {
        prefs.edit().remove(KEY_LAYOUT).apply()
        return ExtraKeysModel.defaultRows()
    }

    private companion object {
        const val PREFS_NAME = "infinity_terminal_extra_keys"
        const val KEY_LAYOUT = "layout"
    }
}
