package com.iamahsana.ossstudio.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PcmLiveBlockFanoutTest {
    private class FakeSink(
        private val resultBytes: Int? = null,
        private val failure: RuntimeException? = null
    ) : PcmLiveBlockSink {
        var calls = 0
        var lastTimestamp = -1L

        override fun submitBlock(pcm: ByteArray, timestampMicros: Long): Int {
            calls++
            lastTimestamp = timestampMicros
            failure?.let { throw it }
            return resultBytes ?: pcm.size
        }
    }

    @Test
    fun oneFailedSinkDoesNotBlockSiblingAudio() {
        val failed = FakeSink(failure = IllegalStateException("encoder gone"))
        val healthy = FakeSink()
        val fanout = PcmLiveBlockFanout(mapOf("portrait" to failed, "landscape" to healthy))
        val pcm = ByteArray(960)

        assertEquals(pcm.size, fanout.submitBlock(pcm, 123_000L))
        assertEquals(1, failed.calls)
        assertEquals(1, healthy.calls)
        assertFalse(fanout.snapshots().first { it.id == "portrait" }.active)
        assertTrue(fanout.snapshots().first { it.id == "landscape" }.active)

        // The failed sink is isolated from subsequent blocks.
        assertEquals(pcm.size, fanout.submitBlock(pcm, 133_000L))
        assertEquals(1, failed.calls)
        assertEquals(2, healthy.calls)
        assertEquals(133_000L, healthy.lastTimestamp)
    }

    @Test
    fun partialWriteDisablesOnlyThatSink() {
        val partial = FakeSink(resultBytes = 100)
        val healthy = FakeSink()
        val fanout = PcmLiveBlockFanout(mapOf("portrait" to partial, "landscape" to healthy))

        assertEquals(960, fanout.submitBlock(ByteArray(960), 10L))
        assertEquals(1L, fanout.snapshots().first { it.id == "portrait" }.rejectedBlocks)
        assertTrue(fanout.snapshots().first { it.id == "landscape" }.active)
    }

    @Test
    fun noHealthySinkReportsNoAudioBlockAccepted() {
        val first = FakeSink(failure = IllegalStateException("first failed"))
        val second = FakeSink(failure = IllegalStateException("second failed"))
        val fanout = PcmLiveBlockFanout(mapOf("portrait" to first, "landscape" to second))

        assertEquals(0, fanout.submitBlock(ByteArray(960), 10L))
        assertTrue(fanout.snapshots().none { it.active })
    }
}
