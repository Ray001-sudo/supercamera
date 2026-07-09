package com.supercamera.engine.domain.tracker

import com.supercamera.engine.domain.model.KalmanState

/**
 * A minimal, allocation-free 2D constant-velocity Kalman filter.
 *
 * Model:
 *   state  x = [px, py, vx, vy]
 *   x_k = F x_{k-1} + w,   w ~ N(0, Q)
 *   z_k = H x_k + v,       v ~ N(0, R)
 *
 * with
 *   F = | 1 0 dt 0 |     H = | 1 0 0 0 |
 *       | 0 1 0 dt|         | 0 1 0 0 |
 *       | 0 0 1  0 |
 *       | 0 0 0  1 |
 *
 * dt is 1 frame. The 4x4 matrices are hand-unrolled because the structure is
 * sparse and this runs once per frame on the render thread's critical path.
 */
class KalmanFilter2D(
    private val processNoise: Float = 0.010f,
    private val measurementNoise: Float = 0.060f,
    private val dt: Float = 1.0f
) {
    private val state = KalmanState()

    // Scratch buffers reused every predict/update. No per-frame heap traffic.
    private val pPred = FloatArray(16)

    fun px(): Float = state.x[0]
    fun py(): Float = state.x[1]
    fun isInitialized(): Boolean = state.initialized

    fun reset(px: Float, py: Float) = state.reset(px, py)

    /**
     * Runs one predict + update cycle against a measured centre (mx, my) and
     * returns the filtered position via [px]/[py]. Safe to call every frame.
     */
    fun step(mx: Float, my: Float) {
        if (!state.initialized) {
            state.reset(mx, my)
            return
        }
        predict()
        update(mx, my)
    }

    // ---- Predict: x = F x ; P = F P F^T + Q ---------------------------------
    private fun predict() {
        val x = state.x
        // x' = F x
        x[0] = x[0] + dt * x[2]
        x[1] = x[1] + dt * x[3]
        // x[2], x[3] (velocities) unchanged by F.

        val p = state.p
        // Compute FP into pPred (F has ones on diag plus dt coupling rows 0,1).
        // FP[i][j] = P[i][j] + dt*P[i+2][j] for i in {0,1}, else P[i][j].
        for (j in 0 until 4) {
            pPred[0 * 4 + j] = p[0 * 4 + j] + dt * p[2 * 4 + j]
            pPred[1 * 4 + j] = p[1 * 4 + j] + dt * p[3 * 4 + j]
            pPred[2 * 4 + j] = p[2 * 4 + j]
            pPred[3 * 4 + j] = p[3 * 4 + j]
        }
        // P = (FP) F^T : same coupling applied on the column side.
        for (i in 0 until 4) {
            p[i * 4 + 0] = pPred[i * 4 + 0] + dt * pPred[i * 4 + 2]
            p[i * 4 + 1] = pPred[i * 4 + 1] + dt * pPred[i * 4 + 3]
            p[i * 4 + 2] = pPred[i * 4 + 2]
            p[i * 4 + 3] = pPred[i * 4 + 3]
        }
        // Add process noise to the diagonal.
        p[0] += processNoise
        p[5] += processNoise
        p[10] += processNoise
        p[15] += processNoise
    }

    // ---- Update: standard KF correction with H picking positions ------------
    private fun update(mx: Float, my: Float) {
        val x = state.x
        val p = state.p

        // Innovation y = z - Hx (H selects px, py).
        val yx = mx - x[0]
        val yy = my - x[1]

        // Innovation covariance S = H P H^T + R = top-left 2x2 of P + R*I.
        val s00 = p[0] + measurementNoise
        val s01 = p[1]
        val s10 = p[4]
        val s11 = p[5] + measurementNoise

        // Invert the 2x2 S.
        val det = s00 * s11 - s01 * s10
        if (det == 0f) return
        val invDet = 1.0f / det
        val si00 = s11 * invDet
        val si01 = -s01 * invDet
        val si10 = -s10 * invDet
        val si11 = s00 * invDet

        // Kalman gain K = P H^T S^-1  -> P's first two columns times S^-1.
        // K is 4x2. For each row r: K[r][0], K[r][1].
        for (r in 0 until 4) {
            val pr0 = p[r * 4 + 0]
            val pr1 = p[r * 4 + 1]
            val k0 = pr0 * si00 + pr1 * si10
            val k1 = pr0 * si01 + pr1 * si11
            kGain[r * 2 + 0] = k0
            kGain[r * 2 + 1] = k1
        }

        // State correction x = x + K y.
        for (r in 0 until 4) {
            x[r] += kGain[r * 2 + 0] * yx + kGain[r * 2 + 1] * yy
        }

        // Covariance update P = (I - K H) P. K H is 4x4 but H only touches the
        // first two columns, so (KH)[r][c] = K[r][0]*P[0][c] + K[r][1]*P[1][c].
        for (r in 0 until 4) {
            val kr0 = kGain[r * 2 + 0]
            val kr1 = kGain[r * 2 + 1]
            for (c in 0 until 4) {
                val khP = kr0 * p[0 * 4 + c] + kr1 * p[1 * 4 + c]
                pScratch[r * 4 + c] = p[r * 4 + c] - khP
            }
        }
        System.arraycopy(pScratch, 0, p, 0, 16)
    }

    private val kGain = FloatArray(8)
    private val pScratch = FloatArray(16)
}
