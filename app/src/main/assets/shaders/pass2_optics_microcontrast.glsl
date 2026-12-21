#version 300 es
precision highp float;

uniform sampler2D uColorTex;
uniform sampler2D uDepthMaskTex; // ML Kit Subject Segmentation foreground mask (1=subject, 0=bg)
uniform int uHasDepthMask;
uniform vec2 uTexelSize;

uniform float uMicroContrast; // Leica 3D Pop / Clarity (-0.5..+1.0)
uniform float uClarityRadius; // Large radius local contrast (e.g. 20..40px scaled)
uniform float uBokehStrength; // 0.0..1.0 portrait background blur

in vec2 vTexCoord;
out vec4 fragColor;

float luma(vec3 c) {
    return dot(c, vec3(0.2126, 0.7152, 0.0722));
}

void main() {
    vec3 center = texture(uColorTex, vTexCoord).rgb;
    float centerLuma = luma(center);

    // 1. Bilateral-guided Large-Radius Local Micro-Contrast (Leica 3D Pop without artificial halos)
    vec3 blurred = vec3(0.0);
    float weightSum = 0.0;

    // 12-tap Vogel-disk sparse sampling at large radius for 60fps real-time performance
    const vec2 offsets[12] = vec2[12](
        vec2( 0.24,  0.00), vec2(-0.18,  0.29), vec2(-0.08, -0.43),
        vec2( 0.42,  0.34), vec2(-0.62,  0.04), vec2( 0.45, -0.54),
        vec2( 0.02,  0.76), vec2(-0.62, -0.53), vec2( 0.86, -0.10),
        vec2(-0.56,  0.75), vec2(-0.12, -0.98), vec2( 0.78,  0.62)
    );

    float radius = max(uClarityRadius, 8.0);
    for (int i = 0; i < 12; i++) {
        vec2 uv = clamp(vTexCoord + offsets[i] * uTexelSize * radius, 0.001, 0.999);
        vec3 s = texture(uColorTex, uv).rgb;
        float diff = abs(luma(s) - centerLuma);
        // Edge-preserving bilateral weight prevents bright halos on high-contrast edges
        float w = exp(-diff * diff * 18.0);
        blurred += s * w;
        weightSum += w;
    }
    blurred /= max(weightSum, 1e-4);

    // Apply micro-contrast primarily in midtones for organic 3D sculptural pop
    float midtoneMask = smoothstep(0.02, 0.25, centerLuma) * (1.0 - smoothstep(0.75, 0.98, centerLuma));
    vec3 detail = center - blurred;
    vec3 result = max(center + detail * uMicroContrast * 1.15 * midtoneMask, vec3(0.0));

    // 2. Optional Portrait Depth of Field (Optical disc bokeh with slight cat's-eye oval feel)
    if (uHasDepthMask == 1 && uBokehStrength > 0.01) {
        float fgMask = texture(uDepthMaskTex, vTexCoord).r;
        float blurFactor = (1.0 - smoothstep(0.25, 0.75, fgMask)) * uBokehStrength;
        if (blurFactor > 0.02) {
            vec3 bokehAccum = vec3(0.0);
            float bWeight = 0.0;
            float bokehRad = blurFactor * 14.0;
            for (int i = 0; i < 12; i++) {
                // Slight anamorphic/vintage oval bokeh aspect (0.85, 1.0)
                vec2 oval = offsets[i] * vec2(0.88, 1.0);
                vec2 uv = clamp(vTexCoord + oval * uTexelSize * bokehRad, 0.001, 0.999);
                vec3 s = texture(uColorTex, uv).rgb;
                // Highlight bokeh weighting so bright specular orbs stay creamy & round
                float specW = 1.0 + smoothstep(0.65, 1.2, luma(s)) * 2.5;
                bokehAccum += s * specW;
                bWeight += specW;
            }
            vec3 bokehColor = bokehAccum / max(bWeight, 1e-4);
            result = mix(result, bokehColor, blurFactor);
        }
    }

    fragColor = vec4(result, 1.0);
}
