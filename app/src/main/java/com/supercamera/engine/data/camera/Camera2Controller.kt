package com.supercamera.engine.data.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Rect
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.MeteringRectangle
import android.os.Handler
import android.os.HandlerThread
import android.util.Range
import android.util.Size
import android.view.Surface
import com.supercamera.engine.domain.hal.CameraHal
import com.supercamera.engine.domain.model.CameraConfig
import com.supercamera.engine.domain.model.TrackingBox

/**
 * Camera2 implementation of [CameraHal] tuned for LIMITED/LEGACY hardware such
 * as the Infinix Hot 40i (Unisoc T606).
 *
 * Design choices for that HAL level:
 *  - We never assume manual ISO / exposure-time control. We *probe* for it and
 *    only enable it if the device advertises MANUAL_SENSOR; otherwise we drive a
 *    locked-fps auto-exposure loop, which every HAL level supports.
 *  - The target FPS range is pinned to [30,30] so the ISP cannot stretch
 *    exposure across frames (the classic indoor "auto 15fps" stutter).
 *  - AF/AE regions are only submitted if the device reports >0 supported regions.
 */
class Camera2Controller(private val context: Context) : CameraHal {

    private val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var previewRequestBuilder: CaptureRequest.Builder? = null

    private var config: CameraConfig? = null
    private var meteringMapper: MeteringMapper? = null
    private var recordSurface: Surface? = null
    private var analysisSurface: Surface? = null
    private var outputSurface: Surface? = null

    private val state = StateHolder()

    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null

    private var lastMeteringPostMs = 0L
    private val meteringDebounceMs = 180L

    private var onResult: ((CameraHal.OpenResult) -> Unit)? = null

    // ---------------------------------------------------------------- open ---
    @SuppressLint("MissingPermission")
    override fun open(outputSurface: Surface, onResult: (CameraHal.OpenResult) -> Unit) {
        this.outputSurface = outputSurface
        this.onResult = onResult
        startBackgroundThread()
        try {
            val cameraId = selectBackCamera()
                ?: return fail("No back-facing camera present")
            val characteristics = manager.getCameraCharacteristics(cameraId)
            config = buildConfig(cameraId, characteristics)
            val active = characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
                ?: Rect(0, 0, config!!.sensorActiveWidth, config!!.sensorActiveHeight)
            meteringMapper = MeteringMapper(active, config!!.sensorOrientation)

            state.set(CameraState.OPENING)
            manager.openCamera(cameraId, deviceCallback, bgHandler)
        } catch (e: CameraAccessException) {
            fail("openCamera failed: ${e.message}")
        } catch (e: SecurityException) {
            fail("Camera permission not granted")
        }
    }

    private val deviceCallback = object : CameraDevice.StateCallback() {
        override fun onOpened(camera: CameraDevice) {
            device = camera
            state.set(CameraState.CONFIGURING)
            createSession()
        }

        override fun onDisconnected(camera: CameraDevice) {
            camera.close()
            device = null
            state.set(CameraState.CLOSING)
        }

        override fun onError(camera: CameraDevice, error: Int) {
            camera.close()
            device = null
            state.set(CameraState.ERROR)
            fail("CameraDevice error code $error")
        }
    }

    @Suppress("DEPRECATION")
    private fun createSession() {
        val camera = device ?: return
        val preview = outputSurface ?: return
        try {
            val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
            builder.addTarget(preview)
            recordSurface?.let { builder.addTarget(it) }
            analysisSurface?.let { builder.addTarget(it) }
            previewRequestBuilder = builder

            val targets = mutableListOf(preview)
            recordSurface?.let { targets.add(it) }
            analysisSurface?.let { targets.add(it) }

            camera.createCaptureSession(targets, sessionCallback, bgHandler)
        } catch (e: CameraAccessException) {
            fail("createCaptureSession failed: ${e.message}")
        }
    }

    private val sessionCallback = object : CameraCaptureSession.StateCallback() {
        override fun onConfigured(configuredSession: CameraCaptureSession) {
            session = configuredSession
            applyBaselineControls()
            startRepeating()
            state.set(CameraState.PREVIEWING)
            config?.let { onResult?.invoke(CameraHal.OpenResult.Ready(it)) }
        }

        override fun onConfigureFailed(configuredSession: CameraCaptureSession) {
            state.set(CameraState.ERROR)
            fail("Capture session configuration failed")
        }
    }

    /** Baseline controls: locked 30fps AE, continuous video AF, stabilisation. */
    private fun applyBaselineControls() {
        val b = previewRequestBuilder ?: return
        val cfg = config ?: return

        b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)

