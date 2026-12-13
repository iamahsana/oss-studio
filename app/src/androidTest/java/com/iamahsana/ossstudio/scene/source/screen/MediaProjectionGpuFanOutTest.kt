package com.iamahsana.ossstudio.scene.source.screen

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.Looper
import android.view.Surface
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MediaProjectionGpuFanOutTest {
    @Test
    fun oneProducerSurfaceDeliversFramesToBothConsumerSurfaces() {
        val portraitTexture = SurfaceTexture(0).apply { setDefaultBufferSize(720, 1280) }
        val landscapeTexture = SurfaceTexture(0).apply { setDefaultBufferSize(1280, 720) }
        val portraitSurface = Surface(portraitTexture)
        val landscapeSurface = Surface(landscapeTexture)
        val ready = CountDownLatch(1)
        val delivered = CountDownLatch(3)
        val portraitFrames = AtomicInteger()
        val landscapeFrames = AtomicInteger()
        val frameHandler = Handler(Looper.getMainLooper())

        portraitTexture.setOnFrameAvailableListener({ portraitFrames.incrementAndGet() }, frameHandler)
        landscapeTexture.setOnFrameAvailableListener({ landscapeFrames.incrementAndGet() }, frameHandler)

        val fanOut = MediaProjectionGpuFanOut(
            outputSurfaces = mapOf(
                "portrait" to portraitSurface,
                "landscape" to landscapeSurface
            ),
            captureWidth = 720,
            captureHeight = 1280,
            listener = object : MediaProjectionGpuFanOut.Listener {
                override fun onReady(inputSurface: Surface) {
                    ready.countDown()
                }

                override fun onFrameDelivered(timestampNs: Long, deliveredOutputs: Set<String>) {
                    if (timestampNs > 0L &&
                        deliveredOutputs.containsAll(setOf("portrait", "landscape"))) {
                        delivered.countDown()
                    }
                }

                override fun onOutputFailed(outputId: String, reason: String) = Unit

                override fun onCaptureFailed(reason: String) {
                    // The latches time out and fail the test with a useful assertion.
                }
            }
        )

        try {
            fanOut.start()
            assertTrue("Fan-out EGL initialization timed out", ready.await(10, TimeUnit.SECONDS))
            val input = fanOut.inputSurface
            repeat(5) { index ->
                val canvas: Canvas = input.lockCanvas(null)
                try {
                    canvas.drawColor(if (index % 2 == 0) Color.RED else Color.BLUE)
                } finally {
                    input.unlockCanvasAndPost(canvas)
                }
                Thread.sleep(40)
            }

            assertTrue("Frames were not delivered to both EGL outputs", delivered.await(10, TimeUnit.SECONDS))
            assertTrue("Portrait consumer did not receive a buffer", portraitFrames.get() > 0)
            assertTrue("Landscape consumer did not receive a buffer", landscapeFrames.get() > 0)
        } finally {
            fanOut.stop()
            portraitSurface.release()
            landscapeSurface.release()
            portraitTexture.release()
            landscapeTexture.release()
        }
    }
}
