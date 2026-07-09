#version 300 es
// Separable 9-tap Gaussian blur. Run twice (horizontal then vertical) with
// uOffset = direction * radius (in UV units). Weights are a normalised Gaussian
// (sigma ~ 2.0) that sum to 1.0, so the pass is energy-preserving. Kept cheap
// enough to run on a half-resolution target within the 33ms frame budget of the
// single-core Mali-G57 MP1.
precision highp float;

in vec2 vTexCoord;
uniform sampler2D uTexture;
uniform vec2 uOffset;      // direction (1,0) or (0,1) already scaled by radius
out vec4 fragColor;

void main() {
    vec3 c = texture(uTexture, vTexCoord).rgb * 0.227027;
    c += texture(uTexture, vTexCoord + uOffset * 1.0).rgb * 0.194594;
    c += texture(uTexture, vTexCoord - uOffset * 1.0).rgb * 0.194594;
    c += texture(uTexture, vTexCoord + uOffset * 2.0).rgb * 0.121622;
    c += texture(uTexture, vTexCoord - uOffset * 2.0).rgb * 0.121622;
    c += texture(uTexture, vTexCoord + uOffset * 3.0).rgb * 0.054054;
    c += texture(uTexture, vTexCoord - uOffset * 3.0).rgb * 0.054054;
    c += texture(uTexture, vTexCoord + uOffset * 4.0).rgb * 0.016216;
    c += texture(uTexture, vTexCoord - uOffset * 4.0).rgb * 0.016216;
    fragColor = vec4(c, 1.0);
}
