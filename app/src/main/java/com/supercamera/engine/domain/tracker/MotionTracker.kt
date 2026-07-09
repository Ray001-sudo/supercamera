package com.supercamera.engine.domain.tracker

import com.supercamera.engine.domain.model.TrackingBox
import com.supercamera.engine.nativebridge.NativeTracker
import java.nio.ByteBuffer

/**
 * CPU motion tracker. Orchestrates the native NEON template matcher and applies
 * a light temporal low-pass so the emitted [TrackingBox] is stable enough to
 * drive both the metering rectangle and the PTZ Kalman filter.
 *
 * Frames arrive as the Y (luma) plane of the camera's YUV_420_888 stream, which
 * the ImageReader delivers without a CPU colour conversion. Working on luma
 * alone keeps the per-frame cost well under the 5ms budget on the T606.
 */
class MotionTracker(
    private val frameWidth: Int,
    private val frameHeight: Int,
    private val templateSize: Int = 48
) {
    private var handle: Long = 0L
    private var active = false
    private val scratch = FloatArray(3)

    private var smoothW = 0.28f
    private var smoothH = 0.28f
    private var lastBox = TrackingBox.centered()

    fun start() {
        if (handle == 0L) {
            handle = NativeTracker.create(frameWidth, frameHeight, templateSize)
        }
    }

    fun isActive(): Boolean = active

    /** Re-latch the subject template under a normalized point (e.g. tap-to-track). */
    fun acquireAt(luma: ByteBuffer, rowStride: Int, normCx: Float, normCy: Float) {
        if (handle == 0L) start()
        NativeTracker.acquire(handle, luma, rowStride, normCx, normCy)
        active = true
        lastBox = lastBox.copy(cx = normCx, cy = normCy, confidence = 1f)
    }

    /**
     * Advance the tracker one frame. Returns the smoothed box, or null if the
     * tracker is not active. A low-confidence result is passed through but its
     * confidence is reported so the PTZ layer can decide how hard to follow.
     */
    fun update(luma: ByteBuffer, rowStride: Int): TrackingBox? {
        if (!active || handle == 0L) return null
        val matched = NativeTracker.track(handle, luma, rowStride, scratch)
        val cx = scratch[0]
        val cy = scratch[1]
        val conf = scratch[2]
        if (!matched) {
            // Coast on the last position but decay confidence.
            lastBox = lastBox.copy(confidence = (lastBox.confidence * 0.7f))
            return lastBox
        }
        // Exponential smoothing of the centre to reject single-frame jumps.
        val a = 0.55f
        val sx = lastBox.cx + a * (cx - lastBox.cx)
        val sy = lastBox.cy + a * (cy - lastBox.cy)
        lastBox = TrackingBox(sx, sy, smoothW, smoothH, conf).clamped()
        return lastBox
    }

    fun stop() {
        active = false
    }

    fun release() {
        if (handle != 0L) {
            NativeTracker.destroy(handle)
            handle = 0L
        }
        active = false
    }
}
