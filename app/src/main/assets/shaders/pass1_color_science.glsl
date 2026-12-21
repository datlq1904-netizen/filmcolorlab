#version 300 es
#extension GL_OES_EGL_image_external_essl3 : enable
precision highp float;
precision highp sampler3D;

// Switch between OES camera stream and standard 2D bitmap texture via compile-time define
#ifdef USE_OES_TEXTURE
uniform samplerExternalOES uInputTex;
#else
uniform sampler2D uInputTex;
#endif

uniform sampler3D uLutTex;
uniform int uHasLut;
uniform float uLutSize;
uniform float uIntensity; // 0.0..1.0 preset mix

// Exposure, Contrast & WB
uniform float uExposureEv;      // -3.0..+3.0
uniform float uContrast;        // -1.0..+1.0
uniform float uHighlights;      // -1.0..+1.0
uniform float uShadows;         // -1.0..+1.0
uniform float uWhites;          // -1.0..+1.0
uniform float uBlacks;          // -1.0..+1.0
uniform float uTempShift;       // -1.0..+1.0 (Kelvin warmth)
uniform float uTintShift;       // -1.0..+1.0 (Green/Magenta)
uniform vec2 uFujiWbShift;      // (R shift -9..+9, B shift -9..+9)

// Brand Color Science Matrix & Curves
uniform mat3 uColorMatrix;
// 8 hue bands: Red, Orange, Yellow, Green, Aqua, Blue, Purple, Magenta
// vec3(hueShiftDeg/360, satShift, lumShift)
uniform vec3 uHslBands[8];

// Filmic Tone Curve & Brand Parameters
uniform float uHighlightTone;   // Fuji -2..+4
uniform float uShadowTone;      // Fuji -2..+4
uniform float uBlacksLift;      // Eterna / Portra lifted blacks (0.0..0.08)
uniform float uFilmicShoulder;  // Highlight roll-off softness
uniform float uFilmicToe;       // Shadow compression
uniform vec3 uShadowTint;       // Split-tone RGB in shadows (Cross Process / Classic Chrome / Portra)
uniform vec3 uHighlightTint;    // Split-tone RGB in highlights
uniform float uDynamicRange;    // 0.0 (punchy CCD/slide) .. 1.0 (15-16 stop Hasselblad X2D / Leica M11 DR)
uniform float uColorDensity;    // Deepens luminance on saturated colors (Leica/Kodak)
uniform float uColorChrome;     // Fuji Color Chrome Effect (deepens red/orange/yellow)
uniform float uColorChromeBlue; // Fuji Color Chrome FX Blue (deepens sky/cyan/blue)
uniform int uIsMonochrome;      // 1 for Acros / Leica Mono / Tri-X / Hi-Contrast B&W
uniform vec3 uMonoChannelMix;   // RGB weights for B&W conversion

in vec2 vTexCoord;
out vec4 fragColor;

// --- Color Space Helpers (sRGB <-> Linear Display P3 / Rec.709 working space) ---
vec3 srgbToLinear(vec3 c) {
    bvec3 cutoff = lessThanEqual(c, vec3(0.04045));
    vec3 low = c / 12.92;
    vec3 high = pow(max(c + 0.055, vec3(0.0)) / 1.055, vec3(2.4));
    return mix(high, low, cutoff);
}

vec3 linearToSrgb(vec3 c) {
    c = max(c, vec3(0.0));
    bvec3 cutoff = lessThanEqual(c, vec3(0.0031308));
    vec3 low = c * 12.92;
    vec3 high = 1.055 * pow(c, vec3(1.0 / 2.4)) - 0.055;
    return mix(high, low, cutoff);
}

float luminance(vec3 c) {
    return dot(c, vec3(0.2126, 0.7152, 0.0722));
}

vec3 rgbToHsl(vec3 c) {
    float maxC = max(c.r, max(c.g, c.b));
    float minC = min(c.r, min(c.g, c.b));
    float l = 0.5 * (maxC + minC);
    float d = maxC - minC;
    float s = 0.0;
    float h = 0.0;
    if (d > 1e-5) {
        s = (l < 0.5) ? (d / max(maxC + minC, 1e-5)) : (d / max(2.0 - maxC - minC, 1e-5));
        if (maxC == c.r) {
            h = (c.g - c.b) / d + (c.g < c.b ? 6.0 : 0.0);
        } else if (maxC == c.g) {
            h = (c.b - c.r) / d + 2.0;
        } else {
            h = (c.r - c.g) / d + 4.0;
        }
        h /= 6.0;
    }
    return vec3(h, s, l);
}

