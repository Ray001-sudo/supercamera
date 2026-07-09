package com.supercamera.engine.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.width

/**
 * Full-screen camera UI: the GL preview fills the screen with a translucent
 * control strip of feature toggles on the left and a record button on the right.
 */
@Composable
fun CameraScreen(viewModel: CameraViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {

        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                GLCameraView(ctx).apply {
                    onSurfaceReady = { surface, w, h -> viewModel.onSurfaceAvailable(surface, w, h) }
                    onSurfaceGone = { viewModel.onSurfaceDestroyed() }
                    onTap = { nx, ny -> viewModel.tapToTrack(nx, ny) }
                }
            }
        )

        // Feature toggles.
        Column(
            modifier = Modifier.align(Alignment.CenterStart).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ToggleChip("Denoise", state.denoise) { viewModel.toggleDenoise() }
            ToggleChip("Film LUT", state.lut) { viewModel.toggleLut() }
            ToggleChip("Grain", state.grain) { viewModel.toggleGrain() }
            ToggleChip("Bg Blur", state.bokeh) { viewModel.toggleBokeh() }
            ToggleChip("Track", state.tracking) { viewModel.toggleTracking() }
        }

        // Record button.
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(24.dp)
                .size(72.dp),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                shape = CircleShape,
                color = if (state.recording) Color(0xFFB00020) else Color.White,
                modifier = Modifier
                    .size(64.dp)
                    .clickable { viewModel.toggleRecording() }
            ) {}
        }

        state.error?.let { err ->
            Surface(
                color = Color(0xCC000000),
                modifier = Modifier.align(Alignment.TopCenter).padding(12.dp)
            ) {
                Text(
                    text = err,
                    color = Color(0xFFFF6E6E),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun ToggleChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, fontWeight = FontWeight.SemiBold) },
        colors = FilterChipDefaults.filterChipColors(
            containerColor = Color(0x66000000),
            labelColor = Color.White,
            selectedContainerColor = Color(0xFF2E7D32),
            selectedLabelColor = Color.White
        ),
        modifier = Modifier.width(120.dp)
    )
}
