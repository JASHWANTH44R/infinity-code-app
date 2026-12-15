package com.infinitycode.viewmodel

import com.infinitycode.engine.OpenCodePermissionRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenCodeSessionRulesTest {

    private fun actions(mode: ChatPermissionPolicy, plan: Boolean): Map<String, String> =
        OpenCodeSessionRules.rulesFor(mode, plan).orEmpty().associate { it.action to it.effect }

    @Test
    fun askFirstForBuildAsksForShellEditAndWeb() {
        val rules = actions(ChatPermissionPolicy.APPROVE_FOR_ME, plan = false)

        assertEquals("ask", rules["shell"])
        assertEquals("ask", rules["edit"])
        assertEquals("ask", rules["webfetch"])
        assertEquals("ask", rules["websearch"])
        assertEquals("ask", rules["external_directory"])
    }

    @Test
    fun askFirstForPlanNeverAsksToEdit() {
        val rules = actions(ChatPermissionPolicy.APPROVE_FOR_ME, plan = true)

        assertFalse(rules.containsKey("edit"))
        assertEquals("ask", rules["shell"])
    }

    @Test
    fun allowAllAllowsEverythingForBuild() {
        val list = OpenCodeSessionRules.rulesFor(ChatPermissionPolicy.AUTO_APPROVE, plan = false)!!
        val all = list.first { it.action == "*" }

        assertEquals(OpenCodePermissionRule("*", "*", "allow"), all)
        assertTrue(list.none { it.action == "edit" })
    }

    @Test
    fun allowAllKeepsPlanEditingDenied() {
        val rules = actions(ChatPermissionPolicy.AUTO_APPROVE, plan = true)

        assertEquals("allow", rules["*"])
        assertEquals("deny", rules["edit"])
    }

    @Test
    fun readOnlyDeniesEditAndShellForBothAgents() {
        listOf(false, true).forEach { plan ->
            val rules = actions(ChatPermissionPolicy.READ_ONLY, plan)
            assertEquals("deny", rules["edit"])
            assertEquals("deny", rules["shell"])
        }
    }

    @Test
    fun openCodeRulesSendsNothing() {
        assertNull(OpenCodeSessionRules.rulesFor(ChatPermissionPolicy.OPENCODE_RULES, plan = false))
        assertNull(OpenCodeSessionRules.rulesFor(ChatPermissionPolicy.OPENCODE_RULES, plan = true))
    }

    @Test
    fun agentOverloadMapsPlanToPlanRules() {
        assertEquals(
            OpenCodeSessionRules.rulesFor(ChatPermissionPolicy.APPROVE_FOR_ME, plan = true),
            OpenCodeSessionRules.rulesFor(ChatPermissionPolicy.APPROVE_FOR_ME, ChatAgentMode.PLAN),
        )
    }

    @Test
    fun choosingTheAlreadySelectedModeIsANoOp() {
        assertFalse(
            OpenCodeSessionRules.shouldSendChange(
                ChatPermissionPolicy.APPROVE_FOR_ME,
                ChatPermissionPolicy.APPROVE_FOR_ME,
            ),
        )
        assertTrue(
            OpenCodeSessionRules.shouldSendChange(
                ChatPermissionPolicy.APPROVE_FOR_ME,
                ChatPermissionPolicy.AUTO_APPROVE,
            ),
        )
    }
}