package com.infinitycode.rea

import com.infinitycode.engine.OpenCodeSkillPolicies
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReaSkillInstallerTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var skillsRoot: File

    @Before
    fun setUp() {
        skillsRoot = File(temp.root, "skills")
    }

    private fun sha(text: String): String = ReaHashing.sha256(text.toByteArray())

    private fun packageOf(vararg files: Pair<String, String>): SkillPackage = SkillPackage(
        id = "reverse-engineer-anything",
        sourceUrl = "https://github.com/morluto/rea",
        commit = ReaPinned.reaSkill.commit,
        files = files.map { (path, text) -> SkillFile(path, text.toByteArray().size.toLong(), sha(text)) },
        folder = ".agents/skills/reverse-engineer-anything",
    )

    private fun installer(files: Map<String, String>, requested: MutableList<String>? = null): ReaSkillInstaller =
        ReaSkillInstaller(skillsRoot) { url ->
            requested?.add(url)
            files[url]?.toByteArray() ?: throw ReaSkillException("unexpected URL: $url")
        }

    /** Files keyed by path relative to the pinned skill folder; the URL is built the same way. */
    private fun installerByPath(
        files: Map<String, String>,
        requested: MutableList<String>? = null,
    ): ReaSkillInstaller = installer(
        files.mapKeys { (path, _) -> ReaSkillSource.rea().fileUrl(path) },
        requested,
    )

    private fun sourceFor(pkg: SkillPackage): ReaSkillSource = ReaSkillSource.rea().copy(folder = pkg.folder)

    @Test
    fun installsEveryFileAndRecordsThePinnedSource() {
        val requested = mutableListOf<String>()
        val pkg = packageOf("SKILL.md" to "---\nname: reverse-engineer-anything\n---\nbody", "references/a.md" to "ref")
        val urls = pkg.files.associate { file ->
            ReaSkillSource.rea().fileUrl(file.relativePath) to
                if (file.relativePath == "SKILL.md") "---\nname: reverse-engineer-anything\n---\nbody" else "ref"
        }

        val result = installer(urls, requested).install(pkg, sourceFor(pkg)).getOrThrow()

        assertEquals("reverse-engineer-anything", result.id)
        assertEquals(2, result.filesWritten)
        assertTrue(result.sourceRecorded)
        assertEquals(urls.keys.toList(), requested)
        assertEquals("ref", File(skillsRoot, "reverse-engineer-anything/references/a.md").readText())
        assertFalse(skillsRoot.listFiles().orEmpty().any { it.name.startsWith(".staging") })

        val record = JSONObject(File(skillsRoot, "reverse-engineer-anything/.infinity-source.json").readText())
        assertEquals("https://github.com/morluto/rea", record.getString("source"))
        assertEquals(ReaPinned.reaSkill.commit, record.getString("commit"))
        assertEquals(".agents/skills/reverse-engineer-anything", record.getString("folder"))
        assertEquals("infinity-rea", record.getString("managed_by"))
        assertEquals(
            "https://github.com/morluto/rea/tree/${ReaPinned.reaSkill.commit}/.agents/skills/reverse-engineer-anything",
            record.getString("html_url"),
        )
    }

    @Test
    fun traversalIsRejectedAndNothingIsWrittenOutsideTheSkillsFolder() {
        val pkg = packageOf("SKILL.md" to "ok", "../escape.md" to "bad")
        val result = installerByPath(mapOf("SKILL.md" to "ok", "../escape.md" to "bad")).install(pkg, sourceFor(pkg))

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("unsafe skill path"))
        assertFalse(File(temp.root, "escape.md").exists())
        assertFalse(File(temp.root, "skills/escape.md").exists())
        assertFalse(File(skillsRoot, "reverse-engineer-anything").exists())
    }

    @Test
    fun anUnsafeSkillIdIsRejected() {
        val pkg = packageOf("SKILL.md" to "ok").copy(id = "../evil", folder = "")
        val result = installerByPath(mapOf("SKILL.md" to "ok")).install(pkg, sourceFor(pkg))

        assertTrue(result.isFailure)
        assertFalse(File(temp.root, "evil").exists())
    }

    @Test
    fun aDownloadOverTheFileCapIsRejectedAndStagingIsDeleted() {
        val pkg = packageOf("SKILL.md" to "small")
        val oversized = "x".repeat((SkillSafety.MAX_FILE_BYTES + 1).toInt())
        val result = installerByPath(mapOf("SKILL.md" to oversized)).install(pkg, sourceFor(pkg))

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("1 MiB"))
        assertFalse(File(skillsRoot, "reverse-engineer-anything").exists())
        assertFalse(skillsRoot.listFiles().orEmpty().any { it.name.startsWith(".staging") })
    }

    @Test
    fun aChecksumMismatchDeletesTheDownloadAndKeepsThePreviousVersion() {
        val first = packageOf("SKILL.md" to "version one")
        installerByPath(mapOf("SKILL.md" to "version one")).install(first, sourceFor(first)).getOrThrow()

        val second = packageOf("SKILL.md" to "version two")
        val result = installerByPath(mapOf("SKILL.md" to "tampered")).install(second, sourceFor(second))

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("Checksum mismatch"))
        assertEquals("version one", File(skillsRoot, "reverse-engineer-anything/SKILL.md").readText())
        assertFalse(skillsRoot.listFiles().orEmpty().any { it.name.startsWith(".staging") })
    }

    @Test
    fun updatingADisabledSkillKeepsItDisabled() {
        var disabled = false
        var disableCalls = 0
        val first = packageOf("SKILL.md" to "one")
        installerByPath(mapOf("SKILL.md" to "one")).install(
            first,
            sourceFor(first),
            isDisabled = { disabled },
            disable = { disabled = true; disableCalls++ },
        ).getOrThrow()
        assertEquals(0, disableCalls)

        disabled = true
        val second = packageOf("SKILL.md" to "two")
        val result = installerByPath(mapOf("SKILL.md" to "two")).install(
            second,
            sourceFor(second),
            isDisabled = { disabled },
            disable = { disabled = true; disableCalls++ },
        ).getOrThrow()

        assertTrue(result.wasDisabled)
        assertEquals(1, disableCalls)
        assertTrue(disabled)
        assertEquals("two", File(skillsRoot, "reverse-engineer-anything/SKILL.md").readText())
    }

    @Test
    fun aRealOpenCodePolicyStaysOffThroughAnUpdate() {
        val config = File(temp.root, "opencode.json")
        OpenCodeSkillPolicies.setEnabled(config, "reverse-engineer-anything", false).getOrThrow()
        assertTrue(OpenCodeSkillPolicies.isDisabled(config, "reverse-engineer-anything"))

        val pkg = packageOf("SKILL.md" to "new")
        installerByPath(mapOf("SKILL.md" to "new")).install(
            pkg,
            sourceFor(pkg),
            isDisabled = { OpenCodeSkillPolicies.isDisabled(config, it) },
            disable = { OpenCodeSkillPolicies.setEnabled(config, it, false).getOrThrow() },
        ).getOrThrow()

        assertTrue(OpenCodeSkillPolicies.isDisabled(config, "reverse-engineer-anything"))
    }

    @Test
    fun theBundledCraftSkillIsValidAndFollowsTheSavedToolsets() {
        val pkg = ReaBundledSkills.craftSkill(listOf("native", "android"))
        assertTrue(SkillSafety.validate(pkg).valid)
        assertTrue(ReaBundledSkills.craftSkillMarkdown(listOf("native", "android")).contains("native, android"))
        assertTrue(ReaBundledSkills.craftSkillMarkdown().contains("enable_toolset"))

        val source = ReaSkillSource(
            sourceUrl = pkg.sourceUrl,
            rawBaseUrl = "https://raw.githubusercontent.com/storytold/craft-anything",
            commit = pkg.commit,
        )
        val result = ReaSkillInstaller(skillsRoot) { error("must not download bundled files") }.install(
            pkg,
            source,
            inlineFiles = ReaBundledSkills.craftInlineFiles(listOf("native", "android")),
        ).getOrThrow()

        assertEquals("craft-anything", result.id)
        val text = File(skillsRoot, "craft-anything/SKILL.md").readText()
        assertTrue(text.contains("name: craft-anything"))
        assertTrue(text.contains("native, android"))
        assertEquals(ReaBundledSkills.CRAFT_COMMIT, JSONObject(
            File(skillsRoot, "craft-anything/.infinity-source.json").readText(),
        ).getString("commit"))
    }
}
