// SuperCamera Engine - native CPU tracker
//
// A lightweight template tracker: it stores a downsampled luma template of the
// subject and, each frame, searches a bounded neighbourhood of the last known
// position for the position minimising the sum-of-absolute-differences (SAD).
// The inner row comparison uses NEON (see neon_utils.h). A coarse-to-fine search
// keeps the per-frame cost small: a step-2 coarse pass over the search window
// followed by a step-1 refinement around the coarse minimum.
//
// The template is also slowly blended toward the matched region each frame
// (running-average model update) so gradual appearance changes -- lighting,
// slight rotation -- do not cause drift, while a confidence gate prevents a bad
// match from poisoning the model.

#include <jni.h>
#include <cstdint>
#include <cstring>
#include <cstdlib>
#include <algorithm>
#include "neon_utils.h"

namespace {

struct Tracker {
    int frameW;
    int frameH;
    int tpl;                 // template edge length (square)
    int lastX;               // top-left of template in pixels
    int lastY;
    bool hasTemplate;
    uint8_t* templ;          // tpl*tpl luma template
    uint8_t* candidate;      // scratch for extracting a candidate patch row-packed

    Tracker(int w, int h, int t)
        : frameW(w), frameH(h), tpl(t),
          lastX(w / 2 - t / 2), lastY(h / 2 - t / 2),
          hasTemplate(false) {
        templ = static_cast<uint8_t*>(std::malloc((size_t)tpl * tpl));
        candidate = static_cast<uint8_t*>(std::malloc((size_t)tpl * tpl));
        std::memset(templ, 0, (size_t)tpl * tpl);
    }
    ~Tracker() {
        std::free(templ);
        std::free(candidate);
    }
};

inline int clampi(int v, int lo, int hi) {
    return v < lo ? lo : (v > hi ? hi : v);
}

// Copy a tpl x tpl patch whose top-left is (px,py) from the luma plane into dst
// (row-packed, stride == tpl). Coordinates are assumed already clamped so the
// patch is fully inside the frame.
void extract_patch(const uint8_t* luma, int rowStride,
                   int px, int py, int tpl, uint8_t* dst) {
    for (int r = 0; r < tpl; ++r) {
        const uint8_t* src = luma + (size_t)(py + r) * rowStride + px;
        std::memcpy(dst + (size_t)r * tpl, src, (size_t)tpl);
    }
}

// SAD between the stored template and a candidate top-left (px,py).
uint32_t sad_at(const Tracker* t, const uint8_t* luma, int rowStride,
                int px, int py) {
    uint32_t total = 0;
    for (int r = 0; r < t->tpl; ++r) {
        const uint8_t* cand = luma + (size_t)(py + r) * rowStride + px;
        const uint8_t* tmpl = t->templ + (size_t)r * t->tpl;
        total += sc::row_sad(tmpl, cand, t->tpl);
    }
    return total;
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_supercamera_engine_nativebridge_NativeTracker_create(
        JNIEnv*, jobject, jint width, jint height, jint templateSize) {
    if (width <= 0 || height <= 0 || templateSize <= 3) return 0;
    if (templateSize > width || templateSize > height) return 0;
    auto* t = new (std::nothrow) Tracker(width, height, templateSize);
    return reinterpret_cast<jlong>(t);
}

JNIEXPORT void JNICALL
Java_com_supercamera_engine_nativebridge_NativeTracker_acquire(
        JNIEnv* env, jobject, jlong handle, jobject lumaBuf, jint rowStride,
        jfloat normCx, jfloat normCy) {
    auto* t = reinterpret_cast<Tracker*>(handle);
    if (!t) return;
    auto* luma = static_cast<uint8_t*>(env->GetDirectBufferAddress(lumaBuf));
    if (!luma) return;

    int cx = (int)(normCx * t->frameW);
    int cy = (int)(normCy * t->frameH);
    int px = clampi(cx - t->tpl / 2, 0, t->frameW - t->tpl);
    int py = clampi(cy - t->tpl / 2, 0, t->frameH - t->tpl);

    extract_patch(luma, rowStride, px, py, t->tpl, t->templ);
    t->lastX = px;
    t->lastY = py;
    t->hasTemplate = true;
}

JNIEXPORT jboolean JNICALL
Java_com_supercamera_engine_nativebridge_NativeTracker_track(
        JNIEnv* env, jobject, jlong handle, jobject lumaBuf, jint rowStride,
        jfloatArray outArr) {
    auto* t = reinterpret_cast<Tracker*>(handle);
    if (!t || !t->hasTemplate) return JNI_FALSE;
    auto* luma = static_cast<uint8_t*>(env->GetDirectBufferAddress(lumaBuf));
    if (!luma) return JNI_FALSE;

    const int tpl = t->tpl;
    // Search radius scales with template size; large enough to catch brisk
    // motion at 30fps, small enough to stay cheap.
    const int radius = tpl;              // +/- one template edge
    const int minX = 0;
    const int minY = 0;
    const int maxX = t->frameW - tpl;
    const int maxY = t->frameH - tpl;

    int bestX = t->lastX;
    int bestY = t->lastY;
    uint32_t bestSad = 0xFFFFFFFFu;

    // ---- Coarse pass: step 2 over the search window ----
    int sx0 = clampi(t->lastX - radius, minX, maxX);
    int sx1 = clampi(t->lastX + radius, minX, maxX);
    int sy0 = clampi(t->lastY - radius, minY, maxY);
    int sy1 = clampi(t->lastY + radius, minY, maxY);
    for (int y = sy0; y <= sy1; y += 2) {
        for (int x = sx0; x <= sx1; x += 2) {
            uint32_t s = sad_at(t, luma, rowStride, x, y);
            if (s < bestSad) { bestSad = s; bestX = x; bestY = y; }
        }
    }

    // ---- Fine pass: step 1 in a +/-2 box around the coarse minimum ----
    int fx0 = clampi(bestX - 2, minX, maxX);
    int fx1 = clampi(bestX + 2, minX, maxX);
    int fy0 = clampi(bestY - 2, minY, maxY);
    int fy1 = clampi(bestY + 2, minY, maxY);
    for (int y = fy0; y <= fy1; ++y) {
        for (int x = fx0; x <= fx1; ++x) {
            uint32_t s = sad_at(t, luma, rowStride, x, y);
            if (s < bestSad) { bestSad = s; bestX = x; bestY = y; }
        }
    }

    // Confidence: normalise mean per-pixel SAD to [0,1]. A perfect match is 0
    // error -> conf 1; mean abs error of ~64/255 -> conf ~0.
    float meanSad = (float)bestSad / (float)(tpl * tpl);
    float confidence = 1.0f - (meanSad / 64.0f);
    if (confidence < 0.0f) confidence = 0.0f;
    if (confidence > 1.0f) confidence = 1.0f;

    bool accepted = confidence > 0.35f;
    if (accepted) {
        t->lastX = bestX;
        t->lastY = bestY;
        // Running-average model update (blend 1/8 of the new patch in) to track
        // slow appearance drift without letting a single frame dominate.
        extract_patch(luma, rowStride, bestX, bestY, tpl, t->candidate);
        const int n = tpl * tpl;
        for (int i = 0; i < n; ++i) {
            int blended = ((int)t->templ[i] * 7 + (int)t->candidate[i]) >> 3;
            t->templ[i] = (uint8_t)blended;
        }
    }

    float outCx = ((float)bestX + tpl * 0.5f) / (float)t->frameW;
    float outCy = ((float)bestY + tpl * 0.5f) / (float)t->frameH;
    jfloat out[3] = { outCx, outCy, confidence };
    env->SetFloatArrayRegion(outArr, 0, 3, out);
    return accepted ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_supercamera_engine_nativebridge_NativeTracker_destroy(
        JNIEnv*, jobject, jlong handle) {
    auto* t = reinterpret_cast<Tracker*>(handle);
    delete t;
}

} // extern "C"