float hue2rgb(float p, float q, float t) {
    if (t < 0.0) t += 1.0;
    if (t > 1.0) t -= 1.0;
    if (t < 1.0 / 6.0) return p + (q - p) * 6.0 * t;
    if (t < 0.5) return q;
    if (t < 2.0 / 3.0) return p + (q - p) * (2.0 / 3.0 - t) * 6.0;
    return p;
}

vec3 hslToRgb(vec3 hsl) {
    float h = fract(hsl.x);
    float s = clamp(hsl.y, 0.0, 1.0);
    float l = clamp(hsl.z, 0.0, 1.0);
    if (s < 1e-5) return vec3(l);
    float q = (l < 0.5) ? (l * (1.0 + s)) : (l + s - l * s);
    float p = 2.0 * l - q;
    return vec3(
        hue2rgb(p, q, h + 1.0 / 3.0),
        hue2rgb(p, q, h),
        hue2rgb(p, q, h - 1.0 / 3.0)
    );
}

// --- Tetrahedral 3D LUT Interpolation (higher accuracy than trilinear for skin tones) ---
vec3 sampleLutTetrahedral(vec3 color) {
    vec3 scaled = clamp(color, 0.0, 1.0) * (uLutSize - 1.0);
    vec3 base = floor(scaled);
    vec3 f = scaled - base;

    float invSize = 1.0 / uLutSize;
    vec3 uv000 = (base + 0.5) * invSize;
    vec3 stepUv = vec3(invSize);

    vec3 c000 = texture(uLutTex, uv000).rgb;
    vec3 c111 = texture(uLutTex, uv000 + stepUv).rgb;
    vec3 c1, c2;

    if (f.r > f.g) {
        if (f.g > f.b) {
            c1 = texture(uLutTex, uv000 + vec3(stepUv.x, 0.0, 0.0)).rgb;
            c2 = texture(uLutTex, uv000 + vec3(stepUv.x, stepUv.y, 0.0)).rgb;
            return (1.0 - f.r) * c000 + (f.r - f.g) * c1 + (f.g - f.b) * c2 + f.b * c111;
        } else if (f.r > f.b) {
            c1 = texture(uLutTex, uv000 + vec3(stepUv.x, 0.0, 0.0)).rgb;
            c2 = texture(uLutTex, uv000 + vec3(stepUv.x, 0.0, stepUv.z)).rgb;
            return (1.0 - f.r) * c000 + (f.r - f.b) * c1 + (f.b - f.g) * c2 + f.g * c111;
        } else {
            c1 = texture(uLutTex, uv000 + vec3(0.0, 0.0, stepUv.z)).rgb;
            c2 = texture(uLutTex, uv000 + vec3(stepUv.x, 0.0, stepUv.z)).rgb;
            return (1.0 - f.b) * c000 + (f.b - f.r) * c1 + (f.r - f.g) * c2 + f.g * c111;
        }
    } else {
        if (f.b > f.g) {
            c1 = texture(uLutTex, uv000 + vec3(0.0, 0.0, stepUv.z)).rgb;
            c2 = texture(uLutTex, uv000 + vec3(0.0, stepUv.y, stepUv.z)).rgb;
            return (1.0 - f.b) * c000 + (f.b - f.g) * c1 + (f.g - f.r) * c2 + f.r * c111;
        } else if (f.b > f.r) {
            c1 = texture(uLutTex, uv000 + vec3(0.0, stepUv.y, 0.0)).rgb;
            c2 = texture(uLutTex, uv000 + vec3(0.0, stepUv.y, stepUv.z)).rgb;
            return (1.0 - f.g) * c000 + (f.g - f.b) * c1 + (f.b - f.r) * c2 + f.r * c111;
        } else {
            c1 = texture(uLutTex, uv000 + vec3(0.0, stepUv.y, 0.0)).rgb;
            c2 = texture(uLutTex, uv000 + vec3(stepUv.x, stepUv.y, 0.0)).rgb;
            return (1.0 - f.g) * c000 + (f.g - f.r) * c1 + (f.r - f.b) * c2 + f.b * c111;
        }
    }
}

