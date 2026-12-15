package com.infinitycode.rea

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaOrchestratorTest {

    private class FakePort(
        var installed: MutableSet<String> = mutableSetOf(),
        var freeBytes: Long = Long.MAX_VALUE,
        var resultFor: (ReaComponent) -> ReaStepResult = { ReaStepResult.Success },
    ) : ReaInstallPort {
        val attempted = mutableListOf<String>()
        override fun installedComponents() = installed
        override fun freeSpaceBytes(distro: ReaDistro) = freeBytes
        override fun install(component: ReaComponent, distro: ReaDistro, log: (String) -> Unit): ReaStepResult {
            attempted += component.id
            val result = resultFor(component)
            if (result is ReaStepResult.Success) installed += component.id
            return result
        }
    }

    private class CountingLock : ReaWakeLock {
        var acquired = 0
        var released = 0
        override fun acquire() { acquired++ }
        override fun release() { released++ }
    }

    @Test
    fun installSuccessHoldsAndReleasesWakeLock() {
        val port = FakePort()
        val lock = CountingLock()
        val result = ReaOrchestrator.run(setOf("rea"), ReaDistro.UBUNTU, port, lock)
        assertTrue(result.ok)
        assertEquals(listOf("base", "base-tools", "node", "rea"), port.attempted)
        assertEquals(1, lock.acquired)
        assertEquals(1, lock.released)
    }

    @Test
    fun failureStopsAndReleasesWakeLock() {
        val port = FakePort(resultFor = { if (it.id == "node") ReaStepResult.Failure("boom") else ReaStepResult.Success })
        val lock = CountingLock()
        val result = ReaOrchestrator.run(setOf("rea"), ReaDistro.UBUNTU, port, lock)
        assertFalse(result.ok)
        assertEquals(listOf("base", "base-tools", "node"), port.attempted)
        assertTrue(result.message.contains("boom"))
        assertEquals(1, lock.released)
    }

    @Test
    fun cancelStopsBeforeNextStepAndReleasesWakeLock() {
        val port = FakePort()
        val lock = CountingLock()
        val result = ReaOrchestrator.run(
            setOf("rea"), ReaDistro.UBUNTU, port, lock,
            isCanceled = { true },
        )
        assertFalse(result.ok)
        assertTrue(result.canceled)
        assertTrue(port.attempted.isEmpty())
        assertEquals(1, lock.released)
    }

    @Test
    fun hashMismatchReportsAndStops() {
        val port = FakePort(resultFor = { if (it.id == "node") ReaStepResult.HashMismatch else ReaStepResult.Success })
        val result = ReaOrchestrator.run(setOf("rea"), ReaDistro.UBUNTU, port, CountingLock())
        assertFalse(result.ok)
        assertTrue(result.message.contains("SHA-256 mismatch"))
        assertEquals("node", result.failedComponent)
    }

    @Test
    fun refusesWhenFreeSpaceIsTooSmallWithoutAcquiringTheLock() {
        val port = FakePort(freeBytes = 1_000L)
        val lock = CountingLock()
        val result = ReaOrchestrator.run(setOf("rea"), ReaDistro.UBUNTU, port, lock)
        assertFalse(result.ok)
        assertTrue(result.message.contains("Not enough free space"))
        assertEquals(0, lock.acquired)
        assertTrue(port.attempted.isEmpty())
    }

    @Test
    fun craftOnAlpineIsRefusedBeforeStarting() {
        val result = ReaOrchestrator.run(setOf("craft"), ReaDistro.ALPINE, FakePort(), CountingLock())
        assertFalse(result.ok)
        assertTrue(result.message.contains("Not available"))
    }

    @Test
    fun alreadyInstalledEverythingIsANoop() {
        val port = FakePort(installed = mutableSetOf("base", "base-tools", "node", "rea"))
        val result = ReaOrchestrator.run(setOf("rea"), ReaDistro.UBUNTU, port, CountingLock())
        assertTrue(result.ok)
        assertTrue(port.attempted.isEmpty())
    }

    @Test
    fun uninstallPlanReportsWhatIsRemovedAndFreed() {
        val installed = setOf("base", "base-tools", "node", "rea")
        val plan = ReaOrchestrator.uninstallPlan(setOf("rea", "node"), installed)
        assertEquals(setOf("node", "rea"), plan.componentIds.toSet())
        val expected = (ReaCatalog.byId("node")!!.sizeBytes + ReaCatalog.byId("rea")!!.sizeBytes)
        assertEquals(expected, plan.freedBytes)
        assertTrue(plan.summary.contains("Frees about"))
    }
}