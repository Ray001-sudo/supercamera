package com.supercamera.engine.nativebridge

import java.nio.ByteBuffer

/**
 * Thin JNI bridge to the NEON-vectorized template tracker implemented in
 * src/main/cpp/native_tracker.cpp. The Kotlin side owns lifecycle; all
 * per-frame heavy lifting (SAD template match + histogram back-projection)
 * happens in native code so it can use ARM NEON intrinsics.
 *
 * The luma plane handed across the boundary must be a *direct* ByteBuffer so
 * JNI can obtain a raw pointer without copying (GetDirectBufferAddress).
 */
object NativeTracker {

    init {
        System.loadLibrary("supercamera")
    }

    /** Allocates a native tracker context. Returns an opaque handle (>0) or 0. */
    external fun create(width: Int, height: Int, templateSize: Int): Long

    /**
     * Latches the current frame's region under the given normalized centre as
     * the template to follow. Call once when the user taps a subject.
     */
    external fun acquire(
        handle: Long,
        luma: ByteBuffer,
        rowStride: Int,
        normCx: Float,
        normCy: Float
    )

    /**
     * Searches the neighbourhood of the last known position for the best SAD
     * match and writes [outCenterConf] = [cx, cy, confidence] in normalized
     * coordinates. Returns true if a confident match was found.
     */
    external fun track(
        handle: Long,
        luma: ByteBuffer,
        rowStride: Int,
        outCenterConf: FloatArray
    ): Boolean

    /** Frees the native context. */
    external fun destroy(handle: Long)
}