// --- Normalized Display-Referred Filmic S-Curve (True Highlight Roll-Off, Zero Muddy Whites) ---
vec3 filmicRaw(vec3 x, float a, float b, float c, float d, float e) {
    return (x * (a * x + b)) / (x * (c * x + d) + e);
}

vec3 filmicToneCurve(vec3 x) {
    // Boost exposure slightly into filmic shoulder then normalize so 1.0 maps cleanly to 1.0
    float shoulder = clamp(uFilmicShoulder, 0.0, 1.0);
    float toe = clamp(uFilmicToe, 0.0, 1.0);
    float a = 2.51;
    float b = 0.06 + (1.0 - toe) * 0.05;
    float c = 2.43;
    float d = 0.54 + shoulder * 0.22;
    float e = 0.10 + toe * 0.04;

    // Pre-gain keeps midtones & skin tones airy and luminous while rolling off highlights smoothly
    float preGain = 1.32 + shoulder * 0.22;
    vec3 num = filmicRaw(x * preGain, a, b, c, d, e);
    vec3 whiteScale = max(filmicRaw(vec3(preGain), a, b, c, d, e), vec3(1e-4));
    return clamp(num / whiteScale, 0.0, 1.0);
}

// --- 8-Band Smooth HSL Adjustment ---
vec3 applyHslCurves(vec3 srgb) {
    vec3 hsl = rgbToHsl(srgb);
    // Band centers in [0..1]: R(0), O(0.083), Y(0.167), G(0.333), A(0.50), B(0.667), P(0.778), M(0.889)
    float centers[8] = float[8](0.0, 0.083, 0.167, 0.333, 0.50, 0.667, 0.778, 0.889);
    vec3 accum = vec3(0.0);
    float wSum = 0.0;

    for (int i = 0; i < 8; i++) {
        float dist = abs(hsl.x - centers[i]);
        dist = min(dist, 1.0 - dist);
        float w = exp(-dist * dist * 58.0);
        accum += uHslBands[i] * w;
        wSum += w;
    }
    vec3 delta = (wSum > 1e-4) ? (accum / wSum) : vec3(0.0);

    // Mask by saturation so neutrals don't get tinted
    float satMask = smoothstep(0.08, 0.28, hsl.y);
    hsl.x = fract(hsl.x + delta.x * satMask);
    hsl.y = clamp(hsl.y * (1.0 + delta.y), 0.0, 1.0);
    hsl.z = clamp(hsl.z + delta.z * 0.25 * satMask, 0.0, 1.0);
    return hslToRgb(hsl);
}

