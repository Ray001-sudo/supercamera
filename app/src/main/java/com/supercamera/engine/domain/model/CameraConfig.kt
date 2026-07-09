package com.supercamera.engine.domain.model

/**
 * Immutable description of the negotiated capture configuration. Populated once
 * the Camera2 characteristics have been probed so the rest of the app never has
 * to re-query the framework.
 */
data class CameraConfig(
    val cameraId: String,
    val previewWidth: Int,
    val previewHeight: Int,
    val sensorActiveWidth: Int,
    val sensorActiveHeight: Int,
    val supportsManualSensor: Boolean,
    val supportsAfRegions: Boolean,
    val supportsAeRegions: Boolean,
    val aeCompensationRange: IntRange,
    val aeCompensationStepMilli: Int,
    val sensorOrientation: Int
) {
    companion object {
        const val TARGET_WIDTH = 1920
        const val TARGET_HEIGHT = 1080
        const val TARGET_FPS = 30
    }
}
