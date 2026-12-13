package com.iamahsana.ossstudio.scene.source.screen

import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.Looper
import android.view.Surface
import com.pedro.encoder.input.gl.render.filters.`object`.SurfaceFilterRender
import com.pedro.library.view.GlStreamInterface
import java.util.UUID

/**
 * Consumer-only Share Screen layer for one RootEncoder GL chain.
 *
 * Unlike [ShareScreenLayerController], this class never owns MediaProjection
 * and never creates a VirtualDisplay. Its Surface is intended to be attached
 * as one consumer to [MediaProjectionGpuFanOut]. A separate instance is
 * required for each orientation/GL chain.
 *
 * The GL filter owns the returned Surface and its backing SurfaceTexture.
 * Call [detach] before releasing the corresponding RootEncoder GL chain.
 * All public lifecycle methods and listener callbacks run on the main thread.
 */
class ShareScreenOutputLayerController(
    private val outputId: String,
    private val glInterface: GlStreamInterface,
    private val listener: Listener
) {
    interface Listener {
        fun onSurfaceReady(outputId: String, surface: Surface)
        fun onAttachFailed(outputId: String, reason: String)
    }

    enum class State {
        IDLE,
        WAITING_FOR_GL,
        WAITING_FOR_SURFACE,
        READY,
        STOPPED,
        FAILED
    }

    @Volatile
    var state: State = State.IDLE
        private set

    private val mainHandler = Handler(Looper.getMainLooper())
    private var filter: SurfaceFilterRender? = null
    private var outputSurface: Surface? = null
    private var pendingCheck: Runnable? = null
    private var waitAttempts = 0
    private var operationId = UUID.randomUUID().toString()

    fun attach() {
        checkMainThread()
        require(outputId.isNotBlank()) { "Output ID must not be blank" }
        check(state != State.WAITING_FOR_GL && state != State.WAITING_FOR_SURFACE &&
            state != State.READY) { "Output layer is already attached" }
        check(filter == null && outputSurface == null) {
            "Previous output-layer resources still require cleanup"
        }

        operationId = UUID.randomUUID().toString()
        waitAttempts = 0
        state = State.WAITING_FOR_GL

        val checkGl = object : Runnable {
            override fun run() {
                if (state != State.WAITING_FOR_GL) return
                if (!glInterface.isRunning()) {
                    waitAttempts++
                    if (waitAttempts >= MAX_GL_WAIT_ATTEMPTS) {
                        fail("RootEncoder GL output did not become ready within five seconds")
                        return
                    }
                    mainHandler.postDelayed(this, GL_RETRY_INTERVAL_MS)
                    return
                }
                installFilter()
            }
        }
        pendingCheck = checkGl
        checkGl.run()
    }

    private fun installFilter() {
        checkMainThread()
        if (state != State.WAITING_FOR_GL) return
        pendingCheck = null
        state = State.WAITING_FOR_SURFACE

        val candidateRef = arrayOfNulls<SurfaceFilterRender>(1)
        val candidate = SurfaceFilterRender { _: SurfaceTexture ->
            checkMainThread()
            val activeFilter = candidateRef[0] ?: return@SurfaceFilterRender
            if (state != State.WAITING_FOR_SURFACE || filter !== activeFilter) return@SurfaceFilterRender
            val surface = activeFilter.surface
            if (surface == null || !surface.isValid) {
                fail("RootEncoder did not initialize a valid output Surface")
                return@SurfaceFilterRender
            }
            outputSurface = surface
            state = State.READY
            listener.onSurfaceReady(outputId, surface)
        }
        candidateRef[0] = candidate
        filter = candidate
        try {
            glInterface.addFilter(candidate)
        } catch (error: Exception) {
            fail(error.message ?: "Unable to attach Share Screen output filter")
            return
        }
    }

    /**
     * Returns the filter-owned Surface after GL initialization.
     * The caller must not release it; detach the controller instead.
     */
    fun surfaceOrNull(): Surface? {
        checkMainThread()
        return outputSurface?.takeIf { it.isValid }
    }

    fun detach() {
        checkMainThread()
        pendingCheck?.let(mainHandler::removeCallbacks)
        pendingCheck = null

        val oldFilter = filter
        if (oldFilter != null) {
            try {
                glInterface.removeFilter(oldFilter)
                if (filter === oldFilter) filter = null
            } catch (error: Exception) {
                state = State.FAILED
                throw IllegalStateException(
                    "Share Screen output filter removal failed; cleanup can be retried",
                    error
                )
            }
        }
        outputSurface = null
        state = State.STOPPED
    }

    private fun fail(reason: String) {
        checkMainThread()
        pendingCheck?.let(mainHandler::removeCallbacks)
        pendingCheck = null
        state = State.FAILED
        runCatching { detachFilterAfterFailure() }
        listener.onAttachFailed(outputId, reason)
    }

    private fun detachFilterAfterFailure() {
        val oldFilter = filter ?: return
        glInterface.removeFilter(oldFilter)
        if (filter === oldFilter) filter = null
        outputSurface = null
    }

    private fun checkMainThread() {
        check(Looper.myLooper() == Looper.getMainLooper()) {
            "ShareScreenOutputLayerController must be used from the main thread"
        }
    }

    companion object {
        private const val GL_RETRY_INTERVAL_MS = 50L
        private const val MAX_GL_WAIT_ATTEMPTS = 100
    }
}
