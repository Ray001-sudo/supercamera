#version 300 es
// Trivial copy of a sampler2D (used for the OES->RGBA resolve into an FBO and
// for the final blit to the display/encoder surfaces).
precision highp float;

in vec2 vTexCoord;
uniform sampler2D uTexture;
out vec4 fragColor;

void main() {
    fragColor = texture(uTexture, vTexCoord);
}
