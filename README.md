# SuperCamera Engine

A native Android real-time video pipeline built for the **Infinix Hot 40i**
(Unisoc T606, ARM Mali-G57 MP1, Android 13 / XOS 13). It runs a zero-copy
camera → GPU → encoder path targeting a locked **1080p / 30 fps** recording
budget (~33 ms/frame), with subject tracking, a virtual PTZ "tripod", an
edge-preserving denoiser, a cinematic LUT + film grain, and a toggleable
background blur.

## Pipeline at a glance

```
Camera2 (LIMITED HAL, locked 30fps AE)
   ├── OES SurfaceTexture ──► GL render thread
   │        pass 0  resolve + virtual PTZ crop        ─► FBO A
   │        pass 1  5×5 bilateral denoise (optional)  ─► FBO B
   │        pass 1.5 background blur / bokeh (optional)─► FBO A/B
   │        pass 2  3D LUT grade + film grain         ─► display surface
   │                                                  └► MediaRecorder surface
   └── YUV analysis ImageReader (480×270) ──► CPU NEON tracker ──► Kalman
                                              ├─► renderer PTZ target
                                              ├─► renderer bokeh subject mask
                                              └─► Camera2 AF/AE metering region
```

The camera never touches CPU RAM on the display/record path — frames stay on an
external OES texture and are drawn straight into the encoder's input surface
through a shared EGL context.

## Feature toggles (UI chips)

| Chip      | Effect |
|-----------|--------|
| Denoise   | 5×5 unrolled bilateral filter (`bilateral_denoise.frag`). |
| Film LUT  | 64³ 3D LUT as a 512×512 atlas (`lut_grain.frag`). Ships a neutral identity LUT; drop in a styled PNG LUT to replace it. |
| Grain     | Procedural, luminance-weighted, animated film grain. |
| **Bg Blur** | **Background (bokeh) blur behind the tracked subject — see below.** |
| Track     | Enables the CPU tracker + virtual PTZ. Tap the preview to lock a subject. |

## Background blur (bokeh)

Toggleable depth-of-field effect. A separable Gaussian blur is run on a
half-resolution copy of the frame (two passes, `gaussian_blur.frag`), then
`bokeh_composite.frag` blends sharp vs. blurred using a **soft elliptical mask
centred on the tracked subject**. The subject's bounding box (from the tracker,
smoothed by the Kalman filter) drives the mask centre and size, and the mask is
transformed into the current PTZ output space so it stays locked on the subject
as the virtual tripod pans.

This is an **ROI / region bokeh**, not ML segmentation — deliberately, because
the T606 has no NPU. It gives convincing subject/background separation with a
flat, predictable GPU cost. If you later add a segmentation model, feed its mask
texture into the composite pass in place of the elliptical mask and everything
downstream stays the same.

Tuning knobs live on `CameraRenderer`: `bokehStrength` (blend amount) and
`bokehBlurRadius` (blur spread), plus `uInner`/`uOuter` in `bokeh_composite.frag`
for the feather.

## Build

CI is set up at `.github/workflows/android-build.yml` (Zulu JDK 17, Gradle
cache, NDK `25.1.8937393`, `./gradlew assembleDebug`, APK uploaded as an
artifact). Locally:

```bash
./gradlew assembleDebug
# app/build/outputs/apk/debug/app-debug.apk
```

## Honest status / where device work is still needed

This repo is a complete, coherent implementation, but it was authored without a
physical device or an Android build in the loop, so treat the following as the
list of things to verify on first hardware bring-up rather than assume:

1. **Stream combination.** Preview (PRIV/OES) + analysis (YUV) is within the
   LIMITED guaranteed set. If you also route recording through a *camera*
   stream instead of the GL encoder path, re-check the combo. As shipped, the
   encoder is fed by GL, so the camera only opens 2 streams.
2. **Orientation.** The bokeh mask and metering rectangle handle sensor
   orientation, but the exact Y-flip depends on the device's SurfaceTexture
   transform; if the sharp region lands mirrored vertically, flip the mask's
   `outCy` (one line in `drawBokehComposite`).
3. **Thermals / timing.** The 33 ms budget assumes half-res blur and the
   analysis stream at 480×270. Profile on the actual T606 and back off
   `bokehBlurRadius` or the denoise range if you see frame drops.
4. **GLSL compiles at runtime**, not at build time — validate the shaders on the
   Mali driver on first run.

## Module layout (DDD / Clean Architecture)

- `domain/` — models, `KalmanFilter2D`, `MotionTracker`, `CameraHal` interface.
- `data/camera/` — `Camera2Controller` (+ state machine, metering mapper).
- `data/gl/` — EGL core, framebuffers, `CameraRenderer` (all render passes).
- `data/encoder/` — `VideoRecorder` (MediaRecorder surface encoding).
- `presentation/` — Compose UI, `CameraViewModel`, `CapturePipeline` wiring.
- `cpp/` — NEON template tracker (`native_tracker.cpp`, `neon_utils.h`).
- `assets/shaders/` — GLSL 300 es.

# Triggering fresh build instance
