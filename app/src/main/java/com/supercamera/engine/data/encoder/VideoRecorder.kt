package com.supercamera.engine.data.encoder

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.view.Surface
import com.supercamera.engine.domain.model.CameraConfig
import java.io.File

/**
 * Hardware H.264/HEVC recorder. It exposes an input [Surface] that the GL render
 * thread draws the finished frame into, so the encoder consumes exactly what the
 * preview shows -- denoised, graded, grain and all -- with no CPU copy.
 *
 * The container is standard MPEG-4, locked to 1080p30. We prefer HEVC where the
 * device advertises it and fall back to AVC, which every Android encoder has.
 */
class VideoRecorder(private val context: Context) {

    private var recorder: MediaRecorder? = null
    private var inputSurface: Surface? = null
    private var outputFile: File? = null
    private var recording = false

    val surface: Surface? get() = inputSurface
    val isRecording: Boolean get() = recording

    /**
     * Prepares the encoder and returns its input surface. Call once before the
     * capture session is created so the surface can be added as a camera/GL sink.
     */
    fun prepare(preferHevc: Boolean = true): Surface {
        @Suppress("DEPRECATION")
        val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            MediaRecorder()
        }

        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        val file = File(dir, "SC_${System.currentTimeMillis()}.mp4")
        outputFile = file

        rec.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        rec.setOutputFile(file.absolutePath)

        rec.setVideoEncodingBitRate(BITRATE_1080P30)
        rec.setVideoFrameRate(CameraConfig.TARGET_FPS)
        rec.setVideoSize(CameraConfig.TARGET_WIDTH, CameraConfig.TARGET_HEIGHT)

        val codec = if (preferHevc) MediaRecorder.VideoEncoder.HEVC else MediaRecorder.VideoEncoder.H264
        try {
            rec.setVideoEncoder(codec)
        } catch (e: Exception) {
            rec.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        }

        rec.prepare()
        inputSurface = rec.surface
        recorder = rec
        return inputSurface!!
    }

    fun start() {
        if (recording) return
        recorder?.start()
        recording = true
    }

    /** Stops and finalises the file. Returns the written file, or null on error. */
    fun stop(): File? {
        if (!recording) return outputFile
        return try {
            recorder?.stop()
            recording = false
            outputFile
        } catch (e: RuntimeException) {
            // stop() throws if no frames were delivered; discard a zero-length file.
            outputFile?.takeIf { it.length() > 0 }
        } finally {
            release()
        }
    }

    fun release() {
        try {
            recorder?.reset()
            recorder?.release()
        } catch (_: Exception) {
        }
        recorder = null
        inputSurface = null
        recording = false
    }

    companion object {
        // ~14 Mbps: a good quality/size balance for 1080p30 on a mid encoder.
        private const val BITRATE_1080P30 = 14_000_000
    }
}
