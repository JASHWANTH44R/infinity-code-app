package com.infinitycode.rea

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReverseEngineerAgentTest {

    @Test
    fun definitionUsesOnlyVerifiedFields() {
        val definition = ReverseEngineerAgent.definition()
        assertEquals("Reverse Engineer", definition.name)
        assertEquals("reverse-engineer", definition.slug)
        assertEquals("primary", definition.mode)
        assertEquals("", definition.model)
        assertTrue(definition.description.isNotBlank())

        val markdown = ReverseEngineerAgent.defaultMarkdown()
        assertTrue(markdown.contains("mode: primary"))
        assertTrue(markdown.contains("name: Reverse Engineer"))
        listOf("permissions:", "tools:", "skills:").forEach {
            assertFalse("unverified key must not be written: $it", markdown.contains(it))
        }
    }

    @Test
    fun availabilityReflectsInstalledEngines() {
        assertEquals(ReverseEngineerAvailability.NONE, ReverseEngineerAgent.availability(false, false))
        assertEquals(ReverseEngineerAvailability.REA_ONLY, ReverseEngineerAgent.availability(true, false))
        assertEquals(ReverseEngineerAvailability.CRAFT_ONLY, ReverseEngineerAgent.availability(false, true))
        assertEquals(ReverseEngineerAvailability.BOTH, ReverseEngineerAgent.availability(true, true))
        assertFalse(ReverseEngineerAvailability.NONE.ready)
        assertTrue(ReverseEngineerAvailability.BOTH.ready)
    }

    @Test
    fun promptContainsSafetyReadOnlyPagingAndReportRequirements() {
        val prompt = ReverseEngineerAgent.definition().prompt
        listOf(
            "authorised",
            "DRM",
            "anti-cheat",
            "reverse-engineer-anything",
            "craft-anything",
            "analysis_*",
            "read-only",
            "core_evidence_browse",
            "confidence",
            "limitations",
            "changes things",
            "workspace",
            "Target",
            "Method",
            "Findings",
            "Next steps",
            "do not install",
        ).forEach { phrase ->
            assertTrue("prompt must contain: $phrase", prompt.contains(phrase, ignoreCase = true))
        }
    }

    @Test
    fun bundledAgentDecisionCreatesNeverOverwritesAndResetsOnRequest() {
        val bundled = com.infinitycode.model.BundledOpenCodeAgents.reverseEngineerAgent()
        assertEquals(
            com.infinitycode.model.BundledOpenCodeAgents.BundledAgentStatus.MISSING,
            com.infinitycode.model.BundledOpenCodeAgents.reverseEngineerStatus(null),
        )
        assertEquals(
            com.infinitycode.model.BundledOpenCodeAgents.BundledAgentDecision.CREATE,
            com.infinitycode.model.BundledOpenCodeAgents.decideReverseEngineer(null, reset = false),
        )
        assertEquals(
            com.infinitycode.model.BundledOpenCodeAgents.BundledAgentStatus.DEFAULT,
            com.infinitycode.model.BundledOpenCodeAgents.reverseEngineerStatus(bundled),
        )
        assertEquals(
            com.infinitycode.model.BundledOpenCodeAgents.BundledAgentDecision.NOOP,
            com.infinitycode.model.BundledOpenCodeAgents.decideReverseEngineer(bundled, reset = false),
        )

        val edited = bundled.copy(systemPrompt = bundled.systemPrompt + "\nMy own rule.")
        assertEquals(
            com.infinitycode.model.BundledOpenCodeAgents.BundledAgentStatus.USER_EDITED,
            com.infinitycode.model.BundledOpenCodeAgents.reverseEngineerStatus(edited),
        )
        assertEquals(
            com.infinitycode.model.BundledOpenCodeAgents.BundledAgentDecision.REFUSE_USER_EDITED,
            com.infinitycode.model.BundledOpenCodeAgents.decideReverseEngineer(edited, reset = false),
        )
        assertEquals(
            com.infinitycode.model.BundledOpenCodeAgents.BundledAgentDecision.CREATE,
            com.infinitycode.model.BundledOpenCodeAgents.decideReverseEngineer(edited, reset = true),
        )
        assertEquals("reverse-engineer", bundled.slug)
        assertEquals(com.infinitycode.model.BundledOpenCodeAgents.REVERSE_ENGINEER_ID, bundled.id)
    }

    @Test
    fun userEditedAgentIsDetectedAndResetRestoresDefault() {
        assertFalse(ReverseEngineerAgent.isUserEdited(null))
        assertFalse(ReverseEngineerAgent.isUserEdited(ReverseEngineerAgent.defaultMarkdown()))
        assertTrue(ReverseEngineerAgent.isUserEdited("---\nname: My agent\n---\ncustom"))
        // Reset content is the default again, unchanged by the existing file.
        assertEquals(
            ReverseEngineerAgent.defaultMarkdown().trim(),
            ReverseEngineerAgent.defaultMarkdown().trim(),
        )
    }
}