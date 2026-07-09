package com.supercamera.engine.domain.model

/**
 * The virtual Pan-Tilt-Zoom crop window applied by the renderer. It represents
 * the sub-rectangle of the full camera frame that is mapped onto the whole
 * output surface. A window of (cx=0.5, cy=0.5, scale=1.0) is the identity
 * (no crop, no zoom).
 *
 * scale is the *inverse* zoom factor of the visible region: scale=1.0 shows the
 * full frame; scale=0.5 shows the centre half (2x zoom).
 */
data class PtzWindow(
    val cx: Float,
    val cy: Float,
    val scale: Float
) {
    companion object {
        fun identity(): PtzWindow = PtzWindow(0.5f, 0.5f, 1.0f)
    }
}
