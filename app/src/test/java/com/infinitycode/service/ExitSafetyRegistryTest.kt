package com.infinitycode.service

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExitSafetyRegistryTest {

    @After
    fun tearDown() {
        ExitSafetyRegistry.resetForTesting()
    }

    @Test
    fun noActiveWork_exitsWithoutConfirmation() {
        ExitSafetyRegistry.resetForTesting()
        assertFalse(ExitSafetyRegistry.hasRiskyWork())
        assertTrue(ExitSafetyRegistry.riskReasons().isEmpty())
    }

    @Test
    fun unsavedEditorBuffers_areReportedBeforeExit() {
        ExitSafetyRegistry.setUnsavedEditorTabs(2)
        assertTrue(ExitSafetyRegistry.hasRiskyWork())
        assertEquals(
            listOf("You have 2 unsaved editor files. Those changes will be lost."),
            ExitSafetyRegistry.riskReasons(),
        )
    }

    @Test
    fun streamingChatAndInstall_areReportedTogether() {
        ExitSafetyRegistry.setActiveChatStreams(1)
        ExitSafetyRegistry.setInstallOrMaintenanceInProgress(true)
        val reasons = ExitSafetyRegistry.riskReasons()
        assertEquals(2, reasons.size)
        assertTrue(reasons[0].contains("streaming"))
        assertTrue(reasons[1].contains("install"))
    }

    @Test
    fun clearingWork_removesRisk() {
        ExitSafetyRegistry.setUnsavedEditorTabs(1)
        ExitSafetyRegistry.setActiveChatStreams(1)
        ExitSafetyRegistry.setInstallOrMaintenanceInProgress(true)
        ExitSafetyRegistry.setUnsavedEditorTabs(0)
        ExitSafetyRegistry.setActiveChatStreams(0)
        ExitSafetyRegistry.setInstallOrMaintenanceInProgress(false)
        assertFalse(ExitSafetyRegistry.hasRiskyWork())
    }
}