void main() {
    vec3 rawSrgb = texture(uInputTex, vTexCoord).rgb;
    vec3 linear = srgbToLinear(rawSrgb);
    vec3 origLinear = linear;

    // 1. Exposure with +0.28 EV luminous film metering (keeps faces & midtones bright and flattering)
    linear *= exp2(uExposureEv + 0.38);

    // 2. White Balance (Kelvin warmth + Tint + Fuji R/B shift)
    vec3 wbGain = vec3(
        1.0 + uTempShift * 0.18 + uFujiWbShift.x * 0.018,
        1.0 - uTintShift * 0.14,
        1.0 - uTempShift * 0.18 + uFujiWbShift.y * 0.018
    );
    linear *= max(wbGain, vec3(0.2));

    // 3. Brand 3x3 Color Matrix (spectral sensitivity emulation)
    linear = max(uColorMatrix * linear, vec3(0.0));

    // 3b. Sensor Dynamic Range Emulation (Hasselblad 16-bit / Leica M11 15-stop open shadows & highlight protection)
    float drCenter = uDynamicRange - 0.45;
    if (abs(drCenter) > 0.01) {
        float drLuma = luminance(linear);
        float drShadowW = 1.0 - smoothstep(0.0, 0.34, drLuma);
        float drHighW = smoothstep(0.58, 1.05, drLuma);
        linear *= (1.0 + drCenter * 0.32 * drShadowW);
        linear *= (1.0 - drCenter * 0.14 * drHighW);
    }

    // 4. Highlights / Shadows / Whites / Blacks recovery in linear space
    float luma = luminance(linear);
    float shadowMask = 1.0 - smoothstep(0.0, 0.38, luma);
    float highlightMask = smoothstep(0.45, 1.0, luma);

    // Combine user sliders with Fuji Highlight/Shadow Tone (-2..+4)
    float shadowAdj = uShadows - (uShadowTone * 0.042);
    float highlightAdj = uHighlights + (uHighlightTone * 0.06);

    linear *= (1.0 + shadowAdj * 0.38 * shadowMask);
    linear *= (1.0 + highlightAdj * 0.45 * highlightMask);
    linear += vec3(uBlacks * 0.05) * shadowMask;
    linear *= (1.0 + uWhites * 0.25 * smoothstep(0.7, 1.2, luma));

    // 5. Filmic Tone Curve (soft highlight roll-off, no hard clipping)
    vec3 filmic = filmicToneCurve(max(linear, vec3(0.0)));
    // Blend gentle filmic roll-off while preserving linear midtone integrity
    linear = mix(clamp(linear, 0.0, 1.0), filmic, 0.42);

    // 6. Contrast pivot around 18% middle gray
    float contrastFactor = 1.0 + uContrast * 0.48;
    linear = max((linear - 0.14) * contrastFactor + 0.14, vec3(0.0));

    // 6b. Optical Split-Toning (Shadow/Highlight color shift for Cross Process, Classic Chrome, Portra)
    float postLuma = luminance(linear);
    float stShadowW = 1.0 - smoothstep(0.05, 0.45, postLuma);
    float stHighW = smoothstep(0.50, 0.95, postLuma);
    linear = max(linear + uShadowTint * stShadowW + uHighlightTint * stHighW, vec3(0.0));

    // 7. Lifted blacks (Eterna / Portra / Classic Negative look)
    linear = linear * (1.0 - uBlacksLift) + vec3(uBlacksLift);

    // 8. Convert to perceptual sRGB for HSL, Color Chrome, Color Density & 3D LUT
    vec3 graded = linearToSrgb(linear);

    if (uIsMonochrome == 1) {
        float bw = dot(graded, uMonoChannelMix);
        // Subtle S-curve punch for Monochrome profiles
        bw = clamp(bw, 0.0, 1.0);
        graded = vec3(bw);
    } else {
        graded = applyHslCurves(graded);

        // Color Density & Fujifilm Color Chrome Effect (deepen luminance on rich chromas)
        vec3 hsl = rgbToHsl(graded);
        float richColorMask = smoothstep(0.35, 0.90, hsl.y) * smoothstep(0.15, 0.85, hsl.z);
        float warmHueMask = 1.0 - smoothstep(0.0, 0.18, min(hsl.x, 1.0 - hsl.x));
        float blueHueMask = 1.0 - smoothstep(0.0, 0.14, abs(hsl.x - 0.60));

        float darken = richColorMask * (
            uColorDensity * 0.08 +
            uColorChrome * 0.10 * warmHueMask +
            uColorChromeBlue * 0.12 * blueHueMask
        );
        hsl.z = clamp(hsl.z * (1.0 - darken), 0.0, 1.0);
        graded = hslToRgb(hsl);
    }

    // 8b. SOOC Fujifilm-style Smart Vibrance & Clean Clarity Pop (social-media ready, protects skin tones)
    if (uIsMonochrome == 0) {
        float maxCh = max(graded.r, max(graded.g, graded.b));
        float minCh = min(graded.r, min(graded.g, graded.b));
        float curSat = maxCh - minCh;
        float vibAmt = 0.14 * (1.0 - smoothstep(0.35, 0.85, curSat));
        float gLuma = dot(graded, vec3(0.2126, 0.7152, 0.0722));
        graded = clamp(mix(vec3(gLuma), graded, 1.0 + vibAmt), 0.0, 1.0);
        // Subtle luminous lift in upper midtones for clean, airy portrait glow
        graded = mix(graded, pow(max(graded, vec3(0.0)), vec3(0.94)), 0.45);
    }

    // 9. Optional 3D LUT (.cube) Tetrahedral Interpolation
    if (uHasLut == 1 && uLutSize > 1.0) {
        graded = sampleLutTetrahedral(graded);
    }

    // 10. Blend with original by user Intensity slider (0..1) and output Linear RGB to FBO
    vec3 finalLinear = mix(origLinear, srgbToLinear(graded), clamp(uIntensity, 0.0, 1.0));
    fragColor = vec4(finalLinear, 1.0);
}
