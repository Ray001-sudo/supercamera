#version 300 es
// Cinematic 3D LUT + procedural film grain, single pass.
//
// LUT layout: a 512x512 RGBA texture encoding a 64x64x64 colour cube as an 8x8
// grid of 64x64 blue slices (the classic "square PNG LUT" format). We bilinearly
// interpolate between the two neighbouring blue slices so banding is avoided.
//
// Grain: a hash-based pseudo-random value per pixel, animated with uTime and
// scaled by luminance so shadows grain more than highlights (mimics real film /
// sensor read noise) and any residual compression blockiness is dithered away.

precision highp float;

in vec2 vTexCoord;
uniform sampler2D uTexture;    // stylised/denoised frame
uniform sampler2D uLut;        // 512x512 LUT
uniform float uLutStrength;    // 0..1 blend of graded vs original
uniform float uGrainAmount;    // 0..~0.12
uniform float uTime;           // seconds, for grain animation
out vec4 fragColor;

const float LUT_SIZE  = 64.0;
const float GRID      = 8.0;    // sqrt(LUT_SIZE)
const float TEX       = 512.0;  // GRID * LUT_SIZE
const float CELL      = 1.0 / GRID;        // 0.125, size of one slice in UV
const float HALF_TEXEL = 0.5 / TEX;

vec3 applyLut(vec3 color) {
    color = clamp(color, 0.0, 1.0);
    float blue = color.b * (LUT_SIZE - 1.0);

    float sliceLo = floor(blue);
    float sliceHi = ceil(blue);
    float f = fract(blue);

    // Position of low slice cell in the 8x8 grid.
    vec2 q1;
    q1.y = floor(sliceLo / GRID);
    q1.x = sliceLo - q1.y * GRID;
    vec2 q2;
    q2.y = floor(sliceHi / GRID);
    q2.x = sliceHi - q2.y * GRID;

    float inset = CELL - 1.0 / TEX;   // keep the R/G ramp inside the cell borders

    vec2 uv1;
    uv1.x = q1.x * CELL + HALF_TEXEL + inset * color.r;
    uv1.y = q1.y * CELL + HALF_TEXEL + inset * color.g;
    vec2 uv2;
    uv2.x = q2.x * CELL + HALF_TEXEL + inset * color.r;
    uv2.y = q2.y * CELL + HALF_TEXEL + inset * color.g;

    vec3 g1 = texture(uLut, uv1).rgb;
    vec3 g2 = texture(uLut, uv2).rgb;
    return mix(g1, g2, f);
}

// High-frequency hash noise in [0,1). Cheap, no texture fetch.
float hash(vec2 p) {
    p = fract(p * vec2(443.897, 441.423));
    p += dot(p, p.yx + 19.19);
    return fract((p.x + p.y) * p.x);
}

void main() {
    vec3 src = texture(uTexture, vTexCoord).rgb;

    vec3 graded = applyLut(src);
    vec3 color = mix(src, graded, uLutStrength);

    // Animated grain seed: pixel position jittered by time.
    vec2 seed = gl_FragCoord.xy + vec2(uTime * 71.0, uTime * 113.0);
    float n = hash(seed) - 0.5;   // centred noise in [-0.5, 0.5]

    // Luminance-weighted so darks are noisier than lights.
    float l = dot(color, vec3(0.299, 0.587, 0.114));
    float weight = mix(1.0, 0.25, l);
    color += n * uGrainAmount * weight;

    fragColor = vec4(clamp(color, 0.0, 1.0), 1.0);
}
