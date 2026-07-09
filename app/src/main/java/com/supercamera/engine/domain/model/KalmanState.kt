package com.supercamera.engine.domain.model

/**
 * State container for the 2D constant-velocity Kalman filter used to smooth the
 * PTZ centre. State vector x = [px, py, vx, vy]^T and its 4x4 error covariance
 * P are held as flat primitive arrays to avoid per-frame allocation inside the
 * render loop.
 */
class KalmanState {
    /** State estimate [px, py, vx, vy]. */
    val x = FloatArray(4)

    /** Row-major 4x4 error covariance matrix. */
    val p = FloatArray(16)

    var initialized = false

    fun reset(px: Float, py: Float) {
        x[0] = px; x[1] = py; x[2] = 0f; x[3] = 0f
        // Large initial uncertainty on the diagonal, zero cross terms.
        for (i in 0 until 16) p[i] = 0f
        p[0] = 1f; p[5] = 1f; p[10] = 1f; p[15] = 1f
        initialized = true
    }
}
