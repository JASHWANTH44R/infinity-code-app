package com.infinitycode.engine

import java.io.File
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull

/**
 * OpenCode's `skill.use` policy: skills are turned off by adding
 * `{action:"skill.use", resource:<id>, effect:"deny"}` and turned back on by removing it.
 * Kept file-only so both the Skills page and the REA installer use the same rules.
 */
object OpenCodeSkillPolicies {

    fun disabledIds(configFile: File): Set<String> {
        val tree = OpenCodeConfigEditor.read(configFile).getOrNull() ?: return emptySet()
        val policies = tree["policies"] as? JsonArray ?: return emptySet()
        return policies.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            if ((obj["action"] as? JsonPrimitive)?.contentOrNull != "skill.use") return@mapNotNull null
            (obj["resource"] as? JsonPrimitive)?.contentOrNull
        }.toSet()
    }

    fun isDisabled(configFile: File, id: String): Boolean = id in disabledIds(configFile)

    fun setEnabled(configFile: File, id: String, enabled: Boolean): Result<Unit> =
        OpenCodeConfigEditor.update(configFile) { tree ->
            val policies = (tree["policies"] as? JsonArray)?.toMutableList() ?: mutableListOf()
            policies.removeAll { element ->
                val obj = element as? JsonObject ?: return@removeAll false
                (obj["action"] as? JsonPrimitive)?.contentOrNull == "skill.use" &&
                    (obj["resource"] as? JsonPrimitive)?.contentOrNull == id
            }
            if (!enabled) {
                policies.add(
                    buildJsonObject {
                        put("action", JsonPrimitive("skill.use"))
                        put("resource", JsonPrimitive(id))
                        put("effect", JsonPrimitive("deny"))
                    },
                )
            }
            if (policies.isEmpty()) tree.remove("policies") else tree["policies"] = JsonArray(policies)
        }
}
