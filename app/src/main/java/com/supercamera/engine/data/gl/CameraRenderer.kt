package com.supercamera.engine.data.gl

import android.content.res.AssetManager
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.Matrix
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import com.supercamera.engine.domain.model.PtzWindow
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Owns the OpenGL render thread and the whole GPU pipeline:
 *
 *   camera OES texture
 *        -> [pass 0] resolve + PTZ crop        -> FBO A
 *        -> [pass 1] 5x5 bilateral denoise     -> FBO B
 *        -> [pass 2] 3D LUT grade + film grain -> display surface (+ encoder surface)
 *
 * All passes share one EGL context. The preview window surface and the optional
 * MediaRecorder input surface are both window surfaces over that context, so the
 * encoder receives the identical, fully-processed frame with no readback.
 *
 * The camera never touches CPU RAM here: it renders straight into the OES
 * SurfaceTexture created on this thread.
 */
class CameraRenderer(
    private val assets: AssetManager,
    private val frameWidth: Int,
    private val frameHeight: Int
) : SurfaceTexture.OnFrameAvailableListener {

    interface Callback {
        /** Called on the render thread once the camera input Surface is ready. */
        fun onInputSurfaceReady(surface: Surface)
    }

    // ---- Toggles (written from UI thread, read on render thread) ----
    @Volatile var denoiseEnabled = true
    @Volatile var lutEnabled = true
    @Volatile var grainEnabled = true
    @Volatile var trackingEnabled = false
    @Volatile var bokehEnabled = false
    @Volatile var rangeSigma = 0.11f
    @Volatile var grainAmount = 0.05f
    @Volatile var lutStrength = 0.85f
    @Volatile var bokehStrength = 1.0f
    @Volatile var bokehBlurRadius = 2.4f   // UV multiplier for blur spread

    // Subject region in FRAME-normalized space (0..1), used to build the bokeh
    // mask. Defaults to a centred region so bokeh works even before a lock.
    @Volatile private var subjectCx = 0.5f
    @Volatile private var subjectCy = 0.5f
    @Volatile private var subjectRx = 0.22f
    @Volatile private var subjectRy = 0.30f

    private var callback: Callback? = null

    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler

    private var egl: EglCore? = null
    private var displaySurface = android.opengl.EGL14.EGL_NO_SURFACE
    private var encoderSurface = android.opengl.EGL14.EGL_NO_SURFACE
    private var encoderInput: Surface? = null

    private var oesTextureId = 0
    private var cameraTexture: SurfaceTexture? = null
    private var inputSurface: Surface? = null

    private var fboA: GlFramebuffer? = null
    private var fboB: GlFramebuffer? = null
    private var fboBlur1: GlFramebuffer? = null
    private var fboBlur2: GlFramebuffer? = null
    private val halfW = frameWidth / 2
    private val halfH = frameHeight / 2

    private var progOes = 0
    private var progDenoise = 0
    private var progLut = 0
    private var progCopy = 0
    private var progBlur = 0
    private var progBokeh = 0
    private var lutTextureId = 0

    // Clamped PTZ actually applied this frame, so the bokeh mask lands correctly.
    private var appliedPtzCx = 0.5f
    private var appliedPtzCy = 0.5f
    private var appliedPtzScale = 1.0f

    private val texMatrix = FloatArray(16)
    private val identityMatrix = FloatArray(16)
    private val ptzMatrix = FloatArray(16)

    private var vertexBuffer = GlUtil.createFloatBuffer(FULL_QUAD)
    private var texBuffer = GlUtil.createFloatBuffer(QUAD_TEX)

    // PTZ target, updated by setPtzTarget() from the tracking layer.
    @Volatile private var ptz = PtzWindow.identity()

    private var displayW = frameWidth
    private var displayH = frameHeight
    private var startNanos = 0L

    fun start(displaySurfaceObj: Surface, width: Int, height: Int, cb: Callback) {
        callback = cb
        displayW = width
        displayH = height
        thread = HandlerThread("SC-Renderer").apply { start() }
        handler = Handler(thread.looper)
        handler.post { initGl(displaySurfaceObj) }
    }

    /** Provide the MediaRecorder input surface to enable recording output. */
    fun setEncoderSurface(surface: Surface?) {
        handler.post {
            releaseEncoderSurface()
            if (surface != null) {
                encoderInput = surface
                encoderSurface = egl!!.createWindowSurface(surface)
            }
        }
    }

    /** Update the virtual PTZ window (subject centre + zoom) from the tracker. */
    fun setPtzTarget(cx: Float, cy: Float, scale: Float) {
        ptz = PtzWindow(cx, cy, scale)
    }

    fun stop() {
        if (!this::handler.isInitialized) return
        handler.post { releaseGl() }
        thread.quitSafely()
    }

    // ---- Render thread: initialisation ----
    private fun initGl(displaySurfaceObj: Surface) {
        val core = EglCore()
        egl = core
        displaySurface = core.createWindowSurface(displaySurfaceObj)
        core.makeCurrent(displaySurface)

        Matrix.setIdentityM(identityMatrix, 0)

        progOes = GlUtil.linkProgram(loadAsset("shaders/oes_vertex.glsl"), loadAsset("shaders/oes_resolve.frag"))
        progDenoise = GlUtil.linkProgram(loadAsset("shaders/oes_vertex.glsl"), loadAsset("shaders/bilateral_denoise.frag"))
        progLut = GlUtil.linkProgram(loadAsset("shaders/oes_vertex.glsl"), loadAsset("shaders/lut_grain.frag"))
        progCopy = GlUtil.linkProgram(loadAsset("shaders/oes_vertex.glsl"), loadAsset("shaders/passthrough.frag"))
        progBlur = GlUtil.linkProgram(loadAsset("shaders/oes_vertex.glsl"), loadAsset("shaders/gaussian_blur.frag"))
        progBokeh = GlUtil.linkProgram(loadAsset("shaders/oes_vertex.glsl"), loadAsset("shaders/bokeh_composite.frag"))

        // Create the OES texture the camera renders into.
        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        oesTextureId = tex[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        cameraTexture = SurfaceTexture(oesTextureId).also {
            it.setDefaultBufferSize(frameWidth, frameHeight)
            it.setOnFrameAvailableListener(this, handler)
        }
        inputSurface = Surface(cameraTexture)

        fboA = GlFramebuffer(frameWidth, frameHeight)
        fboB = GlFramebuffer(frameWidth, frameHeight)
        fboBlur1 = GlFramebuffer(halfW, halfH)
        fboBlur2 = GlFramebuffer(halfW, halfH)
        lutTextureId = createNeutralLut()

        startNanos = System.nanoTime()
        callback?.onInputSurfaceReady(inputSurface!!)
    }

    override fun onFrameAvailable(surfaceTexture: SurfaceTexture) {
        handler.post { drawFrame() }
    }

    // ---- Render thread: per-frame draw ----
    private fun drawFrame() {
        val core = egl ?: return
        val camTex = cameraTexture ?: return
        core.makeCurrent(displaySurface)

        camTex.updateTexImage()
        camTex.getTransformMatrix(texMatrix)
        computePtzMatrix()

        // Pass 0: OES -> FBO A (crop + resolve).
        fboA!!.bind()
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        drawOesPass()

        var currentTex = fboA!!.textureId

        // Pass 1: denoise A -> B (skipped if disabled).
        if (denoiseEnabled) {
            fboB!!.bind()
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            drawDenoisePass(currentTex)
            currentTex = fboB!!.textureId
        }

        // Pass 1.5: background blur (bokeh). Blur a half-res copy of the current
        // image, then composite sharp subject over blurred background using the
        // tracker-driven elliptical mask. Writes into whichever full-res FBO is
        // currently free so the ping-pong stays valid.
        if (bokehEnabled) {
            currentTex = drawBokehStage(currentTex)
        }

        // Pass 2: grade + grain -> display.
        drawFinalPass(currentTex, displaySurface, displayW, displayH)
        core.swapBuffers(displaySurface)

        // Mirror the same final pass to the encoder surface, timestamped.
        if (encoderSurface != android.opengl.EGL14.EGL_NO_SURFACE) {
            core.makeCurrent(encoderSurface)
            drawFinalPass(currentTex, encoderSurface, frameWidth, frameHeight)
            core.setPresentationTime(encoderSurface, camTex.timestamp)
            core.swapBuffers(encoderSurface)
        }
    }

    private fun drawOesPass() {
        GLES30.glUseProgram(progOes)
        bindGeometry(progOes)
        setMatrix(progOes, "uTexMatrix", texMatrix)
        setMatrix(progOes, "uPtzMatrix", ptzMatrix)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(progOes, "uOesTexture"), 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun drawDenoisePass(srcTex: Int) {
        GLES30.glUseProgram(progDenoise)
        bindGeometry(progDenoise)
        setMatrix(progDenoise, "uTexMatrix", identityMatrix)
        setMatrix(progDenoise, "uPtzMatrix", identityMatrix)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, srcTex)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(progDenoise, "uTexture"), 0)
        GLES30.glUniform2f(
            GLES30.glGetUniformLocation(progDenoise, "uTexelSize"),
            1.0f / frameWidth, 1.0f / frameHeight
        )
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progDenoise, "uRangeSigma"), rangeSigma)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    /**
     * Runs the two-pass separable blur at half resolution and composites the
     * sharp subject over it. Returns the texture id holding the composited
     * full-resolution result (the free A/B FBO not equal to [srcTex]).
     */
    private fun drawBokehStage(srcTex: Int): Int {
        val b1 = fboBlur1!!
        val b2 = fboBlur2!!

        // Horizontal blur: full-res source -> half-res b1 (the downsample itself
        // widens the blur and cuts cost).
        b1.bind()
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        drawBlurPass(srcTex, bokehBlurRadius / halfW, 0f)

        // Vertical blur: b1 -> b2.
        b2.bind()
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        drawBlurPass(b1.textureId, 0f, bokehBlurRadius / halfH)

        // Composite into whichever full-res FBO is not currently in use.
        val target = if (srcTex == fboA!!.textureId) fboB!! else fboA!!
        target.bind()
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        drawBokehComposite(srcTex, b2.textureId)
        return target.textureId
    }

    private fun drawBlurPass(srcTex: Int, offX: Float, offY: Float) {
        GLES30.glUseProgram(progBlur)
        bindGeometry(progBlur)
        setMatrix(progBlur, "uTexMatrix", identityMatrix)
        setMatrix(progBlur, "uPtzMatrix", identityMatrix)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, srcTex)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(progBlur, "uTexture"), 0)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(progBlur, "uOffset"), offX, offY)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun drawBokehComposite(sharpTex: Int, blurTex: Int) {
        GLES30.glUseProgram(progBokeh)
        bindGeometry(progBokeh)
        setMatrix(progBokeh, "uTexMatrix", identityMatrix)
        setMatrix(progBokeh, "uPtzMatrix", identityMatrix)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sharpTex)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(progBokeh, "uSharp"), 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, blurTex)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(progBokeh, "uBlur"), 1)

        // Convert the subject region from frame space into output space using the
        // PTZ that was actually applied this frame (identity when tracking off).
        val outCx = 0.5f + (subjectCx - appliedPtzCx) / appliedPtzScale
        val outCy = 0.5f + (subjectCy - appliedPtzCy) / appliedPtzScale
        val outRx = (subjectRx / appliedPtzScale).coerceIn(0.05f, 0.9f)
        val outRy = (subjectRy / appliedPtzScale).coerceIn(0.05f, 0.9f)

        GLES30.glUniform2f(GLES30.glGetUniformLocation(progBokeh, "uSubjectCenter"), outCx, outCy)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(progBokeh, "uSubjectRadius"), outRx, outRy)
        // Inner: subject stays sharp; Outer: fully blurred. Feathered between.
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progBokeh, "uInner"), 0.85f)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progBokeh, "uOuter"), 1.35f)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progBokeh, "uStrength"), bokehStrength)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun drawFinalPass(srcTex: Int, target: android.opengl.EGLSurface, w: Int, h: Int) {
        egl!!.makeCurrent(target)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, w, h)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        if (lutEnabled || grainEnabled) {
            GLES30.glUseProgram(progLut)
            bindGeometry(progLut)
            setMatrix(progLut, "uTexMatrix", identityMatrix)
            setMatrix(progLut, "uPtzMatrix", identityMatrix)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, srcTex)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(progLut, "uTexture"), 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, lutTextureId)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(progLut, "uLut"), 1)
            GLES30.glUniform1f(
                GLES30.glGetUniformLocation(progLut, "uLutStrength"),
                if (lutEnabled) lutStrength else 0f
            )
            GLES30.glUniform1f(
                GLES30.glGetUniformLocation(progLut, "uGrainAmount"),
                if (grainEnabled) grainAmount else 0f
            )
            val t = (System.nanoTime() - startNanos) / 1_000_000_000.0f
            GLES30.glUniform1f(GLES30.glGetUniformLocation(progLut, "uTime"), t)
        } else {
            GLES30.glUseProgram(progCopy)
            bindGeometry(progCopy)
            setMatrix(progCopy, "uTexMatrix", identityMatrix)
            setMatrix(progCopy, "uPtzMatrix", identityMatrix)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, srcTex)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(progCopy, "uTexture"), 0)
        }
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun bindGeometry(program: Int) {
        val posLoc = 0
        val texLoc = 1
        vertexBuffer.position(0)
        GLES30.glEnableVertexAttribArray(posLoc)
        GLES30.glVertexAttribPointer(posLoc, 2, GLES30.GL_FLOAT, false, 0, vertexBuffer)
        texBuffer.position(0)
        GLES30.glEnableVertexAttribArray(texLoc)
        GLES30.glVertexAttribPointer(texLoc, 2, GLES30.GL_FLOAT, false, 0, texBuffer)
    }

    private fun setMatrix(program: Int, name: String, m: FloatArray) {
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(program, name), 1, false, m, 0)
    }

    private fun computePtzMatrix() {
        Matrix.setIdentityM(ptzMatrix, 0)
        if (!trackingEnabled) {
            appliedPtzCx = 0.5f
            appliedPtzCy = 0.5f
            appliedPtzScale = 1.0f
            return
        }
        val p = ptz
        val scale = p.scale.coerceIn(0.4f, 1.0f)
        val half = scale * 0.5f
        val cx = p.cx.coerceIn(half, 1f - half)
        val cy = p.cy.coerceIn(half, 1f - half)
        // Column-major: scale on diagonal, offset in translation column.
        ptzMatrix[0] = scale
        ptzMatrix[5] = scale
        ptzMatrix[12] = cx - half
        ptzMatrix[13] = cy - half
        appliedPtzCx = cx
        appliedPtzCy = cy
        appliedPtzScale = scale
    }

    /** Update the subject region (frame-normalized) used to build the bokeh mask. */
    fun setBokehSubject(cx: Float, cy: Float, rx: Float, ry: Float) {
        subjectCx = cx
        subjectCy = cy
        subjectRx = rx
        subjectRy = ry
    }

    /**
     * Builds a neutral 64^3 identity LUT packed as an 8x8 grid of 64x64 slices
     * (512x512 RGBA). Shipping a real .png LUT is a drop-in replacement; this
     * guarantees the grade pass is a no-op until a stylised LUT is supplied.
     */
    private fun createNeutralLut(): Int {
        val size = 64
        val grid = 8
        val dim = size * grid // 512
        val pixels = ByteBuffer.allocateDirect(dim * dim * 4).order(ByteOrder.nativeOrder())
        for (b in 0 until size) {
            val tileX = (b % grid) * size
            val tileY = (b / grid) * size
            for (g in 0 until size) {
                for (r in 0 until size) {
                    val x = tileX + r
                    val y = tileY + g
                    val idx = (y * dim + x) * 4
                    pixels.put(idx, ((r * 255) / (size - 1)).toByte())
                    pixels.put(idx + 1, ((g * 255) / (size - 1)).toByte())
                    pixels.put(idx + 2, ((b * 255) / (size - 1)).toByte())
                    pixels.put(idx + 3, 255.toByte())
                }
            }
        }
        pixels.position(0)
        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, dim, dim, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        return tex[0]
    }

    private fun loadAsset(path: String): String =
        assets.open(path).bufferedReader().use { it.readText() }

    private fun releaseEncoderSurface() {
        if (encoderSurface != android.opengl.EGL14.EGL_NO_SURFACE) {
            egl?.releaseSurface(encoderSurface)
            encoderSurface = android.opengl.EGL14.EGL_NO_SURFACE
        }
        encoderInput = null
    }

    private fun releaseGl() {
        releaseEncoderSurface()
        fboA?.release(); fboB?.release()
        fboBlur1?.release(); fboBlur2?.release()
        inputSurface?.release()
        cameraTexture?.release()
        if (oesTextureId != 0) GLES30.glDeleteTextures(1, intArrayOf(oesTextureId), 0)
        if (lutTextureId != 0) GLES30.glDeleteTextures(1, intArrayOf(lutTextureId), 0)
        GLES30.glDeleteProgram(progOes)
        GLES30.glDeleteProgram(progDenoise)
        GLES30.glDeleteProgram(progLut)
        GLES30.glDeleteProgram(progCopy)
        GLES30.glDeleteProgram(progBlur)
        GLES30.glDeleteProgram(progBokeh)
        egl?.release()
        egl = null
    }

    companion object {
        // Full-screen triangle strip: 2 floats/vertex, 4 vertices.
        private val FULL_QUAD = floatArrayOf(
            -1f, -1f,
             1f, -1f,
            -1f,  1f,
             1f,  1f
        )
        private val QUAD_TEX = floatArrayOf(
            0f, 0f,
            1f, 0f,
            0f, 1f,
            1f, 1f
        )
    }
}
