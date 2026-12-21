#version 300 es
precision highp float;

uniform sampler2D uColorTex;
uniform float uThreshold; // Default 0.82..0.88

in vec2 vTexCoord;
out vec4 fragColor;

void main() {
    vec3 c = texture(uColorTex, vTexCoord).rgb;
    float luma = dot(c, vec3(0.2126, 0.7152, 0.0722));
    // Soft knee highlight extraction
    float soft = smoothstep(uThreshold - 0.08, uThreshold + 0.15, luma);
    vec3 bright = c * soft;
    fragColor = vec4(bright, soft);
}
