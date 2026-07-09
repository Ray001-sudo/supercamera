package com.supercamera.engine.domain.hal

import android.view.Surface
import com.supercamera.engine.domain.model.CameraConfig
import com.supercamera.engine.domain.model.TrackingBox

/**
 * Hardware abstraction boundary for the capture subsystem. The presentation and
 * render layers depend only on this interface; the Camera2 implementation lives
 * in the data layer. Keeping the seam here means the pipeline can be unit driven
 * with a fake HAL and keeps Camera2's verbose state machine out of the UI.
 */
interface CameraHal {

    /** Result of opening + configuring the camera. */
    sealed interface OpenResult {
        data class Ready(val config: CameraConfig) : OpenResult
        data class Failed(val reason: String) : OpenResult
    }

    /**
     * Opens the back camera and configures a repeating capture request that
     * targets [outputSurface]. Locks 30fps and applies indoor-hall friendly AE.
     */
    fun open(outputSurface: Surface, onResult: (OpenResult) -> Unit)

    /**
     * Continuously steer autofocus/metering to the tracked subject. Called at
     * tracking cadence with a normalized box; implementations debounce internally
     * so as not to thrash the AF trigger.
     */
    fun updateMeteringTarget(box: TrackingBox)

    /** Nudge automatic exposure brighter/darker within the supported range. */
    fun applyExposureCompensation(steps: Int)

    /** Tear down the session and release the device. Idempotent. */
    fun close()
}
