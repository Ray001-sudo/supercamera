package com.supercamera.engine.presentation

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView

/**
 * A plain [SurfaceView] used as the GL render target. It reports its Surface
 * lifecycle up to the caller and converts touches into normalized tap-to-track
 * coordinates. The heavy GL work lives on the CameraRenderer thread; this view
 * only owns the window Surface.
 */
class GLCameraView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : SurfaceView(context, attrs), SurfaceHolder.Callback {

    var onSurfaceReady: ((android.view.Surface, Int, Int) -> Unit)? = null
    var onSurfaceGone: (() -> Unit)? = null
    var onTap: ((Float, Float) -> Unit)? = null

    init {
        holder.addCallback(this)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        // Wait for surfaceChanged where dimensions are known.
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        onSurfaceReady?.invoke(holder.surface, width, height)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        onSurfaceGone?.invoke()
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_UP) {
            val nx = (event.x / width.toFloat()).coerceIn(0f, 1f)
            val ny = (event.y / height.toFloat()).coerceIn(0f, 1f)
            onTap?.invoke(nx, ny)
            performClick()
            return true
        }
        return true
    }
}
