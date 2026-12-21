#version 300 es
precision highp float;

uniform sampler2D uColorTex;
uniform float uThreshold; // Specular knee (~0.92)

in vec2 vTexCoord;
out vec4 fragColor;

void main() {
    vec3 c = texture(uColorTex, vTexCoord).rgb;
    float luma = dot(c, vec3(0.2126, 0.7152, 0.0722));
    // Extract only genuine intense specular highlights (lamps, sun reflections), not normal white surfaces
    float soft = smoothstep(uThreshold, uThreshold + 0.14, luma);
    fragColor = vec4(c * soft * soft, soft);
}
