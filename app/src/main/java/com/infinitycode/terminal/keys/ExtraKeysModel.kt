package com.infinitycode.terminal.keys

/**
 * Pure extra-keys model for the terminal toolbar, independent of Android.
 *
 * The model is a small editable grid: rows of named keys, each with an optional display label and a
 * "repeat" flag (hold-to-repeat). It validates keys against a catalog, caps the grid, and can
 * import/export a compact text format so people can share layouts.
 */
data class ExtraKey(
    val key: String,
    val label: String? = null,
    val repeat: Boolean = false,
) {
    val isModifier: Boolean get() = ExtraKeysModel.isModifier(key)
}

enum class ExtraKeysRejection { UNKNOWN_KEY, EMPTY_KEY, TOO_MANY_ROWS, TOO_MANY_KEYS, BAD_INDEX, EMPTY_LAYOUT, LABEL_TOO_LONG }

sealed class ExtraKeysResult {
    data class Changed(val rows: List<List<ExtraKey>>) : ExtraKeysResult()
    data class Rejected(val reason: ExtraKeysRejection) : ExtraKeysResult()
}

object ExtraKeysModel {
    const val MAX_ROWS = 4
    const val MAX_KEYS_PER_ROW = 12
    const val MAX_LABEL_LENGTH = 6

    const val CTRL = "CTRL"
    const val ALT = "ALT"

    /** Named keys the toolbar understands, mapped to the byte/cluster they send when not a modifier. */
    private val NAMED_KEYS: Map<String, String> = mapOf(
        "ESC" to "\u001b",
        "TAB" to "\t",
        "ENTER" to "\r",
        "BKSP" to "\u007f",
        "DEL" to "\u001b[3~",
        "UP" to "\u001b[A",
        "DOWN" to "\u001b[B",
        "RIGHT" to "\u001b[C",
        "LEFT" to "\u001b[D",
        "HOME" to "\u001b[H",
        "END" to "\u001b[F",
        "PGUP" to "\u001b[5~",
        "PGDN" to "\u001b[6~",
        "INS" to "\u001b[2~",
        "SPACE" to " ",
        "PIPE" to "|",
        "SLASH" to "/",
        "MINUS" to "-",
        "TILDE" to "~",
        "CTRL+C" to "\u0003",
        "CTRL+D" to "\u0004",
        "CTRL+L" to "\u000c",
        "CTRL+Z" to "\u001a",
    ) + (1..12).associate { "F$it" to "\u001b[${10 + it}~" }

    private val ALIASES = mapOf(
        "ESCAPE" to "ESC",
        "BACKSPACE" to "BKSP",
        "DELETE" to "DEL",
        "RETURN" to "ENTER",
        "INSERT" to "INS",
        "PAGEUP" to "PGUP",
        "PAGEDOWN" to "PGDN",
        "ARROWUP" to "UP",
        "ARROWDOWN" to "DOWN",
        "ARROWLEFT" to "LEFT",
        "ARROWRIGHT" to "RIGHT",
    )

    const val DEFAULT_LAYOUT = "ESC TAB ENTER BKSP CTRL ALT UP DOWN LEFT RIGHT CTRL+C"

    fun normalize(key: String): String {
        val upper = key.trim().uppercase()
        return ALIASES[upper] ?: upper
    }

    fun isModifier(key: String): Boolean = normalize(key) == CTRL || normalize(key) == ALT

    fun isKnown(key: String): Boolean {
        val normalized = normalize(key)
        return normalized == CTRL || normalized == ALT || normalized in NAMED_KEYS
    }

    /** All named keys, for the extra-keys editor's suggestions. Excludes the two modifiers. */
    fun knownKeyNames(): List<String> = NAMED_KEYS.keys.sorted()

    /** The bytes/cluster a non-modifier key sends, or null for modifiers. */
    fun sequenceOf(key: String): String? = NAMED_KEYS[normalize(key)]

    fun defaultRows(): List<List<ExtraKey>> = listOf(
        defaultRowKeys.map { ExtraKey(it) },
    )

    private val defaultRowKeys = listOf(
        "ESC", "TAB", "ENTER", "BKSP", "CTRL", "ALT", "UP", "DOWN", "LEFT", "RIGHT", "CTRL+C",
    )

    fun addKey(rows: List<List<ExtraKey>>, rowIndex: Int, key: String): ExtraKeysResult {
        val normalized = normalize(key)
        if (normalized.isBlank()) return ExtraKeysResult.Rejected(ExtraKeysRejection.EMPTY_KEY)
        if (!isKnown(normalized)) return ExtraKeysResult.Rejected(ExtraKeysRejection.UNKNOWN_KEY)
        val row = rows.getOrNull(rowIndex) ?: return ExtraKeysResult.Rejected(ExtraKeysRejection.BAD_INDEX)
        if (row.size >= MAX_KEYS_PER_ROW) return ExtraKeysResult.Rejected(ExtraKeysRejection.TOO_MANY_KEYS)
        val updated = rows.toMutableList()
        updated[rowIndex] = row + ExtraKey(normalized)
        return ExtraKeysResult.Changed(updated)
    }

