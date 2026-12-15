package com.infinitycode.viewmodel

import com.infinitycode.engine.OpenCodePermissionRule

/**
 * Maps the app's three-plus-one chat permission modes onto OpenCode session permission rules.
 *
 * The rules are returned from one pure function so the behaviour is tested on plain JVM. Pass
 * [plan] = true for the Plan agent, which always keeps edits denied.
 *
 * Verified against the OpenCode config schema (`permissions` / `Permission.Rule` with
 * `{action, resource, effect}`). The action names used here follow the reference app's session
 * rules (`shell`, `edit`, `webfetch`, `websearch`, `external_directory`); the config schema lists
 * `tool.use`, `mcp.use`, `skill.use`, so the exact accepted session action names are UNVERIFIED.
 */
object OpenCodeSessionRules {

    const val ACTION_ALL = "*"
    const val ACTION_SHELL = "shell"
    const val ACTION_EDIT = "edit"
    const val ACTION_WEBFETCH = "webfetch"
    const val ACTION_WEBSEARCH = "websearch"
    const val ACTION_EXTERNAL_DIRECTORY = "external_directory"

    const val EFFECT_ALLOW = "allow"
    const val EFFECT_ASK = "ask"
    const val EFFECT_DENY = "deny"

    private const val RESOURCE_ALL = "*"

    /**
     * Returns the rules to send, or null when no rules should be sent at all
     * ([ChatPermissionPolicy.OPENCODE_RULES]: OpenCode's own config rules apply).
     */
    fun rulesFor(mode: ChatPermissionPolicy, plan: Boolean): List<OpenCodePermissionRule>? = when (mode) {
        ChatPermissionPolicy.APPROVE_FOR_ME -> buildList {
            add(rule(ACTION_SHELL, EFFECT_ASK))
            if (!plan) add(rule(ACTION_EDIT, EFFECT_ASK))
            add(rule(ACTION_WEBFETCH, EFFECT_ASK))
            add(rule(ACTION_WEBSEARCH, EFFECT_ASK))
            add(rule(ACTION_EXTERNAL_DIRECTORY, EFFECT_ASK))
        }

        ChatPermissionPolicy.AUTO_APPROVE -> buildList {
            add(rule(ACTION_ALL, EFFECT_ALLOW))
            if (plan) add(rule(ACTION_EDIT, EFFECT_DENY))
        }

        ChatPermissionPolicy.READ_ONLY -> listOf(
            rule(ACTION_EDIT, EFFECT_DENY),
            rule(ACTION_SHELL, EFFECT_DENY),
        )

        ChatPermissionPolicy.OPENCODE_RULES -> null
    }

    /** Convenience for the agent enum used by the chat chip. */
    fun rulesFor(mode: ChatPermissionPolicy, agent: ChatAgentMode): List<OpenCodePermissionRule>? =
        rulesFor(mode, plan = agent == ChatAgentMode.PLAN)

    /** True when a mode change must be sent to OpenCode (same mode is a no-op). */
    fun shouldSendChange(current: ChatPermissionPolicy, next: ChatPermissionPolicy): Boolean = current != next

    private fun rule(action: String, effect: String, resource: String = RESOURCE_ALL): OpenCodePermissionRule =
        OpenCodePermissionRule(action = action, resource = resource, effect = effect)
}