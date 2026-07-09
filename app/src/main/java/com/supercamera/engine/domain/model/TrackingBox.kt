package com.supercamera.engine.domain.model

/**
 * A tracked subject region expressed in normalized viewport coordinates.
 *
 * All values live in the closed interval [0, 1]. (0,0) is the top-left of the
 * preview surface, (1,1) the bottom-right. Keeping tracking in a resolution
 * independent space lets the same box drive (a) the GL PTZ matrix, and
 * (b) the Camera2 metering rectangle, without either caring about the actual
 * sensor or preview pixel dimensions.
 */
data class TrackingBox(
    val cx: Float,
    val cy: Float,
    val width: Float,
    val height: Float,
    val confidence: Float
) {
    val left: Float get() = (cx - width * 0.5f).coerceIn(0f, 1f)
    val top: Float get() = (cy - height * 0.5f).coerceIn(0f, 1f)
    val right: Float get() = (cx + width * 0.5f).coerceIn(0f, 1f)
    val bottom: Float get() = (cy + height * 0.5f).coerceIn(0f, 1f)

    fun clamped(): TrackingBox {
        val halfW = (width * 0.5f).coerceIn(0f, 0.5f)
        val halfH = (height * 0.5f).coerceIn(0f, 0.5f)
        return copy(
            cx = cx.coerceIn(halfW, 1f - halfW),
            cy = cy.coerceIn(halfH, 1f - halfH),
            width = halfW * 2f,
            height = halfH * 2f
        )
    }

    companion object {
        /** A default centre box covering the middle third of the frame. */
        fun centered(): TrackingBox = TrackingBox(0.5f, 0.5f, 0.33f, 0.33f, 0f)
    }
}
