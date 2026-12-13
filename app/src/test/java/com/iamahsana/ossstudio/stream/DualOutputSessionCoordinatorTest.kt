package com.iamahsana.ossstudio.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DualOutputSessionCoordinatorTest {
    private class FakePipeline(
        private val prepareResult: Boolean = true,
        private val startResult: Boolean = true,
        private val throwOnStart: Boolean = false
    ) : DualOutputSessionCoordinator.OutputPipeline {
        var prepareCalls = 0
        var startCalls = 0
        var stopCalls = 0
        var releaseCalls = 0

        override fun prepare(): Boolean {
            prepareCalls++
            return prepareResult
        }

        override fun start(callback: DualOutputSessionCoordinator.StartCallback) {
            startCalls++
            if (throwOnStart) error("simulated start failure")
            callback.onResult(startResult, if (startResult) null else "simulated connection failure")
        }

        override fun stop() {
            stopCalls++
        }

        override fun release() {
            releaseCalls++
        }
    }

    @Test
    fun onePreparationFailureDoesNotPreventOtherOrientation() {
        val portrait = FakePipeline(prepareResult = false)
        val landscape = FakePipeline()
        val coordinator = DualOutputSessionCoordinator(portrait, landscape)

        val prepared = coordinator.prepare()
        assertEquals(DualOutputSessionCoordinator.State.FAILED, prepared[0].state)
        assertEquals(DualOutputSessionCoordinator.State.PREPARED, prepared[1].state)

        val started = coordinator.start()
        assertEquals(0, portrait.startCalls)
        assertEquals(1, landscape.startCalls)
        assertEquals(DualOutputSessionCoordinator.State.RUNNING, started[1].state)
    }


    @Test
    fun preparationFailureStillGetsCleanupForPartiallyAllocatedResources() {
        val portrait = FakePipeline(prepareResult = false)
        val landscape = FakePipeline()
        val coordinator = DualOutputSessionCoordinator(portrait, landscape)

        coordinator.prepare()
        val stopped = coordinator.stop()

        assertEquals(DualOutputSessionCoordinator.State.STOPPED, stopped[0].state)
        assertEquals(1, portrait.stopCalls)
        assertEquals(1, portrait.releaseCalls)
        assertEquals(1, landscape.stopCalls)
        assertEquals(1, landscape.releaseCalls)
    }

    @Test
    fun connectionFailureInOneOutputDoesNotStopItsSibling() {
        val portrait = FakePipeline(startResult = false)
        val landscape = FakePipeline()
        val coordinator = DualOutputSessionCoordinator(portrait, landscape)

        coordinator.prepare()
        val started = coordinator.start()

        assertEquals(DualOutputSessionCoordinator.State.FAILED, started[0].state)
        assertEquals(DualOutputSessionCoordinator.State.RUNNING, started[1].state)
        assertEquals(0, landscape.stopCalls)
    }

    @Test
    fun failedStartStillGetsItsOwnTeardownAndRelease() {
        val portrait = FakePipeline(throwOnStart = true)
        val landscape = FakePipeline()
        val coordinator = DualOutputSessionCoordinator(portrait, landscape)

        coordinator.prepare()
        coordinator.start()
        val stopped = coordinator.stop()

        assertEquals(DualOutputSessionCoordinator.State.STOPPED, stopped[0].state)
        assertEquals(DualOutputSessionCoordinator.State.STOPPED, stopped[1].state)
        assertEquals(1, portrait.stopCalls)
        assertEquals(1, portrait.releaseCalls)
        assertEquals(1, landscape.stopCalls)
        assertEquals(1, landscape.releaseCalls)
    }

    @Test
    fun outputStateChangesAreReportedIndependently() {
        val snapshots = mutableListOf<DualOutputSessionCoordinator.OutputSnapshot>()
        val coordinator = DualOutputSessionCoordinator(
            FakePipeline(),
            FakePipeline(),
            object : DualOutputSessionCoordinator.Listener {
                override fun onOutputChanged(snapshot: DualOutputSessionCoordinator.OutputSnapshot) {
                    snapshots += snapshot
                }
            }
        )

        coordinator.prepare()
        coordinator.start()

        assertTrue(snapshots.any {
            it.orientation == DualOutputSessionCoordinator.Orientation.PORTRAIT &&
                it.state == DualOutputSessionCoordinator.State.RUNNING
        })
        assertTrue(snapshots.any {
            it.orientation == DualOutputSessionCoordinator.Orientation.LANDSCAPE &&
                it.state == DualOutputSessionCoordinator.State.RUNNING
        })
        assertFalse(snapshots.isEmpty())
    }
}
