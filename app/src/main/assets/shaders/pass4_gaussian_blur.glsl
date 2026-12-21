#version 300 es
precision highp float;

uniform sampler2D uInputTex;
uniform vec2 uDirection; // (texelX, 0) for horizontal, (0, texelY) for vertical

in vec2 vTexCoord;
out vec4 fragColor;

void main() {
    // 9-tap separable Gaussian kernel
    const float weights[5] = float[5](0.227027, 0.1945946, 0.1216216, 0.054054, 0.016216);
    vec3 sum = texture(uInputTex, vTexCoord).rgb * weights[0];
    for (int i = 1; i < 5; i++) {
        vec2 offset = uDirection * float(i) * 2.2;
        sum += texture(uInputTex, clamp(vTexCoord + offset, 0.001, 0.999)).rgb * weights[i];
        sum += texture(uInputTex, clamp(vTexCoord - offset, 0.001, 0.999)).rgb * weights[i];
    }
    fragColor = vec4(sum, 1.0);
}
