package com.infinitycode.viewmodel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenCodeHubLogicTest {

    private fun rows(inputs: OpenCodeHubInputs) = OpenCodeHubLogic.rows(inputs)

    @Test
    fun cliRowShowsInstalledVersion() {
        val cli = rows(OpenCodeHubInputs(cliInstalled = true, cliVersion = "2.4.5"))
            .first { it.row == HubRow.CLI }

        assertEquals(HubValue.CliVersion("2.4.5", installed = true), cli.value)
        assertTrue(cli.enabled)
    }

    @Test
    fun cliRowShowsNotInstalled() {
        val cli = rows(OpenCodeHubInputs(cliInstalled = false, cliVersion = ""))
            .first { it.row == HubRow.CLI }

        assertEquals(HubValue.CliVersion("", installed = false), cli.value)
    }

    @Test
    fun permissionRowReflectsTheChatMode() {
        val permissions = rows(OpenCodeHubInputs(permissionMode = ChatPermissionPolicy.READ_ONLY))
            .first { it.row == HubRow.PERMISSIONS }

        assertEquals(HubValue.Mode(ChatPermissionPolicy.READ_ONLY), permissions.value)
    }

    @Test
    fun countsShowLoadingWhileNull() {
        val list = rows(
            OpenCodeHubInputs(modelCount = null, pluginCount = null, providerCount = null, mcpServerCount = null, skillsCount = null),
        )

        assertEquals(HubValue.Loading, list.first { it.row == HubRow.MODELS }.value)
        assertEquals(HubValue.Loading, list.first { it.row == HubRow.PLUGINS }.value)
        assertEquals(HubValue.Loading, list.first { it.row == HubRow.PROVIDERS }.value)
        assertEquals(HubValue.Loading, list.first { it.row == HubRow.MCP }.value)
    }

    @Test
    fun countsShowValuesWhenLoaded() {
        val list = rows(OpenCodeHubInputs(modelCount = 12, pluginCount = 3, providerCount = 0, mcpServerCount = 10, skillsCount = 2))

        assertEquals(HubValue.Count(CountKey.MODELS, 12), list.first { it.row == HubRow.MODELS }.value)
        assertEquals(HubValue.Count(CountKey.PLUGINS, 3), list.first { it.row == HubRow.PLUGINS }.value)
        assertEquals(HubValue.Count(CountKey.PROVIDERS, 0), list.first { it.row == HubRow.PROVIDERS }.value)
        assertEquals(HubValue.Count(CountKey.MCP_SERVERS, 10), list.first { it.row == HubRow.MCP }.value)
        assertEquals(HubValue.Count(CountKey.SKILLS, 2), list.first { it.row == HubRow.SKILLS }.value)
    }

    @Test
    fun skillsRowIsComingSoonAndDisabledWithoutACount() {
        val skills = rows(OpenCodeHubInputs(skillsCount = null)).first { it.row == HubRow.SKILLS }

        assertEquals(HubValue.ComingSoon, skills.value)
        assertFalse(skills.enabled)
    }

    @Test
    fun missingRootfsNeverCrashesAndStillListsRows() {
        val list = rows(OpenCodeHubInputs(linuxInstalled = false))

        assertEquals(7, list.size)
    }
}