    fun addRow(rows: List<List<ExtraKey>>): ExtraKeysResult {
        if (rows.size >= MAX_ROWS) return ExtraKeysResult.Rejected(ExtraKeysRejection.TOO_MANY_ROWS)
        return ExtraKeysResult.Changed(rows + listOf(emptyList()))
    }

    fun removeKey(rows: List<List<ExtraKey>>, rowIndex: Int, keyIndex: Int): ExtraKeysResult {
        val row = rows.getOrNull(rowIndex) ?: return ExtraKeysResult.Rejected(ExtraKeysRejection.BAD_INDEX)
        if (keyIndex !in row.indices) return ExtraKeysResult.Rejected(ExtraKeysRejection.BAD_INDEX)
        val updated = rows.toMutableList()
        updated[rowIndex] = row.filterIndexed { index, _ -> index != keyIndex }
        return ExtraKeysResult.Changed(updated)
    }

    fun moveKey(rows: List<List<ExtraKey>>, rowIndex: Int, from: Int, to: Int): ExtraKeysResult {
        val row = rows.getOrNull(rowIndex) ?: return ExtraKeysResult.Rejected(ExtraKeysRejection.BAD_INDEX)
        if (from !in row.indices || to !in row.indices) return ExtraKeysResult.Rejected(ExtraKeysRejection.BAD_INDEX)
        if (from == to) return ExtraKeysResult.Changed(rows)
        val mutable = row.toMutableList()
        val item = mutable.removeAt(from)
        mutable.add(to, item)
        val updated = rows.toMutableList()
        updated[rowIndex] = mutable
        return ExtraKeysResult.Changed(updated)
    }

    fun relabel(rows: List<List<ExtraKey>>, rowIndex: Int, keyIndex: Int, label: String?): ExtraKeysResult {
        val row = rows.getOrNull(rowIndex) ?: return ExtraKeysResult.Rejected(ExtraKeysRejection.BAD_INDEX)
        if (keyIndex !in row.indices) return ExtraKeysResult.Rejected(ExtraKeysRejection.BAD_INDEX)
        val clean = label?.trim()?.ifBlank { null }
        if (clean != null && clean.length > MAX_LABEL_LENGTH) {
            return ExtraKeysResult.Rejected(ExtraKeysRejection.LABEL_TOO_LONG)
        }
        val updated = rows.toMutableList()
        updated[rowIndex] = row.mapIndexed { index, spec -> if (index == keyIndex) spec.copy(label = clean) else spec }
        return ExtraKeysResult.Changed(updated)
    }

    fun displayLabel(spec: ExtraKey): String = spec.label?.takeIf { it.isNotBlank() } ?: labelOf(spec.key)

    fun labelOf(key: String): String {
        val normalized = normalize(key)
        if (normalized in NAMED_KEYS) return normalized
        // Unknown keys still display something predictable instead of crashing the toolbar.
        return normalized.ifBlank { "?" }
    }

    /** Parses "ESC TAB CTRL ALT" per line, or "Label=KEY" for a custom label. Unknown keys are skipped. */
    fun parse(text: String?): ExtraKeysResult {
        if (text.isNullOrBlank()) return ExtraKeysResult.Rejected(ExtraKeysRejection.EMPTY_LAYOUT)
        val rows = mutableListOf<List<ExtraKey>>()
        for (rawLine in text.lines()) {
            if (rows.size >= MAX_ROWS) break
            val parts = rawLine.split(Regex("[\\s,]+")).filter { it.isNotBlank() }
            if (parts.isEmpty()) continue
            val keys = ArrayList<ExtraKey>()
            for (part in parts) {
                if (keys.size >= MAX_KEYS_PER_ROW) break
                val (label, token) = if ('=' in part) {
                    part.substringBefore('=').trim().ifBlank { null } to part.substringAfter('=')
                } else {
                    null to part
                }
                val normalized = normalize(token)
                if (!isKnown(normalized)) continue
                val safeLabel = label?.take(MAX_LABEL_LENGTH)
                keys += ExtraKey(normalized, safeLabel)
            }
            if (keys.isNotEmpty()) rows += keys
        }
        return if (rows.isEmpty()) ExtraKeysResult.Rejected(ExtraKeysRejection.EMPTY_LAYOUT) else ExtraKeysResult.Changed(rows)
    }

    fun parseOrDefault(text: String?): List<List<ExtraKey>> = when (val result = parse(text)) {
        is ExtraKeysResult.Changed -> result.rows
        is ExtraKeysResult.Rejected -> defaultRows()
    }

    fun export(rows: List<List<ExtraKey>>): String = rows.joinToString("\n") { row ->
        row.joinToString(" ") { spec ->
            val label = spec.label
            if (label.isNullOrBlank()) spec.key else "$label=${spec.key}"
        }
    }
}
