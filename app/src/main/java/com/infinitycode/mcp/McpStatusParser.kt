package com.infinitycode.mcp

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Parses OpenCode's `GET /api/mcp` response into `server name -> (status, error)`.
 *
 * OpenCode has used both a `data` array of `{ name, status: { status, error } }` entries and an
 * object map of server names; both shapes are accepted so an API change cannot break the page.
 */
object McpStatusParser {

    fun parse(body: String): Map<String, Pair<String?, String?>> {
        val root = runCatching { Json.parseToJsonElement(body) }.getOrNull() ?: return emptyMap()
        val result = LinkedHashMap<String, Pair<String?, String?>>()
        when (root) {
            is JsonArray -> parseArray(root, result)
            is JsonObject -> {
                val data = root["data"] ?: root["servers"]
                when (data) {
                    is JsonArray -> parseArray(data, result)
                    is JsonObject -> {
                        val nested = data["data"]
                        if (nested is JsonArray) {
                            parseArray(nested, result)
                        } else {
                            data.forEach { (name, value) ->
                                when (value) {
                                    is JsonObject -> result[name] = statusOf(value)
                                    is JsonPrimitive -> {
                                        val status = value.contentOrNull?.takeIf { it.isNotBlank() }
                                        if (status != null) result[name] = status to null
                                    }
                                    else -> Unit
                                }
                            }
                        }
                    }
                    else -> Unit
                }
            }
            else -> Unit
        }
        return result
    }

    private fun parseArray(
        array: JsonArray,
        out: MutableMap<String, Pair<String?, String?>>,
    ) {
        array.forEach { element ->
            val item = element as? JsonObject ?: return@forEach
            val name = (item["name"] ?: item["id"])
                ?.let { (it as? JsonPrimitive)?.contentOrNull }
                ?.takeIf { it.isNotBlank() }
                ?: return@forEach
            out[name] = statusOf(item)
        }
    }

    private fun statusOf(item: JsonObject): Pair<String?, String?> {
        val statusElement: JsonElement? = item["status"] ?: item["state"]
        val status = when (statusElement) {
            is JsonPrimitive -> statusElement.contentOrNull?.takeIf { it.isNotBlank() }
            is JsonObject -> (statusElement["status"] ?: statusElement["state"])
                ?.let { (it as? JsonPrimitive)?.contentOrNull }
                ?.takeIf { it.isNotBlank() }
            else -> null
        }
        val errorElement = (statusElement as? JsonObject)?.get("error") ?: item["error"]
        val error = (errorElement as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        return status to error
    }
}