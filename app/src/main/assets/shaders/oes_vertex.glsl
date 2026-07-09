#version 300 es
// Full-screen quad vertex shader. Applies the SurfaceTexture transform matrix
// to the incoming OES texture coordinates and the PTZ crop matrix to the
// position, so pan/tilt/zoom is a zero-cost vertex-stage operation.

layout(location = 0) in vec4 aPosition;   // clip-space quad (-1..1)
layout(location = 1) in vec4 aTexCoord;   // 0..1 texcoords in .xy

uniform mat4 uTexMatrix;   // from SurfaceTexture.getTransformMatrix
uniform mat4 uPtzMatrix;   // virtual pan/tilt/zoom crop, applied in texcoord space

out vec2 vTexCoord;

void main() {
    gl_Position = aPosition;
    // Apply PTZ then the OES transform. PTZ operates around the (0.5,0.5) centre
    // which is baked into uPtzMatrix on the CPU side.
    vec4 ptz = uPtzMatrix * vec4(aTexCoord.xy, 0.0, 1.0);
    vTexCoord = (uTexMatrix * vec4(ptz.xy, 0.0, 1.0)).xy;
}
