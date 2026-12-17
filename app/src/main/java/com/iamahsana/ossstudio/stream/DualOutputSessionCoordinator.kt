package com.iamahsana.ossstudio.stream

/**
 * Coordinates two independent video-output pipelines.
 *
 * This class owns lifecycle policy only. Android adapters provide the actual
 * RootEncoder/GL/RTMP pipeline implementations and marshal callbacks onto the
 * thread required by those libraries.
 *
 * A failure in one orientation is recorded independently and never implicitly
 * stops the other orientation.
 */
class DualOutputSessionCoordinator(
    private val portrait: OutputPipeline,
    private val landscape: OutputPipeline,
    private val listener: Listener? = null
) {
    enum class Orientation { PORTRAIT, LANDSCAPE }
    enum class State { NEW, PREPARING, PREPARED, STARTING, RUNNING, FAILED, STOPPED }

    data class OutputSnapshot(
        val orientation: Orientation,
        val state: State,
        val detail: String? = null
    )

    interface OutputPipeline {
        /** Allocate this output's compositor, encoder and RTMP session. */
        fun prepare(): Boolean

        /** Start only this output. Connection is reported asynchronously. */
        fun start(callback: StartCallback)

        /** Stop network/codec work. Must be safe after partial startup. */
        fun stop()

        /** Release resources only after stop has completed successfully. */
        fun release()
    }

    fun interface StartCallback {
        fun onResult(connected: Boolean, detail: String?)
    }

    interface Listener {
        fun onOutputChanged(snapshot: OutputSnapshot)
    }

    private data class Entry(
        val orientation: Orientation,
        val pipeline: OutputPipeline,
        var state: State = State.NEW,
        var detail: String? = null,
        var resourcesAllocated: Boolean = false,
        var stopCompleted: Boolean = false
    )

    private val entries = listOf(
        Entry(Orientation.PORTRAIT, portrait),
        Entry(Orientation.LANDSCAPE, landscape)
    )

    @Synchronized
    fun snapshots(): List<OutputSnapshot> = entries.map(::snapshot)

    /**
     * Prepare both outputs independently. A failed preparation does not prevent
     * the other orientation from being prepared.
     */
    fun prepare(): List<OutputSnapshot> {
        for (entry in entries) {
            val shouldPrepare = synchronized(this) {
                if (entry.state == State.NEW) {
                    // Claim preparation before leaving the lock so concurrent
                    // prepare() calls cannot allocate the same pipeline twice.
                    entry.state = State.PREPARING
                    entry.resourcesAllocated = true
                    true
                } else false
            }
            if (!shouldPrepare) continue
            // prepare() may allocate a codec/GL/network resource before it
            // reports failure. Retain ownership before calling it so stop()
            // can always attempt teardown of a partially prepared pipeline.
            val result = runCatching { entry.pipeline.prepare() }
            val next = when {
                result.isSuccess && result.getOrDefault(false) -> State.PREPARED
                else -> State.FAILED
            }
            val detail = result.exceptionOrNull()?.message
                ?: if (next == State.FAILED) "Output preparation failed" else null
            update(entry, next, detail)
        }
        return snapshots()
    }

    /**
     * Start every successfully prepared output. Each callback updates only its
     * own orientation; a failed output does not cancel its sibling.
     */
    fun start(): List<OutputSnapshot> {
        for (entry in entries) {
            val shouldStart = synchronized(this) {
                if (entry.state == State.PREPARED) {
                    entry.state = State.STARTING
                    true
                } else false
            }
            if (!shouldStart) continue
            notifyChanged(entry)
            try {
                entry.pipeline.start { connected, detail ->
                    val callbackIsCurrent = synchronized(this) {
                        entry.state == State.STARTING
                    }
                    if (callbackIsCurrent) {
                        update(
                            entry,
                            if (connected) State.RUNNING else State.FAILED,
                            if (connected) null else detail ?: "Output connection failed"
                        )
                    }
                }
            } catch (error: Exception) {
                update(entry, State.FAILED, error.message ?: "Output start failed")
            }
        }
        return snapshots()
    }

    /**
     * Stop and release each output independently. A stop failure retains that
     * pipeline's resources for a safe retry and does not block its sibling.
     */
    fun stop(): List<OutputSnapshot> {
        for (entry in entries) {
            val shouldStop = synchronized(this) {
                entry.resourcesAllocated &&
                    entry.state != State.STOPPED && entry.state != State.PREPARING
            }
            if (!shouldStop) continue

            val needsStop = synchronized(this) { !entry.stopCompleted }
            if (needsStop) {
                val stopped = runCatching { entry.pipeline.stop() }
                if (stopped.isFailure) {
                    update(entry, State.FAILED, stopped.exceptionOrNull()?.message ?: "Output stop failed")
                    continue
                }
                synchronized(this) { entry.stopCompleted = true }
            }

            // If release fails, retain ownership but remember that stop already
            // succeeded. A retry must release without stopping twice.
            val released = runCatching { entry.pipeline.release() }
            if (released.isSuccess) {
                synchronized(this) {
                    entry.resourcesAllocated = false
                    entry.stopCompleted = false
                }
                update(entry, State.STOPPED, null)
            } else {
                update(entry, State.FAILED, released.exceptionOrNull()?.message ?: "Output release failed")
            }
        }
        return snapshots()
    }

    private fun snapshot(entry: Entry) =
        OutputSnapshot(entry.orientation, entry.state, entry.detail)

    private fun update(entry: Entry, state: State, detail: String?) {
        synchronized(this) {
            entry.state = state
            entry.detail = detail
        }
        notifyChanged(entry)
    }

    private fun notifyChanged(entry: Entry) {
        runCatching { listener?.onOutputChanged(snapshot(entry)) }
    }
}
