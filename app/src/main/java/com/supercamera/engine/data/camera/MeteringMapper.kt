package com.supercamera.engine.data.camera

import android.graphics.Rect
import android.hardware.camera2.params.MeteringRectangle
import com.supercamera.engine.domain.model.TrackingBox

/**
 * Converts a normalized [TrackingBox] (0..1 viewport space) into a physical
 * sensor-pixel [MeteringRectangle] on the active array. Handles sensor
 * orientation so the region lands on the subject regardless of how the sensor
 * is mounted relative to the display.
 */
class MeteringMapper(
    private val activeArray: Rect,
    private val sensorOrientation: Int
) {
    /**
     * @param box normalized box in the *display* orientation.
     * @param weight metering weight (1..1000).
     */
    fun toMeteringRectangle(box: TrackingBox, weight: Int = MeteringRectangle.METERING_WEIGHT_MAX - 1): MeteringRectangle {
        // Map display-space [0,1] to sensor-space [0,1] accounting for rotation.
        val (nl, nt, nr, nb) = rotate(box.left, box.top, box.right, box.bottom, sensorOrientation)

        val aw = activeArray.width()
        val ah = activeArray.height()
        var l = (activeArray.left + nl * aw).toInt()
        var t = (activeArray.top + nt * ah).toInt()
        var r = (activeArray.left + nr * aw).toInt()
        var b = (activeArray.top + nb * ah).toInt()

        // Clamp and guarantee a non-degenerate rectangle.
        l = l.coerceIn(activeArray.left, activeArray.right - 1)
        t = t.coerceIn(activeArray.top, activeArray.bottom - 1)
        r = r.coerceIn(l + 1, activeArray.right)
        b = b.coerceIn(t + 1, activeArray.bottom)

        return MeteringRectangle(l, t, r - l, b - t, weight)
    }

    private data class Quad(val l: Float, val t: Float, val r: Float, val b: Float)

    private fun rotate(l: Float, t: Float, r: Float, b: Float, deg: Int): Quad {
        return when (((deg % 360) + 360) % 360) {
            90 -> Quad(t, 1f - r, b, 1f - l)
            180 -> Quad(1f - r, 1f - b, 1f - l, 1f - t)
            270 -> Quad(1f - b, l, 1f - t, r)
            else -> Quad(l, t, r, b)
        }
    }
}
