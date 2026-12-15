package com.infinitycode.rea

/** SHA-256 helpers shared by pinned downloads and skill staging. */
object ReaHashing {
    fun sha256(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
}

/**
 * Skills bundled by Infinity Code itself. The Craft Anything skill is ours: it explains the
 * installed binary, the evidence rules and how to enable toolsets, and it is rewritten when the
 * saved toolset preference changes. Reinstalling only changes files; OpenCode's `skill.use`
 * policy is left alone, so a skill that was turned off stays off.
 */
object ReaBundledSkills {

    const val CRAFT_ID = "craft-anything"
    const val REA_ID = "reverse-engineer-anything"

    /** Tag commit of craft-anything v0.7.0, recorded as the skill's source. */
    const val CRAFT_COMMIT = "147ae6fec8af767c5e90dc190794c2610431d52e"

    private const val CRAFT_SKILL_BODY = """---
name: craft-anything
description: Explain how shipped software works using Craft Anything's evidence tools. Use for investigating native, Android, web and firmware targets, keeping a brief/plan/findings record, and citing evidence ids. Only for targets the person owns or is allowed to test.
metadata:
  version: "1"
---

# Craft Anything

Craft Anything is installed as `craft-anything-cli` and runs as the `craft-anything` MCP server.
It shows how software works with evidence: each observation gets an evidence id, and findings cite
those ids. Do not present guesses as facts.

## Authorized use

Analyse only apps, files and devices the person owns or is explicitly allowed to test. Do not use
these tools to bypass DRM, logins, paywalls or anti-cheat, to attack other people's systems, or to
hide what the tools do. Refuse requests that ask for that, and explain why.

## Start every investigation

1. Call `core_investigation_show` and `core_session_show` to see the current project state.
2. Open the target with `core_target_open` (absolute path), then ask for summaries before detail.
3. Write the brief and plan with `core_brief_write` and `core_plan_update`.
4. Record observations with `core_hypothesis_record` / `core_finding_record`, citing evidence ids.
5. Keep open questions as unknowns and write `core_handoff_write` at the end of each turn.
6. Read tool results before acting; page through large outputs instead of guessing.

## Toolsets

Only the Essentials tools are loaded at first. Use `list_toolsets` to see the groups and
`enable_toolset` to add only the groups the current task needs (for example native, Android or web).
Turn groups off again when they are no longer needed. The MCP command has no toolset-selection
flag in v0.7.0, so never invent one.

## Evidence rules

- Cite evidence ids for every finding; separate observations from inferences.
- Quote exact paths, offsets, versions and command output when they matter.
- If a tool cannot run (missing native tool, device, capture or approval), say so and record it as
  an unknown instead of filling the gap.
- Tools that run code or change a device need the person's approval; ask first.
- Never print secrets, tokens or personal data from a target in the chat or in a report.
"""

    /** Full SKILL.md for Craft Anything, including the toolsets the person prefers. */
    fun craftSkillMarkdown(toolsets: List<String> = emptyList()): String =
        CRAFT_SKILL_BODY.trimEnd() + "\n\n## This device's toolsets\n\n" +
            CraftToolsetArgs.advisory(toolsets) + "\n"

    fun craftSkill(toolsets: List<String> = emptyList()): SkillPackage {
        val bytes = craftSkillMarkdown(toolsets).toByteArray(Charsets.UTF_8)
        return SkillPackage(
            id = CRAFT_ID,
            sourceUrl = "https://github.com/storytold/craft-anything",
            commit = CRAFT_COMMIT,
            files = listOf(SkillFile("SKILL.md", bytes.size.toLong(), ReaHashing.sha256(bytes))),
        )
    }

    /** Craft files are authored here, so the installer does not download them. */
    fun craftInlineFiles(toolsets: List<String> = emptyList()): Map<String, ByteArray> =
        mapOf("SKILL.md" to craftSkillMarkdown(toolsets).toByteArray(Charsets.UTF_8))
}
