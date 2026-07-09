#version 300 es
// Resolves the camera's external OES texture into an ordinary RGBA FBO, applying
// the SurfaceTexture transform (done in the vertex stage) so downstream passes
// can use a plain sampler2D. This is the only stage that touches samplerExternalOES.
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;

in vec2 vTexCoord;
uniform samplerExternalOES uOesTexture;
out vec4 fragColor;

void main() {
    fragColor = texture(uOesTexture, vTexCoord);
}
