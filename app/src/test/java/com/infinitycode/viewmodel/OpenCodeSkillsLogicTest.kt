package com.infinitycode.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenCodeSkillsLogicTest {

    @Test
    fun parsesOwnerRepoAndSubPath() {
        assertEquals(GitHubSource("acme", "skills"), OpenCodeSkillsLogic.parseSource("acme/skills"))
        assertEquals(
            GitHubSource("acme", "skills", subPath = "tools/one"),
            OpenCodeSkillsLogic.parseSource("acme/skills/tools/one"),
        )
    }

    @Test
    fun parsesGithubUrlAndTreeLink() {
        assertEquals(
            GitHubSource("acme", "skills"),
            OpenCodeSkillsLogic.parseSource("https://github.com/acme/skills"),
        )
        assertEquals(
            GitHubSource("acme", "skills", ref = "main", subPath = "skills/pdf"),
            OpenCodeSkillsLogic.parseSource("https://github.com/acme/skills/tree/main/skills/pdf"),
        )
    }

    @Test
    fun rejectsNonGithubAndGarbage() {
        assertNull(OpenCodeSkillsLogic.parseSource(""))
        assertNull(OpenCodeSkillsLogic.parseSource("not a repo"))
        assertNull(OpenCodeSkillsLogic.parseSource("https://gitlab.com/acme/skills"))
    }

    @Test
    fun findsSkillFoldersThatContainSkillMd() {
        val found = OpenCodeSkillsLogic.skillFoldersFromTree(
            listOf(
                "README.md",
                "pdf/SKILL.md",
                "pdf/notes.md",
                "nested/web/SKILL.md",
                "empty/readme.txt",
            ),
        )

        assertEquals(listOf("pdf", "nested/web"), found.map { it.folder })
    }

    @Test
    fun subPathRestrictsDiscovery() {
        val found = OpenCodeSkillsLogic.skillFoldersFromTree(
            listOf("a/SKILL.md", "b/c/SKILL.md"),
            subPath = "b",
        )

        assertEquals(listOf("b/c"), found.map { it.folder })
    }

    @Test
    fun pathSafetyRejectsTraversalAndAbsolute() {
        assertTrue(OpenCodeSkillsLogic.isPathSafe("pdf/SKILL.md"))
        assertTrue(OpenCodeSkillsLogic.isPathSafe(""))
        assertFalse(OpenCodeSkillsLogic.isPathSafe("../secret"))
        assertFalse(OpenCodeSkillsLogic.isPathSafe("a/../../b"))
        assertFalse(OpenCodeSkillsLogic.isPathSafe("/etc/passwd"))
        assertFalse(OpenCodeSkillsLogic.isPathSafe("a\\b"))
    }

    @Test
    fun discoveryErrorsCoverRateLimitOfflineAnd404() {
        assertEquals(SkillDiscoveryError.RateLimited, OpenCodeSkillsLogic.discoveryErrorFor(403, true))
        assertEquals(SkillDiscoveryError.RateLimited, OpenCodeSkillsLogic.discoveryErrorFor(403, false))
        assertEquals(SkillDiscoveryError.NoSkillsFound, OpenCodeSkillsLogic.discoveryErrorFor(404, false))
        assertEquals(SkillDiscoveryError.Http(500), OpenCodeSkillsLogic.discoveryErrorFor(500, false))
    }
}