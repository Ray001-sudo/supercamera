package com.supercamera.engine.presentation

import android.content.Context
import android.graphics.ImageFormat
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface
import com.supercamera.engine.data.camera.Camera2Controller
import com.supercamera.engine.data.encoder.VideoRecorder
import com.supercamera.engine.data.gl.CameraRenderer
import com.supercamera.engine.domain.hal.CameraHal
import com.supercamera.engine.domain.model.CameraConfig
import com.supercamera.engine.domain.tracker.KalmanFilter2D
import com.supercamera.engine.domain.tracker.MotionTracker
import java.io.File

/**
 * Application-level coordinator. Owns the render thread, the Camera2 HAL, the
 * CPU tracker (fed by a small YUV analysis stream) and the recorder, and keeps
 * the data flowing between them:
 *
 *   Camera2 -> OES SurfaceTexture -> CameraRenderer -> display (+ encoder)
 *   Camera2 -> analysis ImageReader (Y plane) -> MotionTracker -> Kalman
 *                        -> renderer PTZ  +  Camera2 AF/AE metering
 *
 * Threading: renderer runs on its own thread; camera callbacks on a camera
 * thread; the analysis ImageReader delivers on a dedicated analysis thread where
 * the (sub-5ms) tracking runs synchronously before the Image is closed.
 */
class CapturePipeline(private val context: Context) {

    // Analysis (tracking) resolution: small, 16:9, cheap on the T606 CPU.
    private val analysisWidth = 480
    private val analysisHeight = 270

    private val camera = Camera2Controller(context)
    private val recorder = VideoRecorder(context)
    private val kalman = KalmanFilter2D()
    private val tracker = MotionTracker(analysisWidth, analysisHeight)

    private var renderer: CameraRenderer? = null
    private var imageReader: ImageReader? = null

    private var analysisThread: HandlerThread? = null
    private var analysisHandler: Handler? = null

    @Volatile private var pendingAcquireX = -1f
    @Volatile private var pendingAcquireY = -1f
    @Volatile private var trackingOn = false
    @Volatile private var config: CameraConfig? = null

    var onError: ((String) -> Unit)? = null
    var onRecordingStopped: ((File?) -> Unit)? = null

    // ------------------------------------------------------------- lifecycle -
    fun start(displaySurface: Surface, viewWidth: Int, viewHeight: Int) {
        val r = CameraRenderer(context.assets, CameraConfig.TARGET_WIDTH, CameraConfig.TARGET_HEIGHT)
        renderer = r
        r.start(displaySurface, viewWidth, viewHeight, object : CameraRenderer.Callback {
            override fun onInputSurfaceReady(surface: Surface) {
                onRenderReady(surface)
            }
        })
    }

    private fun onRenderReady(cameraInputSurface: Surface) {
        startAnalysisThread()
        val reader = ImageReader.newInstance(
            analysisWidth, analysisHeight, ImageFormat.YUV_420_888, 3
        )
        reader.setOnImageAvailableListener(analysisListener, analysisHandler)
        imageReader = reader
        tracker.start()

        camera.attachAnalysisSurface(reader.surface)
        camera.open(cameraInputSurface) { result ->
            when (result) {
                is CameraHal.OpenResult.Ready -> config = result.config
                is CameraHal.OpenResult.Failed -> onError?.invoke(result.reason)
            }
        }
    }

    private val analysisListener = ImageReader.OnImageAvailableListener { reader ->
        val image = reader.acquireLatestImage() ?: return@OnImageAvailableListener
        try {
            val plane = image.planes[0]           // Y plane
            val buffer = plane.buffer              // direct ByteBuffer over native mem
            val rowStride = plane.rowStride

            val ax = pendingAcquireX
            val ay = pendingAcquireY
            if (ax >= 0f && ay >= 0f) {
                tracker.acquireAt(buffer, rowStride, ax, ay)
                kalman.reset(ax, ay)
                pendingAcquireX = -1f
                pendingAcquireY = -1f
            } else if (trackingOn && tracker.isActive()) {
                val box = tracker.update(buffer, rowStride)
                if (box != null) {
                    kalman.step(box.cx, box.cy)
                    val fx = kalman.px()
                    val fy = kalman.py()
                    // Slight zoom-in gives room to pan for the virtual tripod.
                    renderer?.setPtzTarget(fx, fy, 0.80f)
                    // Keep the bokeh sharp region locked on the subject.
                    renderer?.setBokehSubject(fx, fy, box.width * 0.60f, box.height * 0.70f)
                    if (box.confidence > 0.4f) {
                        camera.updateMeteringTarget(box.copy(cx = fx, cy = fy))
                    }
                }
            }
        } finally {
            image.close()
        }
    }

    // ------------------------------------------------------------- controls --
    fun setDenoise(on: Boolean) { renderer?.denoiseEnabled = on }
    fun setLut(on: Boolean) { renderer?.lutEnabled = on }
    fun setGrain(on: Boolean) { renderer?.grainEnabled = on }

    /** Toggle background (bokeh) blur behind the tracked subject. */
    fun setBokeh(on: Boolean) { renderer?.bokehEnabled = on }

    fun setTracking(on: Boolean) {
        trackingOn = on
        renderer?.trackingEnabled = on
        if (on) tracker.start() else {
            tracker.stop()
            renderer?.setPtzTarget(0.5f, 0.5f, 1.0f)
        }
    }

    /** Tap-to-track: (nx,ny) normalized to the preview; latched next frame. */
    fun requestAcquire(nx: Float, ny: Float) {
        pendingAcquireX = nx.coerceIn(0f, 1f)
        pendingAcquireY = ny.coerceIn(0f, 1f)
        trackingOn = true
        renderer?.trackingEnabled = true
    }

    fun nudgeExposure(steps: Int) = camera.applyExposureCompensation(steps)

    // ------------------------------------------------------------- recording -
    fun startRecording(): Boolean {
        return try {
            val encSurface = recorder.prepare(preferHevc = true)
            renderer?.setEncoderSurface(encSurface)
            recorder.start()
            true
        } catch (e: Exception) {
            onError?.invoke("Recorder start failed: ${e.message}")
            false
        }
    }

    fun stopRecording() {
        renderer?.setEncoderSurface(null)
        val file = recorder.stop()
        onRecordingStopped?.invoke(file)
    }

    val isRecording: Boolean get() = recorder.isRecording

    fun stop() {
        if (recorder.isRecording) recorder.stop()
        recorder.release()
        camera.close()
        renderer?.stop()
        renderer = null
        imageReader?.close()
        imageReader = null
        tracker.release()
        stopAnalysisThread()
    }

    private fun startAnalysisThread() {
        if (analysisThread != null) return
        analysisThread = HandlerThread("SC-Analysis").also { it.start() }
        analysisHandler = Handler(analysisThread!!.looper)
    }

    private fun stopAnalysisThread() {
        analysisThread?.quitSafely()
        analysisThread = null
        analysisHandler = null
    }
}
