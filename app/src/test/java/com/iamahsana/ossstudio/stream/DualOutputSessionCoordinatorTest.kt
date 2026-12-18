package com.iamahsana.ossstudio.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DualOutputSessionCoordinatorTest {
    private class FakePipeline(
        private val prepareResult: Boolean = true,
        private val startResult: Boolean = true,
        private val throwOnStart: Boolean = false,
        var throwOnStop: Boolean = false,
        var throwOnRelease: Boolean = false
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
            if (throwOnStop) error("simulated stop failure")
        }

        override fun release() {
            releaseCalls++
            if (throwOnRelease) error("simulated release failure")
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
    fun stopFailureRetainsOnlyThatOutputsResourcesForRetry() {
        val portrait = FakePipeline(throwOnStop = true)
        val landscape = FakePipeline()
        val coordinator = DualOutputSessionCoordinator(portrait, landscape)
        coordinator.prepare()
        coordinator.start()

        val firstStop = coordinator.stop()
        assertEquals(DualOutputSessionCoordinator.State.FAILED, firstStop[0].state)
        assertEquals(DualOutputSessionCoordinator.State.STOPPED, firstStop[1].state)
        assertEquals(0, portrait.releaseCalls)
        assertEquals(1, landscape.releaseCalls)

        portrait.throwOnStop = false
        val retry = coordinator.stop()
        assertEquals(DualOutputSessionCoordinator.State.STOPPED, retry[0].state)
        assertEquals(2, portrait.stopCalls)
        assertEquals(1, portrait.releaseCalls)
        assertEquals(1, landscape.stopCalls)
    }

    @Test
    fun releaseFailureRetainsResourcesAndCanBeRetried() {
        val portrait = FakePipeline(throwOnRelease = true)
        val landscape = FakePipeline()
        val coordinator = DualOutputSessionCoordinator(portrait, landscape)
        coordinator.prepare()
        coordinator.start()

        val firstStop = coordinator.stop()
        assertEquals(DualOutputSessionCoordinator.State.FAILED, firstStop[0].state)
        assertEquals(DualOutputSessionCoordinator.State.STOPPED, firstStop[1].state)
        assertEquals(1, portrait.stopCalls)
        assertEquals(1, portrait.releaseCalls)

        portrait.throwOnRelease = false
        val retry = coordinator.stop()
        assertEquals(DualOutputSessionCoordinator.State.STOPPED, retry[0].state)
        assertEquals(1, portrait.stopCalls)
        assertEquals(2, portrait.releaseCalls)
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
    @Test
    fun staleStartCallbackCannotResurrectStoppedOutput() {
        var pendingCallback: DualOutputSessionCoordinator.StartCallback? = null
        val portrait = object : DualOutputSessionCoordinator.OutputPipeline {
            override fun prepare() = true
            override fun start(callback: DualOutputSessionCoordinator.StartCallback) {
                pendingCallback = callback
            }
            override fun stop() = Unit
            override fun release() = Unit
        }
        val coordinator = DualOutputSessionCoordinator(portrait, FakePipeline())
        coordinator.prepare()
        coordinator.start()
        coordinator.stop()
        pendingCallback?.onResult(true, null)
        assertEquals(DualOutputSessionCoordinator.State.STOPPED, coordinator.snapshots()[0].state)
    }

    @Test
    fun concurrentPrepareCallsDoNotPrepareAnOutputTwice() {
        val enteredPrepare = java.util.concurrent.CountDownLatch(1)
        val allowPrepareToFinish = java.util.concurrent.CountDownLatch(1)
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val portrait = object : DualOutputSessionCoordinator.OutputPipeline {
            override fun prepare(): Boolean {
                calls.incrementAndGet()
                enteredPrepare.countDown()
                allowPrepareToFinish.await()
                return true
            }
            override fun start(callback: DualOutputSessionCoordinator.StartCallback) = Unit
            override fun stop() = Unit
            override fun release() = Unit
        }
        val coordinator = DualOutputSessionCoordinator(portrait, FakePipeline())
        val first = Thread { coordinator.prepare() }
        first.start()
        assertTrue(enteredPrepare.await(2, java.util.concurrent.TimeUnit.SECONDS))
        coordinator.prepare()
        allowPrepareToFinish.countDown()
        first.join(2_000)
        assertEquals(1, calls.get())
        assertEquals(DualOutputSessionCoordinator.State.PREPARED, coordinator.snapshots()[0].state)
    }

}
