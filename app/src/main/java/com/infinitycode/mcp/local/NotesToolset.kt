package com.infinitycode.mcp.local

import android.content.Context
import com.infinitycode.automation.AutomationToolCallResult
import com.infinitycode.automation.AutomationToolSchema
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

data class LocalNote(
    val id: String,
    val title: String,
    val text: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
)

/**
 * Small file-backed notes store used by the Notes MCP preset. Writes atomically (tmp + rename) and
 * is safe for concurrent access from the server coroutines and reader calls.
 */
class LocalNotesStore(private val file: File) {

    private val lock = Any()

    fun list(): List<LocalNote> = synchronized(lock) { load() }

    fun get(id: String): LocalNote? = synchronized(lock) { load().firstOrNull { it.id == id } }

    fun create(title: String, text: String): LocalNote = synchronized(lock) {
        val now = System.currentTimeMillis()
        val note = LocalNote(
            id = "note_" + UUID.randomUUID().toString().take(8),
            title = title.trim().ifBlank { "Untitled" },
            text = text,
            createdAtMs = now,
            updatedAtMs = now,
        )
        val notes = load().toMutableList()
        notes.add(0, note)
        save(notes)
        note
    }

    fun update(id: String, title: String?, text: String?): LocalNote? = synchronized(lock) {
        val notes = load().toMutableList()
        val index = notes.indexOfFirst { it.id == id }
        if (index < 0) return null
        val existing = notes[index]
        val updated = existing.copy(
            title = title?.let { it.trim().ifBlank { "Untitled" } } ?: existing.title,
            text = text ?: existing.text,
            updatedAtMs = System.currentTimeMillis(),
        )
        notes[index] = updated
        save(notes)
        updated
    }

    fun append(id: String, text: String): LocalNote? = synchronized(lock) {
        val notes = load().toMutableList()
        val index = notes.indexOfFirst { it.id == id }
        if (index < 0) return null
        val existing = notes[index]
        val updated = existing.copy(
            text = if (existing.text.isBlank()) text else existing.text.trimEnd() + "\n" + text,
            updatedAtMs = System.currentTimeMillis(),
        )
        notes[index] = updated
        save(notes)
        updated
    }

    fun delete(id: String): Boolean = synchronized(lock) {
        val notes = load().toMutableList()
        val removed = notes.removeAll { it.id == id }
        if (removed) save(notes)
        removed
    }

    private fun load(): List<LocalNote> {
        if (!file.exists()) return emptyList()
        return runCatching {
            val array = JSONArray(file.readText())
            List(array.length()) { index ->
                val obj = array.optJSONObject(index) ?: JSONObject()
                LocalNote(
                    id = obj.optString("id"),
                    title = obj.optString("title"),
                    text = obj.optString("text"),
                    createdAtMs = obj.optLong("createdAtMs"),
                    updatedAtMs = obj.optLong("updatedAtMs"),
                )
            }.filter { it.id.isNotBlank() }
        }.getOrDefault(emptyList())
    }

    private fun save(notes: List<LocalNote>) {
        val array = JSONArray()
        notes.forEach { note ->
            array.put(
                JSONObject()
                    .put("id", note.id)
                    .put("title", note.title)
                    .put("text", note.text)
                    .put("createdAtMs", note.createdAtMs)
                    .put("updatedAtMs", note.updatedAtMs),
            )
        }
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(array.toString())
        if (!tmp.renameTo(file)) {
            tmp.delete()
            throw IllegalStateException("Could not write notes store ${file.path}")
        }
    }
}

/** Notes preset: list, read, create, update, append and delete local notes. */
class NotesToolset(context: Context) : LocalMcpToolset {

    private val store = LocalNotesStore(File(context.applicationContext.filesDir, "local_mcp_notes.json"))

    override val path: String = "/notes"
    override val serverName: String = "notes_mcp"
    override val instructions: String =
        "Local notes and to-do text stored on this device. Use notes_list to find ids, then " +
            "notes_get / notes_update / notes_append / notes_delete."

