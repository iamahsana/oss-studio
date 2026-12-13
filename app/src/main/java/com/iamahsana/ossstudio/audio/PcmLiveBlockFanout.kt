package com.iamahsana.ossstudio.audio

/**
 * Fans one already-mixed PCM block out to independent encoder audio inputs.
 *
 * Each destination is isolated: a partial write or exception disables only
 * that sink. The mixer continues as long as at least one destination accepts
 * the complete block, so one orientation's audio failure cannot stop its sibling.
 */
class PcmLiveBlockFanout(
    sinks: Map<String, PcmLiveBlockSink>,
    private val onSinkFailed: ((sinkId: String, detail: String) -> Unit)? = null
) : PcmLiveBlockSink {
    data class SinkSnapshot(
        val id: String,
        val active: Boolean,
        val rejectedBlocks: Long,
        val lastError: String? = null
    )

    private data class Entry(
        val id: String,
        val sink: PcmLiveBlockSink,
        var active: Boolean = true,
        var rejectedBlocks: Long = 0L,
        var lastError: String? = null
    )

    private val entries = sinks.map { (id, sink) ->
        require(id.isNotBlank()) { "Audio fanout sink ID cannot be blank" }
        Entry(id, sink)
    }

    init {
        require(entries.size >= 2) { "Dual LIVE audio fanout requires at least two sinks" }
        require(entries.map { it.id }.distinct().size == entries.size) {
            "Audio fanout sink IDs must be unique"
        }
    }

    override fun submitBlock(pcm: ByteArray, timestampMicros: Long): Int {
        var atLeastOneCompleteWrite = false
        entries.forEach { entry ->
            val active = synchronized(entry) { entry.active }
            if (!active) return@forEach

            val result = runCatching { entry.sink.submitBlock(pcm, timestampMicros) }
            val accepted = result.getOrDefault(0)
            if (result.isSuccess && accepted == pcm.size) {
                atLeastOneCompleteWrite = true
            } else {
                val detail = result.exceptionOrNull()?.message
                    ?: "Partial PCM write: $accepted/${pcm.size} bytes"
                synchronized(entry) {
                    entry.active = false
                    entry.rejectedBlocks++
                    entry.lastError = detail
                }
                runCatching { onSinkFailed?.invoke(entry.id, detail) }
            }
        }
        return if (atLeastOneCompleteWrite) pcm.size else 0
    }

    fun snapshots(): List<SinkSnapshot> = entries.map { entry ->
        synchronized(entry) {
            SinkSnapshot(entry.id, entry.active, entry.rejectedBlocks, entry.lastError)
        }
    }
}
