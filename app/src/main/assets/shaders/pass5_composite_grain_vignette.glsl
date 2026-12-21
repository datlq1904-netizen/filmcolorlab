#version 300 es
precision highp float;

uniform sampler2D uBaseTex;       // Linear optics output
uniform sampler2D uBloomTex;      // Blurred highlights
uniform sampler2D uOriginalTex;   // Original input for Before/After comparison

uniform float uBloomStrength;     // Soft Pro-Mist / vintage lens glow
uniform float uHalationStrength;  // Red-orange analog emulsion reflection (Kodak/CineStill)
uniform float uGrainAmount;       // 0.0..1.0
uniform float uGrainSize;         // 1.0 (fine) .. 3.0 (coarse push-ISO)
uniform float uGrainSeed;         // Animated or per-frame seed
uniform float uVignetteStrength;  // 0.0..1.0
uniform float uVignetteFeather;   // 0.2..1.0
uniform vec2 uResolution;
uniform int uShowOriginal;        // 1 when user holds Before/After

in vec2 vTexCoord;
out vec4 fragColor;

// Fast 2D Simplex-like gradient noise for organic silver-halide grain
vec2 hash22(vec2 p) {
    p = vec2(dot(p, vec2(127.1, 311.7)), dot(p, vec2(269.5, 183.3)));
    return -1.0 + 2.0 * fract(sin(p) * 43758.5453123);
}

float organicNoise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    vec2 u = f * f * (3.0 - 2.0 * f);
    float a = dot(hash22(i + vec2(0.0, 0.0)), f - vec2(0.0, 0.0));
    float b = dot(hash22(i + vec2(1.0, 0.0)), f - vec2(1.0, 0.0));
    float c = dot(hash22(i + vec2(0.0, 1.0)), f - vec2(0.0, 1.0));
    float d = dot(hash22(i + vec2(1.0, 1.0)), f - vec2(1.0, 1.0));
    return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}

vec3 linearToSrgb(vec3 c) {
    c = clamp(c, 0.0, 1.0);
    bvec3 cutoff = lessThanEqual(c, vec3(0.0031308));
    vec3 low = c * 12.92;
    vec3 high = 1.055 * pow(c, vec3(1.0 / 2.4)) - 0.055;
    return mix(high, low, cutoff);
}

void main() {
    if (uShowOriginal == 1) {
        fragColor = vec4(texture(uOriginalTex, vTexCoord).rgb, 1.0);
        return;
    }

    vec3 color = texture(uBaseTex, vTexCoord).rgb;
    vec3 bloom = texture(uBloomTex, vTexCoord).rgb;

    // 1. Optical Bloom (Screen blend)
    if (uBloomStrength > 0.001) {
        vec3 b = bloom * uBloomStrength * 0.28;
        color = 1.0 - (1.0 - clamp(color, 0.0, 1.0)) * (1.0 - clamp(b, 0.0, 1.0));
    }

    // 2. Film Halation (Red-orange warm scatter around intense specular edges)
    if (uHalationStrength > 0.001) {
        vec3 halationTint = vec3(1.0, 0.24, 0.06);
        float bloomLuma = dot(bloom, vec3(0.2126, 0.7152, 0.0722));
        color += halationTint * bloomLuma * uHalationStrength * 0.22;
    }

    // 3. Natural Optical Vignette (cos^4 lens falloff approximation)
    if (uVignetteStrength > 0.001) {
        vec2 centered = (vTexCoord - 0.5) * vec2(uResolution.x / max(uResolution.y, 1.0), 1.0);
        float dist = length(centered);
        float vig = smoothstep(0.42, 0.42 + max(uVignetteFeather, 0.15) * 0.85, dist);
        color *= mix(1.0, 1.0 - uVignetteStrength * 0.75, vig);
    }

    // 4. Encode Linear -> Display sRGB
    vec3 srgb = linearToSrgb(color);

    // 5. Physical Resolution-Independent Luminance-Masked Silver Halide Grain (WYSIWYG Preview == Export)
    if (uGrainAmount > 0.001) {
        float luma = dot(srgb, vec3(0.2126, 0.7152, 0.0722));
        float lumaMask = smoothstep(0.02, 0.22, luma) * (1.0 - smoothstep(0.68, 0.98, luma));
        // Normalize grain scale to 1080p reference so exported 2560px photos match the live viewfinder grain size
        float resScale = min(uResolution.x, uResolution.y) / 1080.0;
        vec2 grainCoord = (vTexCoord * uResolution) / max(uGrainSize * max(resScale, 0.5), 0.85);
        float g1 = organicNoise(grainCoord + vec2(uGrainSeed * 17.3, uGrainSeed * 9.1));
        float g2 = organicNoise(grainCoord * 2.13 - vec2(uGrainSeed * 5.7, uGrainSeed * 13.4));
        float grain = (g1 * 0.65 + g2 * 0.35);
        srgb = clamp(srgb + vec3(grain * uGrainAmount * 0.085 * lumaMask), 0.0, 1.0);
    }

    fragColor = vec4(srgb, 1.0);
}
