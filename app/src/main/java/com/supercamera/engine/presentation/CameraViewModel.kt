package com.supercamera.engine.presentation

import android.app.Application
import android.view.Surface
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Holds UI state and forwards user intents to the [CapturePipeline]. The pipeline
 * itself is created lazily when the preview surface becomes available.
 */
class CameraViewModel(app: Application) : AndroidViewModel(app) {

    data class UiState(
        val denoise: Boolean = true,
        val lut: Boolean = true,
        val grain: Boolean = true,
        val bokeh: Boolean = false,
        val tracking: Boolean = false,
        val recording: Boolean = false,
        val lastFile: String? = null,
        val error: String? = null
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var pipeline: CapturePipeline? = null

    fun onSurfaceAvailable(surface: Surface, width: Int, height: Int) {
        if (pipeline != null) return
        val p = CapturePipeline(getApplication())
        p.onError = { msg -> _state.value = _state.value.copy(error = msg) }
        p.onRecordingStopped = { file: File? ->
            _state.value = _state.value.copy(recording = false, lastFile = file?.absolutePath)
        }
        pipeline = p
        p.start(surface, width, height)
        // Re-apply current toggles to the freshly created pipeline.
        val s = _state.value
        p.setDenoise(s.denoise)
        p.setLut(s.lut)
        p.setGrain(s.grain)
        p.setBokeh(s.bokeh)
        p.setTracking(s.tracking)
    }

    fun onSurfaceDestroyed() {
        pipeline?.stop()
        pipeline = null
    }

    fun toggleDenoise() {
        val v = !_state.value.denoise
        _state.value = _state.value.copy(denoise = v)
        pipeline?.setDenoise(v)
    }

    fun toggleLut() {
        val v = !_state.value.lut
        _state.value = _state.value.copy(lut = v)
        pipeline?.setLut(v)
    }

    fun toggleGrain() {
        val v = !_state.value.grain
        _state.value = _state.value.copy(grain = v)
        pipeline?.setGrain(v)
    }

    fun toggleBokeh() {
        val v = !_state.value.bokeh
        _state.value = _state.value.copy(bokeh = v)
        pipeline?.setBokeh(v)
    }

    fun toggleTracking() {
        val v = !_state.value.tracking
        _state.value = _state.value.copy(tracking = v)
        pipeline?.setTracking(v)
    }

    /** Tap-to-track at a normalized preview point. */
    fun tapToTrack(nx: Float, ny: Float) {
        _state.value = _state.value.copy(tracking = true)
        pipeline?.requestAcquire(nx, ny)
    }

    fun toggleRecording() {
        val p = pipeline ?: return
        if (p.isRecording) {
            p.stopRecording()
        } else {
            if (p.startRecording()) {
                _state.value = _state.value.copy(recording = true)
            }
        }
    }

    override fun onCleared() {
        pipeline?.stop()
        pipeline = null
        super.onCleared()
    }
}
