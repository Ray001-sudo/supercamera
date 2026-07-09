#version 300 es
// 5x5 edge-preserving bilateral denoiser, fully unrolled.
//
// For each of the 25 taps the weight is the product of:
//   * a precomputed spatial Gaussian (depends only on tap offset), and
//   * a range Gaussian on the luma difference between the tap and the centre.
// Flat regions (skin, walls, sky) get heavy averaging while high-frequency
// edges are preserved because far-luma taps are down-weighted toward zero.
//
// The 25 spatial constants are baked in so the ALU only does the range term at
// runtime. Designed for a single-core Mali-G57 MP1 at 1080p / 33ms.

precision highp float;

in vec2 vTexCoord;
uniform sampler2D uTexture;
uniform vec2  uTexelSize;      // (1/width, 1/height)
uniform float uRangeSigma;     // colour edge sensitivity (e.g. 0.11)
out vec4 fragColor;

const float LUMA_R = 0.299;
const float LUMA_G = 0.587;
const float LUMA_B = 0.114;

float luma(vec3 c) {
    return LUMA_R * c.r + LUMA_G * c.g + LUMA_B * c.b;
}

void main() {
    vec3 centre = texture(uTexture, vTexCoord).rgb;
    float centreL = luma(centre);

    // Precomputed spatial weights for a 5x5 Gaussian, sigma_spatial ~= 1.6.
    // Row-major, symmetric. Values sum-normalised implicitly by the running
    // weight accumulator below, so absolute scale is irrelevant.
    const float s0 = 0.018316; // corner  (|dx|=2,|dy|=2)
    const float s1 = 0.082085; // edge    (|dx|=2,|dy|=1) / (|dx|=1,|dy|=2)
    const float s2 = 0.135335; // (|dx|=2,|dy|=0)/(|dx|=0,|dy|=2)
    const float s3 = 0.367879; // (|dx|=1,|dy|=1)
    const float s4 = 0.606531; // (|dx|=1,|dy|=0)/(|dx|=0,|dy|=1)
    const float s5 = 1.000000; // centre

    float rangeDiv = 1.0 / (2.0 * uRangeSigma * uRangeSigma);

    vec3  accum = vec3(0.0);
    float wsum  = 0.0;

    // Macro-free full unroll: 25 taps. Each block samples, computes the range
    // weight from the luma delta, multiplies by the spatial constant, and
    // accumulates. dx,dy given in texels.
    vec3 c; float l; float w;

    // ---- row dy=-2 ----
    c = texture(uTexture, vTexCoord + vec2(-2.0, -2.0) * uTexelSize).rgb; l = luma(c);
    w = s0 * exp(-(l - centreL) * (l - centreL) * rangeDiv); accum += c * w; wsum += w;
    c = texture(uTexture, vTexCoord + vec2(-1.0, -2.0) * uTexelSize).rgb; l = luma(c);
    w = s1 * exp(-(l - centreL) * (l - centreL) * rangeDiv); accum += c * w; wsum += w;
    c = texture(uTexture, vTexCoord + vec2( 0.0, -2.0) * uTexelSize).rgb; l = luma(c);
    w = s2 * exp(-(l - centreL) * (l - centreL) * rangeDiv); accum += c * w; wsum += w;
    c = texture(uTexture, vTexCoord + vec2( 1.0, -2.0) * uTexelSize).rgb; l = luma(c);
    w = s1 * exp(-(l - centreL) * (l - centreL) * rangeDiv); accum += c * w; wsum += w;
    c = texture(uTexture, vTexCoord + vec2( 2.0, -2.0) * uTexelSize).rgb; l = luma(c);
    w = s0 * exp(-(l - centreL) * (l - centreL) * rangeDiv); accum += c * w; wsum += w;

    // ---- row dy=-1 ----
    c = texture(uTexture, vTexCoord + vec2(-2.0, -1.0) * uTexelSize).rgb; l = luma(c);
    w = s1 * exp(-(l - centreL) * (l - centreL) * rangeDiv); accum += c * w; wsum += w;
    c = texture(uTexture, vTexCoord + vec2(-1.0, -1.0) * uTexelSize).rgb; l = luma(c);
    w = s3 * exp(-(l - centreL) * (l - centreL) * rangeDiv); accum += c * w; wsum += w;
    c = texture(uTexture, vTexCoord + vec2( 0.0, -1.0) * uTexelSize).rgb; l = luma(c);
    w = s4 * exp(-(l - centreL) * (l - centreL) * rangeDiv); accum += c * w; wsum += w;
    c = texture(uTexture, vTexCoord + vec2( 1.0, -1.0) * uTexelSize).rgb; l = luma(c);
    w = s3 * exp(-(l - centreL) * (l - centreL) * rangeDiv); accum += c * w; wsum += w;
    c = texture(uTexture, vTexCoord + vec2( 2.0, -1.0) * uTexelSize).rgb; l = luma(c);
    w = s1 * exp(-(l - centreL) * (l - centreL) * rangeDiv); accum += c * w; wsum += w;

    // ---- row dy=0 ----
    c = texture(uTexture, vTexCoord + vec2(-2.0,  0.0) * uTexelSize).rgb; l = luma(c);
    w = s2 * exp(-(l - centreL) * (l - centreL) * rangeDiv); accum += c * w; wsum += w;
    c = texture(uTexture, vTexCoord + vec2(-1.0,  0.0) * uTexelSize).rgb; l = luma(c);
    w = s4 * exp(-(l - centreL) * (l - centreL) * rangeDiv); accum += c * w; wsum += w;
    // centre tap
    w = s5; accum += centre * w; wsum += w;
    c = texture(uTexture, vTexCoord + vec2( 1.0,  0.0) * uTexelSize).rgb; l = luma(c);
    w = s4 * exp(-(l - centreL) * (l - centreL) * rangeDiv); accum += c * w; wsum += w;
    c = texture(uTexture, vTexCoord + vec2( 2.0,  0.0) * uTexelSize).rgb; l = luma(c);
    w = s2 * exp(-(l - centreL) * (l - centreL) * rangeDiv); accum += c * w; wsum += w;

    // ---- row dy=1 ----
    c = texture(uTexture, vTexCoord + vec2(-2.0,  1.0) * uTexelSize).rgb; l = luma(c);
    w = s1 * exp(-(l - centreL) * (l - centreL) * rangeDiv); accum += c * w; wsum += w;
    c = texture(uTexture, vTexCoord + vec2(-1.0,  1.0) * uTexelSize).rgb; l = luma(c);
    w = s3 * exp(-(l - centreL) * (l - centreL) * rangeDiv); accum += c * w; wsum += w;
    c = texture(uTexture, vTexCoord + vec2( 0.0,  1.0) * uTexelSize).rgb; l = luma(c);
    w = s4 * exp(-(l - centreL) * (l - centreL) * rangeDiv); accum += c * w; wsum += w;
    c = texture(uTexture, vTexCoord + vec2( 1.0,  1.0) * uTexelSize).rgb; l = luma(c);
    w = s3 * exp(-(l - centreL) * (l - centreL) * rangeDiv); accum += c * w; wsum += w;
    c = texture(uTexture, vTexCoord + vec2( 2.0,  1.0) * uTexelSize).rgb; l = luma(c);
    w = s1 * exp(-(l - centreL) * (l - centreL) * rangeDiv); accum += c * w; wsum += w;

    // ---- row dy=2 ----
    c = texture(uTexture, vTexCoord + vec2(-2.0,  2.0) * uTexelSize).rgb; l = luma(c);
    w = s0 * exp(-(l - centreL) * (l - centreL) * rangeDiv); accum += c * w; wsum += w;
    c = texture(uTexture, vTexCoord + vec2(-1.0,  2.0) * uTexelSize).rgb; l = luma(c);
    w = s1 * exp(-(l - centreL) * (l - centreL) * rangeDiv); accum += c * w; wsum += w;
    c = texture(uTexture, vTexCoord + vec2( 0.0,  2.0) * uTexelSize).rgb; l = luma(c);
    w = s2 * exp(-(l - centreL) * (l - centreL) * rangeDiv); accum += c * w; wsum += w;
    c = texture(uTexture, vTexCoord + vec2( 1.0,  2.0) * uTexelSize).rgb; l = luma(c);
    w = s1 * exp(-(l - centreL) * (l - centreL) * rangeDiv); accum += c * w; wsum += w;
    c = texture(uTexture, vTexCoord + vec2( 2.0,  2.0) * uTexelSize).rgb; l = luma(c);
    w = s0 * exp(-(l - centreL) * (l - centreL) * rangeDiv); accum += c * w; wsum += w;

    fragColor = vec4(accum / max(wsum, 1e-5), 1.0);
}
