package com.iamahsana.ossstudio.scene.source.screen

import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.view.Surface
import java.util.UUID

/**
 * Owns exactly one VirtualDisplay for two independent GL output consumers.
 *
 * The supplied output Surfaces must belong to distinct RootEncoder
 * SurfaceFilterRender instances. The foreground service remains the normal
 * owner of MediaProjection; stopProjection is opt-in for an explicit user stop.
 *
 * Public lifecycle methods and listener callbacks are delivered on main.
 */
class MediaProjectionDualCaptureController(
    private val projection: MediaProjection,
    private val outputSurfaces: Map<String, Surface>,
    private val width: Int,
    private val height: Int,
    private val densityDpi: Int,
    private val listener: Listener
) {
    interface Listener {
        fun onCaptureStarted()
        fun onFrameDelivered(timestampNs: Long, outputs: Set<String>)
        fun onOutputFailed(outputId: String, reason: String)
        fun onCaptureFailed(reason: String)
        fun onCaptureStopped()
    }

    enum class State { NEW, STARTING, CAPTURING, STOPPING, STOPPED, FAILED }

    @Volatile
    var state: State = State.NEW
        private set

    private val mainHandler = Handler(Looper.getMainLooper())
    private val operationId = UUID.randomUUID().toString()
    private var fanOut: MediaProjectionGpuFanOut? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var stopProjectionRequested = false

    fun start() {
        checkMainThread()
        check(state == State.NEW) { "Dual capture can only be started once" }
        require(width > 0 && height > 0 && densityDpi > 0) {
            "Capture dimensions and density must be positive"
        }
        require(outputSurfaces.size == 2) { "Dual capture requires exactly two output surfaces" }
        require(outputSurfaces.keys.containsAll(setOf(PORTRAIT, LANDSCAPE))) {
            "Dual capture requires portrait and landscape output IDs"
        }
        require(outputSurfaces.values.all { it.isValid }) {
            "Both RootEncoder output surfaces must be valid"
        }

        state = State.STARTING
        val callback = object : MediaProjection.Callback() {
            override fun onCapturedContentResize(width: Int, height: Int) {
                if (state != State.CAPTURING || width <= 0 || height <= 0) return
                try {
                    virtualDisplay?.resize(width, height, densityDpi)
                        ?: error("VirtualDisplay is no longer available")
                    fanOut?.resizeInput(width, height)
                } catch (error: Exception) {
                    fail(error.message ?: "Unable to resize dual screen capture")
                }
            }

            override fun onStop() {
                if (state == State.STOPPED || state == State.STOPPING) return
                releaseResources(stopProjection = false, finalState = State.STOPPED)
                listener.onCaptureStopped()
            }
        }
        projectionCallback = callback
        try {
            projection.registerCallback(callback, mainHandler)
            val pipeline = MediaProjectionGpuFanOut(
                outputSurfaces = outputSurfaces,
                listener = object : MediaProjectionGpuFanOut.Listener {
                    override fun onReady(inputSurface: Surface) {
                        mainHandler.post {
                            if (state != State.STARTING) return@post
                            try {
                                virtualDisplay = projection.createVirtualDisplay(
                                    "OSS Dual Orientation Capture",
                                    width,
                                    height,
                                    densityDpi,
                                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                                    inputSurface,
                                    null,
                                    mainHandler
                                ) ?: error("Android did not create the shared VirtualDisplay")
                                state = State.CAPTURING
                                listener.onCaptureStarted()
                            } catch (error: Exception) {
                                fail(error.message ?: "Unable to start shared VirtualDisplay")
                            }
                        }
                    }

                    override fun onFrameDelivered(timestampNs: Long, deliveredOutputs: Set<String>) {
                        mainHandler.post {
                            if (state == State.CAPTURING) {
                                listener.onFrameDelivered(timestampNs, deliveredOutputs)
                            }
                        }
                    }

                    override fun onOutputFailed(outputId: String, reason: String) {
                        mainHandler.post {
                            if (state == State.CAPTURING || state == State.STARTING) {
                                listener.onOutputFailed(outputId, reason)
                            }
                        }
                    }

                    override fun onCaptureFailed(reason: String) {
                        mainHandler.post {
                            if (state == State.CAPTURING || state == State.STARTING) fail(reason)
                        }
                    }
                },
                captureWidth = width,
                captureHeight = height
            )
            fanOut = pipeline
            pipeline.start()
        } catch (error: Exception) {
            fail(error.message ?: "Unable to initialize dual screen capture")
        }
    }

    /** Stop the shared capture but leave the service-owned projection active. */
    fun stop() {
        checkMainThread()
        if (state == State.STOPPED || state == State.STOPPING) return
        releaseResources(
            stopProjection = stopProjectionRequested,
            finalState = State.STOPPED
        )
        listener.onCaptureStopped()
    }

    /** Explicitly end the underlying MediaProjection as well as both outputs. */
    fun stopProjection() {
        checkMainThread()
        stopProjectionRequested = true
        if (state == State.STOPPED || state == State.STOPPING) {
            runCatching { projection.stop() }
            return
        }
        releaseResources(stopProjection = true, finalState = State.STOPPED)
        listener.onCaptureStopped()
    }

    private fun fail(reason: String) {
        checkMainThread()
        if (state == State.FAILED || state == State.STOPPED) return
        releaseResources(stopProjection = false, finalState = State.FAILED)
        listener.onCaptureFailed(reason)
    }

    private fun releaseResources(stopProjection: Boolean, finalState: State) {
        checkMainThread()
        state = State.STOPPING
        fanOut?.stop()
        fanOut = null

        val display = virtualDisplay
        virtualDisplay = null
        runCatching { display?.release() }

        val callback = projectionCallback
        projectionCallback = null
        if (callback != null) {
            runCatching { projection.unregisterCallback(callback) }
        }
        if (stopProjection) runCatching { projection.stop() }
        state = finalState
    }

    private fun checkMainThread() {
        check(Looper.myLooper() == Looper.getMainLooper()) {
            "MediaProjectionDualCaptureController must be used from the main thread"
        }
    }

    companion object {
        const val PORTRAIT = "portrait"
        const val LANDSCAPE = "landscape"
    }
}
