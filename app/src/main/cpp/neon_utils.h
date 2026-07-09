#ifndef SUPERCAMERA_NEON_UTILS_H
#define SUPERCAMERA_NEON_UTILS_H

#include <cstdint>

#if defined(__aarch64__)
#include <arm_neon.h>
#define SC_HAVE_NEON 1
#else
#define SC_HAVE_NEON 0
#endif

namespace sc {

// Sum of absolute differences between two equal-length 8-bit rows.
// The NEON path processes 16 bytes per iteration via vabal accumulation; the
// scalar tail (and non-NEON fallback) handle the remainder. On arm64 the whole
// function is a straight vector accumulation with no per-pixel branch.
inline uint32_t row_sad(const uint8_t* a, const uint8_t* b, int len) {
#if SC_HAVE_NEON
    uint16x8_t acc_lo = vdupq_n_u16(0);
    uint16x8_t acc_hi = vdupq_n_u16(0);
    int i = 0;
    for (; i + 16 <= len; i += 16) {
        uint8x16_t va = vld1q_u8(a + i);
        uint8x16_t vb = vld1q_u8(b + i);
        uint8x16_t d  = vabdq_u8(va, vb);          // |a - b|
        acc_lo = vaddw_u8(acc_lo, vget_low_u8(d)); // widen + accumulate
        acc_hi = vaddw_u8(acc_hi, vget_high_u8(d));
    }
    uint32x4_t s = vaddq_u32(vpaddlq_u16(acc_lo), vpaddlq_u16(acc_hi));
    uint32_t sum = vgetq_lane_u32(s, 0) + vgetq_lane_u32(s, 1) +
                   vgetq_lane_u32(s, 2) + vgetq_lane_u32(s, 3);
    for (; i < len; ++i) {
        int dd = (int)a[i] - (int)b[i];
        sum += (uint32_t)(dd < 0 ? -dd : dd);
    }
    return sum;
#else
    uint32_t sum = 0;
    for (int i = 0; i < len; ++i) {
        int dd = (int)a[i] - (int)b[i];
        sum += (uint32_t)(dd < 0 ? -dd : dd);
    }
    return sum;
#endif
}

} // namespace sc

#endif // SUPERCAMERA_NEON_UTILS_H
