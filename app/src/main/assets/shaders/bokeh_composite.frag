#version 300 es
// Depth-of-field composite. Keeps the tracked subject sharp and blends toward a
// pre-blurred copy for everything outside a soft elliptical mask centred on the
// subject. This is an ROI bokeh driven by the tracker's bounding box -- not ML
// segmentation (the T606 has no NPU) -- but it gives a convincing "portrait"
// background separation that follows the locked subject.
//
// mask distance d is the normalised elliptical distance from the subject centre;
// smoothstep(uInner, uOuter, d) feathers the transition so there is no hard edge
// between the sharp subject and the blurred background.
precision highp float;

in vec2 vTexCoord;
uniform sampler2D uSharp;
uniform sampler2D uBlur;
uniform vec2  uSubjectCenter;   // output-space centre of the subject (0..1)
uniform vec2  uSubjectRadius;   // elliptical half-extents (0..1)
uniform float uInner;           // d below this -> fully sharp
uniform float uOuter;           // d above this -> fully blurred
uniform float uStrength;        // 0..1 overall blend amount
out vec4 fragColor;

void main() {
    vec3 sharp = texture(uSharp, vTexCoord).rgb;
    vec3 blur  = texture(uBlur, vTexCoord).rgb;

    vec2 delta = (vTexCoord - uSubjectCenter) / max(uSubjectRadius, vec2(1e-3));
    float dist = length(delta);

    float mask = smoothstep(uInner, uOuter, dist) * clamp(uStrength, 0.0, 1.0);
    fragColor = vec4(mix(sharp, blur, mask), 1.0);
}