    override fun tools(): List<AutomationToolSchema> = listOf(
        AutomationToolSchema(
            name = TOOL_LIST,
            description = "List notes, newest first. Optional query filters title and body.",
            inputSchema = McpSchemas.objectSchema(
                properties = mapOf(
                    "query" to McpSchemas.string("Optional text to match in the title or body."),
                    "limit" to McpSchemas.integer("Maximum notes to return (1–100, default 20).", 1, 100),
                ),
            ),
        ),
        AutomationToolSchema(
            name = TOOL_GET,
            description = "Return one note, including its full text.",
            inputSchema = McpSchemas.objectSchema(
                properties = mapOf("id" to McpSchemas.string("Note id from notes_list.")),
                required = listOf("id"),
            ),
        ),
        AutomationToolSchema(
            name = TOOL_CREATE,
            description = "Create a note and return its new id.",
            inputSchema = McpSchemas.objectSchema(
                properties = mapOf(
                    "title" to McpSchemas.string("Short title."),
                    "text" to McpSchemas.string("Note body."),
                ),
                required = listOf("title", "text"),
            ),
        ),
        AutomationToolSchema(
            name = TOOL_UPDATE,
            description = "Replace a note's title and/or body.",
            inputSchema = McpSchemas.objectSchema(
                properties = mapOf(
                    "id" to McpSchemas.string("Note id."),
                    "title" to McpSchemas.string("New title (optional)."),
                    "text" to McpSchemas.string("New body (optional)."),
                ),
                required = listOf("id"),
            ),
        ),
        AutomationToolSchema(
            name = TOOL_APPEND,
            description = "Append text to the end of a note.",
            inputSchema = McpSchemas.objectSchema(
                properties = mapOf(
                    "id" to McpSchemas.string("Note id."),
                    "text" to McpSchemas.string("Text to append."),
                ),
                required = listOf("id", "text"),
            ),
        ),
        AutomationToolSchema(
            name = TOOL_DELETE,
            description = "Delete a note by id.",
            inputSchema = McpSchemas.objectSchema(
                properties = mapOf("id" to McpSchemas.string("Note id.")),
                required = listOf("id"),
            ),
        ),
    )

    override suspend fun execute(toolName: String, arguments: JSONObject): AutomationToolCallResult =
        when (toolName) {
            TOOL_LIST -> list(arguments)
            TOOL_GET -> get(arguments)
            TOOL_CREATE -> create(arguments)
            TOOL_UPDATE -> update(arguments)
            TOOL_APPEND -> append(arguments)
            TOOL_DELETE -> delete(arguments)
            else -> mcpFail("Unknown notes tool '$toolName'.")
        }

    private fun list(arguments: JSONObject): AutomationToolCallResult {
        val query = arguments.optString("query", "").trim()
        val limit = arguments.optInt("limit", 20).coerceIn(1, 100)
        val all = store.list()
        val filtered = if (query.isBlank()) {
            all
        } else {
            all.filter {
                it.title.contains(query, ignoreCase = true) || it.text.contains(query, ignoreCase = true)
            }
        }
        val array = JSONArray()
        filtered.take(limit).forEach { array.put(entry(it)) }
        return mcpJson(JSONObject().put("count", filtered.size).put("notes", array))
    }

    private fun get(arguments: JSONObject): AutomationToolCallResult {
        val id = arguments.optString("id", "").trim()
        val note = store.get(id) ?: return mcpFail("No note with id '$id'. Find ids with notes_list.")
        return mcpJson(noteJson(note, full = true))
    }

    private fun create(arguments: JSONObject): AutomationToolCallResult {
        val title = arguments.optString("title", "").trim()
        val text = arguments.optString("text")
        if (title.isEmpty() && text.isEmpty()) return mcpFail("Pass a title or text.")
        val note = store.create(title, text)
        return mcpJson(noteJson(note, full = true))
    }

    private fun update(arguments: JSONObject): AutomationToolCallResult {
        val id = arguments.optString("id", "").trim()
        val hasTitle = arguments.has("title") && !arguments.isNull("title")
        val hasText = arguments.has("text") && !arguments.isNull("text")
        if (!hasTitle && !hasText) return mcpFail("Pass title and/or text.")
        val note = store.update(
            id = id,
            title = if (hasTitle) arguments.optString("title") else null,
            text = if (hasText) arguments.optString("text") else null,
        ) ?: return mcpFail("No note with id '$id'.")
        return mcpJson(noteJson(note, full = true))
    }

    private fun append(arguments: JSONObject): AutomationToolCallResult {
        val id = arguments.optString("id", "").trim()
        val text = arguments.optString("text", "")
        if (text.isBlank()) return mcpFail("Pass text to append.")
        val note = store.append(id, text) ?: return mcpFail("No note with id '$id'.")
        return mcpJson(noteJson(note, full = true))
    }

    private fun delete(arguments: JSONObject): AutomationToolCallResult {
        val id = arguments.optString("id", "").trim()
        val removed = store.delete(id)
        if (!removed) return mcpFail("No note with id '$id'.")
        return mcpJson(JSONObject().put("deleted", true).put("id", id))
    }

    private fun entry(note: LocalNote): JSONObject = JSONObject()
        .put("id", note.id)
        .put("title", note.title)
        .put("preview", note.text.replace('\n', ' ').take(120))
        .put("updated_at_ms", note.updatedAtMs)

    private fun noteJson(note: LocalNote, full: Boolean): JSONObject = JSONObject()
        .put("id", note.id)
        .put("title", note.title)
        .put("text", if (full) note.text else note.text.take(120))
        .put("created_at_ms", note.createdAtMs)
        .put("updated_at_ms", note.updatedAtMs)

    private companion object {
        const val TOOL_LIST = "notes_list"
        const val TOOL_GET = "notes_get"
        const val TOOL_CREATE = "notes_create"
        const val TOOL_UPDATE = "notes_update"
        const val TOOL_APPEND = "notes_append"
        const val TOOL_DELETE = "notes_delete"
    }
}