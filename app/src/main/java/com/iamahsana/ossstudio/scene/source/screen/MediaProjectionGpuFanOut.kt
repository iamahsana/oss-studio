package com.iamahsana.ossstudio.scene.source.screen

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLExt
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Experimental GPU-only fan-out for one MediaProjection producer.
 *
 * The caller owns MediaProjection/VirtualDisplay and must create the VirtualDisplay
 * using [inputSurface] after [start] reports ready. Each output Surface is expected
 * to be the input Surface of a distinct RootEncoder SurfaceFilterRender.
 *
 * All EGL objects and SurfaceTexture operations are confined to one worker thread.
 * One EGL context is made current against each consumer EGLSurface in turn, avoiding
 * cross-context texture sharing and CPU bitmap readback.
 *
 * This is deliberately not wired into LIVE yet: device-level cadence, timestamp,
 * EGL config compatibility and teardown behavior must be verified first.
 */
class MediaProjectionGpuFanOut(
    private val outputSurfaces: Map<String, Surface>,
    private val listener: Listener,
    private val captureWidth: Int = 1280,
    private val captureHeight: Int = 720
) {
    interface Listener {
        fun onReady(inputSurface: Surface)
        fun onFrameDelivered(timestampNs: Long, deliveredOutputs: Set<String>)
        fun onOutputFailed(outputId: String, reason: String)
        fun onCaptureFailed(reason: String)
    }

    private data class Consumer(
        val id: String,
        val surface: Surface,
        var eglSurface: android.opengl.EGLSurface,
        val width: Int,
        val height: Int
    )

    private val stopped = AtomicBoolean(false)
    private val thread = HandlerThread("OSS-MediaProjection-GpuFanOut")
    private lateinit var handler: Handler
    @Volatile private var producerSurface: Surface? = null
    @Volatile private var producerTexture: SurfaceTexture? = null
    private var eglDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext = EGL14.EGL_NO_CONTEXT
    private var eglConfig: android.opengl.EGLConfig? = null
    private var textureId = 0
    private var program = 0
    private var positionAttribute = -1
    private var texCoordAttribute = -1
    private var textureMatrixUniform = -1
    private var textureUniform = -1
    private val quadBuffer = java.nio.ByteBuffer.allocateDirect(QUAD.size * 4)
        .order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(QUAD)
            position(0)
        }
    private var consumers = linkedMapOf<String, Consumer>()

    val inputSurface: Surface
        get() = checkNotNull(producerSurface) {
            "Fan-out must finish EGL initialization before creating the VirtualDisplay"
        }

    fun start() {
        require(outputSurfaces.size >= 2) { "Dual output requires at least two consumers" }
        require(captureWidth > 0 && captureHeight > 0) { "Capture dimensions must be positive" }
        require(outputSurfaces.keys.all { it.isNotBlank() }) { "Output IDs must not be blank" }
        require(outputSurfaces.values.all { it.isValid }) { "All output surfaces must be valid" }
        check(!thread.isAlive) { "Fan-out has already been started" }
        thread.start()
        handler = Handler(thread.looper)
        handler.post {
            try {
                initializeEgl()
                outputSurfaces.forEach { (id, surface) ->
                    runCatching { createConsumer(id, surface) }
                        .onFailure { notifyOutputFailure(id, it.message ?: "Unable to attach output surface") }
                }
                if (consumers.isEmpty()) error("No output surface could be attached")
                val firstConsumer = consumers.values.first()
                check(EGL14.eglMakeCurrent(
                    eglDisplay, firstConsumer.eglSurface, firstConsumer.eglSurface, eglContext
                )) { "Unable to activate the EGL context for texture initialization" }
                val texture = createExternalTexture()
                textureId = texture
                val surfaceTexture = SurfaceTexture(texture).apply {
                    setDefaultBufferSize(captureWidth, captureHeight)
                    setOnFrameAvailableListener({ source ->
                        if (!stopped.get()) renderFrame(source)
                    }, handler)
                }
                producerTexture = surfaceTexture
                val input = Surface(surfaceTexture)
                producerSurface = input
                listener.onReady(input)
            } catch (error: Exception) {
                listener.onCaptureFailed(error.message ?: "GPU fan-out initialization failed")
                releaseOnWorker()
                thread.quitSafely()
            }
        }
    }

    /**
     * Resize the single producer buffer. Call alongside VirtualDisplay.resize().
     * The operation is serialized with frame delivery on the EGL worker.
     */
    fun resizeInput(width: Int, height: Int) {
        require(width > 0 && height > 0) { "Capture dimensions must be positive" }
        if (!::handler.isInitialized || stopped.get()) return
        handler.post {
            if (stopped.get()) return@post
            producerTexture?.setDefaultBufferSize(width, height)
        }
    }

    /** Detach one output without stopping the sibling output. */
    fun detachOutput(outputId: String) {
        if (!::handler.isInitialized || stopped.get()) return
        handler.post {
            val consumer = consumers.remove(outputId) ?: return@post
            runCatching {
                EGL14.eglMakeCurrent(
                    eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT
                )
                EGL14.eglDestroySurface(eglDisplay, consumer.eglSurface)
            }
            if (consumers.isEmpty()) {
                listener.onCaptureFailed("All GPU fan-out output surfaces have been detached")
            }
        }
    }

    fun stop() {
        if (!stopped.compareAndSet(false, true)) return
        if (!::handler.isInitialized) {
            thread.quitSafely()
            return
        }
        handler.post {
            releaseOnWorker()
            thread.quitSafely()
        }
    }

    private fun initializeEgl() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(eglDisplay != EGL14.EGL_NO_DISPLAY) { "Unable to get EGL display" }
        val versions = IntArray(2)
        check(EGL14.eglInitialize(eglDisplay, versions, 0, versions, 1)) {
            "Unable to initialize EGL"
        }
        val attributes = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
        val count = IntArray(1)
        check(EGL14.eglChooseConfig(eglDisplay, attributes, 0, configs, 0, 1, count, 0) && count[0] > 0) {
            "No compatible EGL config for output surfaces"
        }
        eglConfig = configs[0]
        val contextAttributes = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(
            eglDisplay, checkNotNull(eglConfig), EGL14.EGL_NO_CONTEXT, contextAttributes, 0
        )
        check(eglContext != EGL14.EGL_NO_CONTEXT) { "Unable to create EGL context" }
    }

    private fun createConsumer(id: String, surface: Surface) {
        val window = EGL14.eglCreateWindowSurface(
            eglDisplay, checkNotNull(eglConfig), surface,
            intArrayOf(EGL14.EGL_NONE), 0
        )
        check(window != EGL14.EGL_NO_SURFACE) { "EGL rejected output surface $id" }
        val width = IntArray(1)
        val height = IntArray(1)
        check(EGL14.eglQuerySurface(eglDisplay, window, EGL14.EGL_WIDTH, width, 0) &&
            EGL14.eglQuerySurface(eglDisplay, window, EGL14.EGL_HEIGHT, height, 0) &&
            width[0] > 0 && height[0] > 0) {
            "Unable to query output surface dimensions for $id"
        }
        consumers[id] = Consumer(id, surface, window, width[0], height[0])
    }

    private fun createExternalTexture(): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        check(ids[0] != 0) { "Unable to allocate external OES texture" }
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, ids[0])
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        program = createProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        positionAttribute = GLES20.glGetAttribLocation(program, "aPosition")
        texCoordAttribute = GLES20.glGetAttribLocation(program, "aTexCoord")
        textureMatrixUniform = GLES20.glGetUniformLocation(program, "uTextureMatrix")
        textureUniform = GLES20.glGetUniformLocation(program, "uTexture")
        check(positionAttribute >= 0 && texCoordAttribute >= 0 &&
            textureMatrixUniform >= 0 && textureUniform >= 0) {
            "Unable to resolve GPU fan-out shader bindings"
        }
        checkGl("external texture setup")
        return ids[0]
    }

    private fun renderFrame(source: SurfaceTexture) {
        if (stopped.get() || consumers.isEmpty()) return
        try {
            source.updateTexImage()
            val timestamp = source.timestamp.coerceAtLeast(0L)
            val transform = FloatArray(16)
            source.getTransformMatrix(transform)
            val delivered = linkedSetOf<String>()
            consumers.toMap().forEach { (id, consumer) ->
                try {
                    check(EGL14.eglMakeCurrent(
                        eglDisplay, consumer.eglSurface, consumer.eglSurface, eglContext
                    )) { "Unable to activate EGL output $id" }
                    drawExternalTexture(transform, consumer.width, consumer.height)
                    check(EGLExt.eglPresentationTimeANDROID(eglDisplay, consumer.eglSurface, timestamp)) {
                        "Unable to set presentation timestamp for output $id"
                    }
                    check(EGL14.eglSwapBuffers(eglDisplay, consumer.eglSurface)) {
                        "Unable to submit frame to output $id"
                    }
                    delivered += id
                } catch (error: Exception) {
                    consumers.remove(id)
                    runCatching { EGL14.eglDestroySurface(eglDisplay, consumer.eglSurface) }
                    notifyOutputFailure(id, error.message ?: "Output frame delivery failed")
                }
            }
            if (delivered.isNotEmpty()) listener.onFrameDelivered(timestamp, delivered)
            if (consumers.isEmpty()) listener.onCaptureFailed("No output surface remains healthy")
        } catch (error: Exception) {
            listener.onCaptureFailed(error.message ?: "Unable to read captured frame")
        }
    }

    private fun drawExternalTexture(transform: FloatArray, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
        GLES20.glUseProgram(program)
        GLES20.glEnableVertexAttribArray(positionAttribute)
        quadBuffer.position(0)
        GLES20.glVertexAttribPointer(positionAttribute, 2, GLES20.GL_FLOAT, false, 16, quadBuffer)
        quadBuffer.position(2)
        GLES20.glEnableVertexAttribArray(texCoordAttribute)
        GLES20.glVertexAttribPointer(texCoordAttribute, 2, GLES20.GL_FLOAT, false, 16, quadBuffer)
        GLES20.glUniformMatrix4fv(textureMatrixUniform, 1, false, transform, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glUniform1i(textureUniform, 0)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(positionAttribute)
        GLES20.glDisableVertexAttribArray(texCoordAttribute)
        checkGl("frame draw")
    }

    private fun createProgram(vertexSource: String, fragmentSource: String): Int {
        fun compile(type: Int, source: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            check(status[0] == GLES20.GL_TRUE) {
                "GL shader compilation failed: ${GLES20.glGetShaderInfoLog(shader)}"
            }
            return shader
        }
        val vertex = compile(GLES20.GL_VERTEX_SHADER, vertexSource)
        val fragment = compile(GLES20.GL_FRAGMENT_SHADER, fragmentSource)
        val result = GLES20.glCreateProgram()
        GLES20.glAttachShader(result, vertex)
        GLES20.glAttachShader(result, fragment)
        GLES20.glLinkProgram(result)
        val status = IntArray(1)
        GLES20.glGetProgramiv(result, GLES20.GL_LINK_STATUS, status, 0)
        GLES20.glDeleteShader(vertex)
        GLES20.glDeleteShader(fragment)
        check(status[0] == GLES20.GL_TRUE) {
            "GL program link failed: ${GLES20.glGetProgramInfoLog(result)}"
        }
        return result
    }

    private fun checkGl(operation: String) {
        val error = GLES20.glGetError()
        check(error == GLES20.GL_NO_ERROR) { "OpenGL error 0x${error.toString(16)} during $operation" }
    }

    private fun notifyOutputFailure(id: String, reason: String) {
        listener.onOutputFailed(id, reason)
    }

    private fun releaseOnWorker() {
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            runCatching {
                EGL14.eglMakeCurrent(
                    eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT
                )
            }
        }
        consumers.values.forEach { runCatching { EGL14.eglDestroySurface(eglDisplay, it.eglSurface) } }
        consumers.clear()
        producerSurface?.let { runCatching { it.release() } }
        producerSurface = null
        producerTexture?.let { runCatching { it.setOnFrameAvailableListener(null); it.release() } }
        producerTexture = null
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            if (program != 0) runCatching { GLES20.glDeleteProgram(program) }
            if (textureId != 0) runCatching { GLES20.glDeleteTextures(1, intArrayOf(textureId), 0) }
            if (eglContext != EGL14.EGL_NO_CONTEXT) runCatching { EGL14.eglDestroyContext(eglDisplay, eglContext) }
            runCatching { EGL14.eglTerminate(eglDisplay) }
        }
        eglDisplay = EGL14.EGL_NO_DISPLAY
        eglContext = EGL14.EGL_NO_CONTEXT
        program = 0
        textureId = 0
        positionAttribute = -1
        texCoordAttribute = -1
        textureMatrixUniform = -1
        textureUniform = -1
    }

    companion object {
        private val QUAD = floatArrayOf(
            -1f, -1f, 0f, 0f,
            1f, -1f, 1f, 0f,
            -1f, 1f, 0f, 1f,
            1f, 1f, 1f, 1f
        )
        private const val VERTEX_SHADER = """
            attribute vec4 aPosition;
            attribute vec4 aTexCoord;
            uniform mat4 uTextureMatrix;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = aPosition;
                vTexCoord = (uTextureMatrix * aTexCoord).xy;
            }
        """
        private const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            uniform samplerExternalOES uTexture;
            void main() {
                gl_FragColor = texture2D(uTexture, vTexCoord);
            }
        """
    }
}