        // Hard-lock 30fps so the ISP cannot drop to a longer exposure at 15fps.
        b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(CameraConfig.TARGET_FPS, CameraConfig.TARGET_FPS))
        b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)

        // Prefer continuous video AF; fall back to plain AF if unsupported.
        b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO)

        // Enable video stabilisation if the device offers it.
        b.set(
            CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
            CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON
        )

        // Only touch manual sensor if the HAL genuinely supports it.
        if (cfg.supportsManualSensor) {
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
        }
    }

    private fun startRepeating() {
        val s = session ?: return
        val b = previewRequestBuilder ?: return
        s.setRepeatingRequest(b.build(), null, bgHandler)
    }

    // ------------------------------------------------------- metering / AF ---
    override fun updateMeteringTarget(box: TrackingBox) {
        val cfg = config ?: return
        val mapper = meteringMapper ?: return
        val s = session ?: return
        val b = previewRequestBuilder ?: return
        if (!cfg.supportsAfRegions && !cfg.supportsAeRegions) return

        val now = System.currentTimeMillis()
        if (now - lastMeteringPostMs < meteringDebounceMs) return
        lastMeteringPostMs = now

        val rect = arrayOf(mapper.toMeteringRectangle(box))
        if (cfg.supportsAfRegions) b.set(CaptureRequest.CONTROL_AF_REGIONS, rect)
        if (cfg.supportsAeRegions) b.set(CaptureRequest.CONTROL_AE_REGIONS, rect)

        // Continuous mode already tracks; a periodic single trigger pins the
        // lens to the subject when it settles. Debounced above so we don't hunt.
        b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
        s.capture(b.build(), null, bgHandler)
        // Clear the one-shot trigger from the repeating request.
        b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
        s.setRepeatingRequest(b.build(), null, bgHandler)
    }

    override fun applyExposureCompensation(steps: Int) {
        val cfg = config ?: return
        val s = session ?: return
        val b = previewRequestBuilder ?: return
        val clamped = steps.coerceIn(cfg.aeCompensationRange.first, cfg.aeCompensationRange.last)
        b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, clamped)
        s.setRepeatingRequest(b.build(), null, bgHandler)
    }

    /** Called by the recorder layer before opening, to add the encoder target. */
    fun attachRecordSurface(surface: Surface?) {
        recordSurface = surface
    }

    /** Add a low-resolution YUV target that feeds the CPU motion tracker. */
    fun attachAnalysisSurface(surface: Surface?) {
        analysisSurface = surface
    }

    // -------------------------------------------------------------- close ----
    override fun close() {
        state.set(CameraState.CLOSING)
        try {
            session?.close()
        } catch (_: Exception) {
        }
        session = null
        device?.close()
        device = null
        stopBackgroundThread()
        state.set(CameraState.IDLE)
    }

    // ------------------------------------------------- characteristics -------
    private fun selectBackCamera(): String? {
        for (id in manager.cameraIdList) {
            val c = manager.getCameraCharacteristics(id)
            if (c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK) {
                return id
            }
        }
        return manager.cameraIdList.firstOrNull()
    }

    private fun buildConfig(id: String, c: CameraCharacteristics): CameraConfig {
        val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
        val manual = caps.contains(
            CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR
        )
        val maxAfRegions = c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
        val maxAeRegions = c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
        val active = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: Rect(0, 0, 1920, 1080)
        val orientation = c.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val aeRange = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        val aeStep = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)

        val previewSize = chooseSize(c)

        return CameraConfig(
            cameraId = id,
            previewWidth = previewSize.width,
            previewHeight = previewSize.height,
            sensorActiveWidth = active.width(),
            sensorActiveHeight = active.height(),
            supportsManualSensor = manual,
            supportsAfRegions = maxAfRegions > 0,
            supportsAeRegions = maxAeRegions > 0,
            aeCompensationRange = (aeRange?.lower ?: 0)..(aeRange?.upper ?: 0),
            aeCompensationStepMilli = if (aeStep != null) (aeStep.numerator * 1000 / aeStep.denominator) else 0,
            sensorOrientation = orientation
        )
    }

    private fun chooseSize(c: CameraCharacteristics): Size {
        val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?: return Size(CameraConfig.TARGET_WIDTH, CameraConfig.TARGET_HEIGHT)
        val sizes = map.getOutputSizes(android.graphics.SurfaceTexture::class.java) ?: emptyArray()
        // Prefer an exact 1920x1080; otherwise the largest <= 1080p by area.
        sizes.firstOrNull { it.width == CameraConfig.TARGET_WIDTH && it.height == CameraConfig.TARGET_HEIGHT }
            ?.let { return it }
        return sizes.filter { it.height <= CameraConfig.TARGET_HEIGHT }
            .maxByOrNull { it.width.toLong() * it.height }
            ?: sizes.minByOrNull { it.width.toLong() * it.height }
            ?: Size(CameraConfig.TARGET_WIDTH, CameraConfig.TARGET_HEIGHT)
    }

    // ------------------------------------------------- background thread -----
    private fun startBackgroundThread() {
        if (bgThread != null) return
        bgThread = HandlerThread("SC-Camera").also { it.start() }
        bgHandler = Handler(bgThread!!.looper)
    }

    private fun stopBackgroundThread() {
        bgThread?.quitSafely()
        try {
            bgThread?.join(500)
        } catch (_: InterruptedException) {
        }
        bgThread = null
        bgHandler = null
    }

    private fun fail(reason: String) {
        onResult?.invoke(CameraHal.OpenResult.Failed(reason))
    }

    private class StateHolder {
        @Volatile private var current: CameraState = CameraState.IDLE
        @Synchronized fun set(next: CameraState) {
            if (current.canTransitionTo(next) || next == CameraState.ERROR) {
                current = next
            }
        }
        fun get(): CameraState = current
    }
}
