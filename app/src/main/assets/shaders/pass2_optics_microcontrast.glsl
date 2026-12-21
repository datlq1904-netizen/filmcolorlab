#version 300 es
precision highp float;

uniform sampler2D uColorTex;
uniform sampler2D uDepthMaskTex;
uniform int uHasDepthMask;
uniform vec2 uTexelSize;

uniform float uMicroContrast; // Leica 3D Pop / Local Micro-Contrast
uniform float uClarityRadius; // Scaled cleanly to tight optical kernel (no blotchy halos)
uniform float uBokehStrength;
uniform float uOpticalDepthFalloff; // Subtle medium-format / full-frame lens peripheral depth falloff

in vec2 vTexCoord;
out vec4 fragColor;

float luma(vec3 c) {
    return dot(c, vec3(0.2126, 0.7152, 0.0722));
}

void main() {
    vec3 center = texture(uColorTex, vTexCoord).rgb;
    float centerLuma = luma(center);

    // 1. Tight 8-neighbor Edge-Preserving Optical Micro-Contrast + Subtle Lens Acutance
    // Keeps text, eyes, and fine textures razor-sharp with ZERO blotchy halos on monitors or skies
    vec2 step1 = uTexelSize * 1.35;
    vec2 step2 = uTexelSize * clamp(uClarityRadius * 0.14, 2.0, 4.5);

    vec3 n1 = texture(uColorTex, clamp(vTexCoord + vec2( step1.x, 0.0), 0.001, 0.999)).rgb;
    vec3 n2 = texture(uColorTex, clamp(vTexCoord + vec2(-step1.x, 0.0), 0.001, 0.999)).rgb;
    vec3 n3 = texture(uColorTex, clamp(vTexCoord + vec2(0.0,  step1.y), 0.001, 0.999)).rgb;
    vec3 n4 = texture(uColorTex, clamp(vTexCoord + vec2(0.0, -step1.y), 0.001, 0.999)).rgb;

    vec3 d1 = texture(uColorTex, clamp(vTexCoord + vec2( step2.x,  step2.y), 0.001, 0.999)).rgb;
    vec3 d2 = texture(uColorTex, clamp(vTexCoord + vec2(-step2.x,  step2.y), 0.001, 0.999)).rgb;
    vec3 d3 = texture(uColorTex, clamp(vTexCoord + vec2( step2.x, -step2.y), 0.001, 0.999)).rgb;
    vec3 d4 = texture(uColorTex, clamp(vTexCoord + vec2(-step2.x, -step2.y), 0.001, 0.999)).rgb;

    vec3 samples[8] = vec3[8](n1, n2, n3, n4, d1, d2, d3, d4);
    vec3 blurred = center;
    float wSum = 1.0;

    for (int i = 0; i < 8; i++) {
        float diff = abs(luma(samples[i]) - centerLuma);
        // Strong bilateral edge clamp prevents ringing/halos on sharp high-contrast edges
        float w = exp(-diff * diff * 32.0);
        blurred += samples[i] * w;
        wSum += w;
    }
    blurred /= max(wSum, 1e-4);

    // Subtle fine-detail acutance (keeps phone camera photos crisp) + brand micro-contrast
    float midtoneMask = smoothstep(0.04, 0.22, centerLuma) * (1.0 - smoothstep(0.80, 0.98, centerLuma));
    vec3 detail = clamp(center - blurred, vec3(-0.055), vec3(0.055));
    float strength = clamp(0.18 + uMicroContrast * 0.85, 0.0, 0.95);
    vec3 result = max(center + detail * strength * midtoneMask, vec3(0.0));

    // 2. Optional Portrait Depth of Field (Editor / Portrait Bokeh)
    if (uHasDepthMask == 1 && uBokehStrength > 0.01) {
        float fgMask = texture(uDepthMaskTex, vTexCoord).r;
        float blurFactor = (1.0 - smoothstep(0.25, 0.75, fgMask)) * uBokehStrength;
        if (blurFactor > 0.02) {
            const vec2 offsets[8] = vec2[8](
                vec2( 1.0,  0.0), vec2(-1.0,  0.0), vec2( 0.0,  1.0), vec2( 0.0, -1.0),
                vec2( 0.7,  0.7), vec2(-0.7,  0.7), vec2( 0.7, -0.7), vec2(-0.7, -0.7)
            );
            vec3 bokehAccum = vec3(0.0);
            float bWeight = 0.0;
            float bokehRad = blurFactor * 12.0;
            for (int i = 0; i < 8; i++) {
                vec2 uv = clamp(vTexCoord + offsets[i] * vec2(0.88, 1.0) * uTexelSize * bokehRad, 0.001, 0.999);
                vec3 s = texture(uColorTex, uv).rgb;
                float specW = 1.0 + smoothstep(0.70, 1.15, luma(s)) * 2.0;
                bokehAccum += s * specW;
                bWeight += specW;
            }
            result = mix(result, bokehAccum / max(bWeight, 1e-4), blurFactor);
        }
    }

    // 3. Subtle Medium-Format / Full-Frame Optical Depth Falloff (keeps center subject 100% razor-sharp)
    if (uOpticalDepthFalloff > 0.01) {
        float radial = length((vTexCoord - 0.5) * vec2(1.0, 1.15));
        float falloff = smoothstep(0.46, 0.92, radial) * uOpticalDepthFalloff;
        if (falloff > 0.01) {
            vec2 oStep = uTexelSize * (1.2 + falloff * 2.2);
            vec3 softEdge = (
                texture(uColorTex, clamp(vTexCoord + vec2( oStep.x,  oStep.y), 0.001, 0.999)).rgb +
                texture(uColorTex, clamp(vTexCoord + vec2(-oStep.x,  oStep.y), 0.001, 0.999)).rgb +
                texture(uColorTex, clamp(vTexCoord + vec2( oStep.x, -oStep.y), 0.001, 0.999)).rgb +
                texture(uColorTex, clamp(vTexCoord + vec2(-oStep.x, -oStep.y), 0.001, 0.999)).rgb
            ) * 0.25;
            result = mix(result, softEdge, clamp(falloff * 0.55, 0.0, 0.35));
        }
    }

    fragColor = vec4(result, 1.0);
}
