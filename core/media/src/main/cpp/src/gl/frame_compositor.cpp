#include "gl/frame_compositor.h"

#include <EGL/eglext.h>
#include <GLES2/gl2ext.h>

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <fstream>
#include <vector>

#include "plan/lut_loader.h"

namespace nexo::edit {
namespace {

constexpr EGLint kEglRecordableAndroid = 0x3142;

const char* kOesVertexShader = R"(#version 300 es
layout(location = 0) in vec2 aPos;
layout(location = 1) in vec2 aTexCoord;
uniform mat4 uTransform;
out vec2 vFrameUv;
void main() {
    gl_Position = uTransform * vec4(aPos, 0.0, 1.0);
    vFrameUv = aTexCoord;
}
)";

const char* kOesFragmentShader = R"(#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
in vec2 vFrameUv;
uniform samplerExternalOES uTex;
uniform sampler2D uLutTex;
uniform mat4 uStMatrix;
uniform vec4 uCropRect; // left, top, right, bottom
uniform vec2 uTexelStep;
uniform float uBrightness;
uniform float uContrast;
uniform float uSaturation;
uniform float uVibrance;
uniform float uExposure;
uniform float uHighlights;
uniform float uShadows;
uniform float uWhites;
uniform float uBlacks;
uniform float uTemperature;
uniform float uTint;
uniform float uVignette;
uniform float uFade;
uniform float uSharpen;
uniform float uGrain;
uniform vec4 uWheelShadow; // rgb + luma
uniform vec4 uWheelMid;
uniform vec4 uWheelHigh;
uniform sampler2D uCurveLutTex;
uniform int uHasCurveLut;
uniform int uLutSize;
uniform float uLutIntensity;
uniform int uFilterPreset;
uniform float uFilterIntensity;
uniform float uAlpha;
uniform int uTransKind; // 0=NONE,1=CROSSFADE,2=DIP_BLACK,3=DIP_WHITE,4=WIPE_LEFT,5=WIPE_RIGHT,6=WIPE_UP,7=WIPE_DOWN,8=CIRCLE_REVEAL,9=HEART_REVEAL,10=BLUR_DISSOLVE,11=GLITCH_FLASH,12=LIGHT_FLASH,13=SPLIT_OPEN,14=SPLIT_CLOSE
uniform float uTransProgress;
uniform int uEffIds[4]; // 0=NONE, 1..25 matching BuiltInEditCatalog.videoEffects
uniform vec4 uEffInts;
uniform vec4 uEffTimes;
uniform float uEffectTimeSec;
uniform int uMaskShape; // 0=NONE, 1=LINEAR, 2=MIRROR, 3=CIRCLE, 4=RECT, 5=HEART, 6=STAR, 7=SPLIT, 8=FILMSTRIP
uniform vec4 uMaskRect; // cx, cy, w, h
uniform float uMaskCornerRadius;
uniform float uMaskRotationRad;
uniform float uMaskFeather;
uniform int uMaskInvert;
uniform int uChromaEnabled;
uniform vec3 uChromaKey;
uniform float uChromaStrength;
uniform float uChromaShadow;
uniform float uChromaSpill;
out vec4 fragColor;

float hash12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

vec4 sampleOes(vec2 frameUv) {
    vec2 c = clamp(frameUv, vec2(0.0), vec2(1.0));
    vec2 cropped = vec2(mix(uCropRect.x, uCropRect.z, c.x), mix(uCropRect.y, uCropRect.w, c.y));
    vec2 stUv = (uStMatrix * vec4(cropped, 0.0, 1.0)).xy;
    return texture(uTex, stUv);
}

vec3 sampleLutAtlas(vec3 color, int lutN) {
    float n = float(lutN);
    float maxIdx = n - 1.0;
    float atlasW = n * n;
    vec3 cl = clamp(color, vec3(0.0), vec3(1.0));
    float bSlice = cl.b * maxIdx;
    float b0 = floor(bSlice);
    float b1 = min(b0 + 1.0, maxIdx);
    float bf = bSlice - b0;
    float u0 = (b0 * n + cl.r * maxIdx + 0.5) / atlasW;
    float u1 = (b1 * n + cl.r * maxIdx + 0.5) / atlasW;
    float v = (cl.g * maxIdx + 0.5) / n;
    vec3 c0 = texture(uLutTex, vec2(u0, v)).rgb;
    vec3 c1 = texture(uLutTex, vec2(u1, v)).rgb;
    return mix(c0, c1, bf);
}

vec3 applyPreset(vec3 c, int preset) {
    float l = dot(c, vec3(0.299, 0.587, 0.114));
    if (preset == 1) return clamp(vec3(c.r * 1.10 + 0.02, c.g * 1.02, c.b * 0.90), 0.0, 1.0); // WARM
    if (preset == 2) return clamp(vec3(c.r * 0.92, c.g * 1.01, c.b * 1.12 + 0.02), 0.0, 1.0); // COOL
    if (preset == 3) { // VINTAGE
        vec3 sep = vec3(dot(c, vec3(0.393, 0.769, 0.189)), dot(c, vec3(0.349, 0.686, 0.168)), dot(c, vec3(0.272, 0.534, 0.131)));
        return clamp(mix(c, sep, 0.65), 0.0, 1.0);
    }
    if (preset == 4) return vec3(l); // BW
    if (preset == 5) { vec3 s = (c - 0.5) * 1.14 + 0.5; return clamp(vec3(s.r * 1.05, s.g, s.b * 1.06 + 0.01), 0.0, 1.0); } // CINEMA
    if (preset == 6) return clamp(mix(vec3(l), c, 1.32), 0.0, 1.0); // VIVID
    if (preset == 7) return clamp(vec3(c.r * 1.14 + 0.03, c.g * 0.96, c.b * 1.12 + 0.04) * vec3(1.0 + l * 0.1, 1.0, 1.1 - l * 0.15), 0.0, 1.0); // TEAL_ORANGE
    if (preset == 8) return clamp(c * 0.88 + vec3(0.08, 0.07, 0.09), 0.0, 1.0); // FILM_FADE
    if (preset == 9) { float n = clamp((l - 0.5) * 1.45 + 0.5, 0.0, 1.0); return vec3(n); } // NOIR
    if (preset == 10) return clamp(mix(c, vec3(1.0), 0.16), 0.0, 1.0); // PASTEL
    if (preset == 11) return clamp(vec3(c.r * 1.16 + 0.03, c.g * 1.05, c.b * 0.82), 0.0, 1.0); // GOLDEN_HOUR
    if (preset == 12) return clamp(vec3(c.r * 1.12 + 0.02, c.g * 0.88, c.b * 1.22 + 0.05), 0.0, 1.0); // CYBERPUNK
    if (preset == 13) return clamp(vec3(c.r * 0.88, c.g * 1.08 + 0.02, c.b * 0.92), 0.0, 1.0); // FOREST
    if (preset == 14) return clamp(vec3(c.r * 1.20 + 0.04, c.g * 0.95, c.b * 0.80), 0.0, 1.0); // SUNSET
    if (preset == 15) return vec3(clamp((l - 0.5) * 0.9 + 0.52, 0.0, 1.0)); // MONO_SOFT
    if (preset == 16) return clamp((c - 0.5) * 1.18 + 0.5, 0.0, 1.0); // CRISP_HD
    return c;
}

float evalMask(vec2 uv) {
    if (uMaskShape == 0) return 1.0;
    vec2 p = uv - uMaskRect.xy;
    if (abs(uMaskRotationRad) > 0.0001) {
        float cr = cos(uMaskRotationRad);
        float sr = sin(uMaskRotationRad);
        p = vec2(p.x * cr - p.y * sr, p.x * sr + p.y * cr);
    }
    vec2 halfSz = max(uMaskRect.zw * 0.5, vec2(0.01));
    float d = 1.0;
    if (uMaskShape == 1) { // LINEAR
        d = p.y;
    } else if (uMaskShape == 2) { // MIRROR
        d = abs(p.y) - halfSz.y * 0.5;
    } else if (uMaskShape == 3) { // CIRCLE
        d = length(p / halfSz) - 1.0;
    } else if (uMaskShape == 4) { // RECTANGLE with rounded corners
        float cr = clamp(uMaskCornerRadius, 0.0, min(halfSz.x, halfSz.y));
        vec2 q = abs(p) - (halfSz - vec2(cr));
        d = length(max(q, vec2(0.0))) + min(max(q.x, q.y), 0.0) - cr;
    } else if (uMaskShape == 5) { // HEART
        vec2 h = vec2(p.x / halfSz.x, -p.y / halfSz.y) * 1.3;
        h.y -= sqrt(abs(h.x) + 0.001) * 0.65;
        d = length(h) - 0.85;
    } else if (uMaskShape == 6) { // STAR (5-point radial)
        float a = atan(p.y, p.x);
        float r = length(p / halfSz);
        d = r - (0.65 + 0.35 * cos(a * 5.0));
    } else if (uMaskShape == 7) { // SPLIT
        d = abs(p.x) - halfSz.x * 0.5;
    } else if (uMaskShape == 8) { // FILMSTRIP
        d = abs(p.y) - halfSz.y * 0.65;
    }
    float f = max(uMaskFeather, 0.005);
    float m = 1.0 - smoothstep(-f, f, d);
    return (uMaskInvert != 0) ? (1.0 - m) : m;
}

float evalTransitionAlpha(vec2 uv) {
    if (uTransProgress >= 0.999) return 1.0;
    float p = clamp(uTransProgress, 0.0, 1.0);
    if (uTransKind == 4) return smoothstep(p - 0.02, p + 0.02, 1.0 - uv.x); // WIPE_LEFT (reveal right->left)
    if (uTransKind == 5) return smoothstep(1.0 - p - 0.02, 1.0 - p + 0.02, uv.x); // WIPE_RIGHT (reveal left->right)
    if (uTransKind == 6) return smoothstep(p - 0.02, p + 0.02, 1.0 - uv.y); // WIPE_UP
    if (uTransKind == 7) return smoothstep(1.0 - p - 0.02, 1.0 - p + 0.02, uv.y); // WIPE_DOWN
    if (uTransKind == 8) { // CIRCLE_REVEAL
        float r = length(uv - vec2(0.5)) / 0.72;
        return 1.0 - smoothstep(p - 0.04, p + 0.04, r);
    }
    if (uTransKind == 9) { // HEART_REVEAL
        vec2 h = vec2((uv.x - 0.5) * 2.2, -(uv.y - 0.5) * 2.2);
        h.y -= sqrt(abs(h.x) + 0.001) * 0.6;
        float r = length(h) / max(0.05, p * 1.65);
        return 1.0 - smoothstep(0.92, 1.05, r);
    }
    if (uTransKind == 13) { // SPLIT_OPEN
        float d = abs(uv.x - 0.5);
        return 1.0 - smoothstep(p * 0.5 - 0.02, p * 0.5 + 0.02, d);
    }
    if (uTransKind == 14) { // SPLIT_CLOSE
        float d = abs(uv.x - 0.5);
        return smoothstep((1.0 - p) * 0.5 - 0.02, (1.0 - p) * 0.5 + 0.02, d);
    }
    return 1.0;
}

vec2 applyVfxUv(vec2 uv, int effId, float amt, float t) {
    if (effId == 5) { // zoom_pulse
        float z = 1.0 + 0.12 * amt * (0.5 + 0.5 * sin(t * 6.0));
        return (uv - vec2(0.5)) / z + vec2(0.5);
    }
    if (effId == 6) { // camera_shake
        vec2 jitter = vec2(sin(t * 37.0), cos(t * 43.0)) * (0.018 * amt);
        return uv + jitter;
    }
    if (effId == 16) { // pixelate
        float blocks = mix(160.0, 22.0, clamp(amt, 0.0, 1.0));
        return floor(uv * blocks) / blocks;
    }
    if (effId == 17) { // mirror_split
        return vec2(abs(uv.x - 0.5) * 2.0, uv.y);
    }
    if (effId == 18) { // kaleidoscope
        vec2 p = uv - vec2(0.5);
        float r = length(p);
        float seg = 6.2831853 / max(3.0, floor(mix(4.0, 8.0, amt)));
        float a = abs(mod(atan(p.y, p.x) + seg * 0.5, seg) - seg * 0.5);
        return vec2(cos(a), sin(a)) * r + vec2(0.5);
    }
    if (effId == 19) { // wave_distort
        return vec2(uv.x + sin(uv.y * 22.0 + t * 5.0) * 0.025 * amt, uv.y);
    }
    if (effId == 25) { // fisheye_distort
        vec2 p = uv - vec2(0.5);
        float r = length(p);
        float k = 1.0 + amt * 1.45 * r * r;
        return p * k + vec2(0.5);
    }
    return uv;
}

vec3 applySpatialVfx(vec2 uv, vec3 cur, int effId, float amt, float t) {
    if (effId == 0 || amt <= 0.005) return cur;
    if (effId == 1) { // blur_gaussian
        vec2 d = uTexelStep * (1.5 + amt * 4.5);
        return (cur * 4.0 +
            sampleOes(uv + vec2(d.x, 0.0)).rgb + sampleOes(uv - vec2(d.x, 0.0)).rgb +
            sampleOes(uv + vec2(0.0, d.y)).rgb + sampleOes(uv - vec2(0.0, d.y)).rgb +
            sampleOes(uv + d).rgb + sampleOes(uv - d).rgb +
            sampleOes(uv + vec2(d.x, -d.y)).rgb + sampleOes(uv + vec2(-d.x, d.y)).rgb) / 12.0;
    }
    if (effId == 2) { // blur_radial
        vec2 dir = (uv - vec2(0.5)) * (0.018 * amt);
        return (cur + sampleOes(uv - dir).rgb + sampleOes(uv - dir * 2.0).rgb + sampleOes(uv - dir * 3.0).rgb) * 0.25;
    }
    if (effId == 7 || effId == 20) { // glitch_rgb / chromatic
        float shift = (effId == 7 ? 0.022 : 0.012) * amt;
        float wave = (effId == 7) ? sin(t * 40.0 + uv.y * 18.0) : 1.0;
        cur.r = sampleOes(uv + vec2(shift * wave, 0.0)).r;
        cur.b = sampleOes(uv - vec2(shift * wave, 0.0)).b;
        return cur;
    }
    if (effId == 9) { // vhs
        float shift = 0.008 * amt;
        cur.r = sampleOes(uv + vec2(shift, 0.0)).r;
        cur.b = sampleOes(uv - vec2(shift, 0.0)).b;
        float line = sin(uv.y * 420.0 + t * 12.0) * 0.04 * amt;
        return cur + vec3(line);
    }
    if (effId == 21) { // rgb_split
        float shift = 0.026 * amt * (0.65 + 0.35 * sin(t * 7.0));
        cur.r = sampleOes(uv + vec2(shift, shift * 0.35)).r;
        cur.b = sampleOes(uv - vec2(shift, shift * 0.35)).b;
        return cur;
    }
    if (effId == 22) { // motion_blur
        vec2 dir = vec2(cos(t * 0.8), sin(t * 0.8)) * (0.014 * amt);
        return (cur * 2.0 +
            sampleOes(uv + dir).rgb + sampleOes(uv - dir).rgb +
            sampleOes(uv + dir * 2.0).rgb + sampleOes(uv - dir * 2.0).rgb) / 6.0;
    }
    return cur;
}

vec3 applyColorVfx(vec2 frameUv, vec3 c, int effId, float amt, float t) {
    if (effId == 0 || amt <= 0.005) return c;
    if (effId == 8) { // scanline
        float s = 0.85 + 0.15 * sin(frameUv.y * 600.0 + t * 8.0);
        return c * mix(1.0, s, amt);
    }
    if (effId == 11) { // sepia_old
        vec3 sep = vec3(dot(c, vec3(0.393, 0.769, 0.189)), dot(c, vec3(0.349, 0.686, 0.168)), dot(c, vec3(0.272, 0.534, 0.131)));
        return mix(c, sep, amt);
    }
    if (effId == 12) { // duotone
        float g = dot(c, vec3(0.299, 0.587, 0.114));
        vec3 duo = mix(vec3(0.16, 0.08, 0.36), vec3(0.18, 0.84, 0.76), g);
        return mix(c, duo, amt);
    }
    if (effId == 13) { // light_leak
        float leak = smoothstep(0.2, 1.0, 1.0 - frameUv.x + 0.3 * sin(t * 1.6));
        return c + vec3(1.0, 0.45, 0.18) * leak * 0.42 * amt;
    }
    if (effId == 14) { // flash_white
        float pulse = pow(0.5 + 0.5 * sin(t * 9.0), 4.0);
        return mix(c, vec3(1.0), pulse * 0.65 * amt);
    }
    if (effId == 15) { // neon_glow
        float lum = dot(c, vec3(0.299, 0.587, 0.114));
        return c + vec3(0.48, 0.36, 1.0) * smoothstep(0.55, 0.95, lum) * 0.55 * amt;
    }
    if (effId == 23) { // noise_static
        float n = (hash12(floor(frameUv * 240.0) + vec2(t * 41.3, t * 29.1)) - 0.5) * 0.55 * amt;
        return c + vec3(n);
    }
    if (effId == 24) { // light_bloom
        float lum = dot(c, vec3(0.299, 0.587, 0.114));
        float bloom = smoothstep(0.48, 0.98, lum) * 0.52 * amt;
        return c + vec3(1.0, 0.95, 0.88) * bloom;
    }
    return c;
}

void main() {
    vec2 uv = vFrameUv;
    uv = applyVfxUv(uv, uEffIds[0], clamp(uEffInts.x, 0.0, 1.0), uEffTimes.x);
    uv = applyVfxUv(uv, uEffIds[1], clamp(uEffInts.y, 0.0, 1.0), uEffTimes.y);
    uv = applyVfxUv(uv, uEffIds[2], clamp(uEffInts.z, 0.0, 1.0), uEffTimes.z);
    uv = applyVfxUv(uv, uEffIds[3], clamp(uEffInts.w, 0.0, 1.0), uEffTimes.w);
    uv = clamp(uv, vec2(0.0), vec2(1.0));

    if (uTransKind == 11 && uTransProgress < 0.999) { // GLITCH_FLASH UV jitter
        float stripe = floor(uv.y * 24.0);
        uv.x += (hash12(vec2(stripe, floor(uEffectTimeSec * 30.0))) - 0.5) * 0.08 * (1.0 - uTransProgress);
    }

    vec4 src = sampleOes(uv);
    vec3 baseRgb = src.rgb;

    // Spatial VFX sampling chain (up to 4 stacked effects)
    baseRgb = applySpatialVfx(uv, baseRgb, uEffIds[0], clamp(uEffInts.x, 0.0, 1.0), uEffTimes.x);
    baseRgb = applySpatialVfx(uv, baseRgb, uEffIds[1], clamp(uEffInts.y, 0.0, 1.0), uEffTimes.y);
    baseRgb = applySpatialVfx(uv, baseRgb, uEffIds[2], clamp(uEffInts.z, 0.0, 1.0), uEffTimes.z);
    baseRgb = applySpatialVfx(uv, baseRgb, uEffIds[3], clamp(uEffInts.w, 0.0, 1.0), uEffTimes.w);

    if (uTransKind == 10 && uTransProgress < 0.999) { // BLUR_DISSOLVE
        vec2 d = uTexelStep * (1.0 - uTransProgress) * 6.0;
        baseRgb = (baseRgb * 2.0 + sampleOes(uv + vec2(d.x, 0.0)).rgb + sampleOes(uv - vec2(d.x, 0.0)).rgb +
                   sampleOes(uv + vec2(0.0, d.y)).rgb + sampleOes(uv - vec2(0.0, d.y)).rgb) / 6.0;
    }

    vec3 presetCol = applyPreset(baseRgb, uFilterPreset);
    vec3 c = mix(baseRgb, presetCol, clamp(uFilterIntensity, 0.0, 1.0));

    // Sharpen (combining adjustment + stacked VFX effect #4)
    float effSharpen =
        (uEffIds[0] == 4 ? clamp(uEffInts.x, 0.0, 1.0) * 0.9 : 0.0) +
        (uEffIds[1] == 4 ? clamp(uEffInts.y, 0.0, 1.0) * 0.9 : 0.0) +
        (uEffIds[2] == 4 ? clamp(uEffInts.z, 0.0, 1.0) * 0.9 : 0.0) +
        (uEffIds[3] == 4 ? clamp(uEffInts.w, 0.0, 1.0) * 0.9 : 0.0);
    float totalSharpen = clamp(uSharpen + effSharpen, 0.0, 1.5);
    if (totalSharpen > 0.01) {
        vec3 neighbors = (sampleOes(uv + vec2(uTexelStep.x, 0.0)).rgb + sampleOes(uv - vec2(uTexelStep.x, 0.0)).rgb +
                          sampleOes(uv + vec2(0.0, uTexelStep.y)).rgb + sampleOes(uv - vec2(0.0, uTexelStep.y)).rgb) * 0.25;
        c += (baseRgb - neighbors) * totalSharpen;
    }

    c *= exp2(uExposure);
    c = (c - 0.5) * uContrast + 0.5 + uBrightness;
    c.r += uTemperature * 0.14;
    c.b -= uTemperature * 0.14;
    c.g += uTint * 0.10;

    float luma = dot(c, vec3(0.299, 0.587, 0.114));
    // Highlights / Shadows / Whites / Blacks
    float highMask = smoothstep(0.45, 0.95, luma);
    float shadMask = 1.0 - smoothstep(0.05, 0.55, luma);
    float whiteMask = smoothstep(0.75, 1.0, luma);
    float blackMask = 1.0 - smoothstep(0.0, 0.25, luma);
    c += vec3(uHighlights * highMask * 0.28 + uShadows * shadMask * 0.28 +
              uWhites * whiteMask * 0.22 + uBlacks * blackMask * 0.22);

    // 3-way Color Wheels
    float midMask = clamp(1.0 - highMask - shadMask, 0.0, 1.0);
    c += (uWheelShadow.rgb + vec3(uWheelShadow.a)) * shadMask * 0.25;
    c += (uWheelMid.rgb + vec3(uWheelMid.a)) * midMask * 0.25;
    c += (uWheelHigh.rgb + vec3(uWheelHigh.a)) * highMask * 0.25;

    // Tone Curves 256x1 RGBA8 LUT (matching Kotlin DynamicStudioGlEffect)
    if (uHasCurveLut == 1) {
        vec3 cl = clamp(c, 0.0, 1.0);
        c = vec3(
            texture(uCurveLutTex, vec2(cl.r, 0.5)).r,
            texture(uCurveLutTex, vec2(cl.g, 0.5)).g,
            texture(uCurveLutTex, vec2(cl.b, 0.5)).b);
    }

    // Vibrance & Saturation
    float maxC = max(c.r, max(c.g, c.b));
    float minC = min(c.r, min(c.g, c.b));
    float curSat = maxC - minC;
    float vibScale = 1.0 + uVibrance * (1.0 - curSat);
    luma = dot(c, vec3(0.299, 0.587, 0.114));
    c = mix(vec3(luma), c, max(0.0, uSaturation * vibScale));

    // Fade
    c = mix(c, vec3(0.08), clamp(uFade, 0.0, 1.0) * 0.6);

    // 3D LUT (.cube atlas)
    if (uLutSize >= 2 && uLutIntensity > 0.005) {
        vec3 lutCol = sampleLutAtlas(c, uLutSize);
        c = mix(c, lutCol, clamp(uLutIntensity, 0.0, 1.0));
    }

    // Remaining VFX stylization passes (up to 4 stacked effects)
    c = applyColorVfx(vFrameUv, c, uEffIds[0], clamp(uEffInts.x, 0.0, 1.0), uEffTimes.x);
    c = applyColorVfx(vFrameUv, c, uEffIds[1], clamp(uEffInts.y, 0.0, 1.0), uEffTimes.y);
    c = applyColorVfx(vFrameUv, c, uEffIds[2], clamp(uEffInts.z, 0.0, 1.0), uEffTimes.z);
    c = applyColorVfx(vFrameUv, c, uEffIds[3], clamp(uEffInts.w, 0.0, 1.0), uEffTimes.w);

    // Vignette (adjustment + stacked VFX #3)
    float effVig =
        (uEffIds[0] == 3 ? clamp(uEffInts.x, 0.0, 1.0) * 0.85 : 0.0) +
        (uEffIds[1] == 3 ? clamp(uEffInts.y, 0.0, 1.0) * 0.85 : 0.0) +
        (uEffIds[2] == 3 ? clamp(uEffInts.z, 0.0, 1.0) * 0.85 : 0.0) +
        (uEffIds[3] == 3 ? clamp(uEffInts.w, 0.0, 1.0) * 0.85 : 0.0);
    float totalVig = clamp(uVignette + effVig, 0.0, 1.0);
    if (totalVig > 0.005) {
        float dist = length(vFrameUv - vec2(0.5));
        float vig = smoothstep(0.35, 0.85, dist);
        c *= (1.0 - vig * totalVig * 0.75);
    }

    // Film grain (adjustment + stacked VFX #10)
    float effGrain =
        (uEffIds[0] == 10 ? clamp(uEffInts.x, 0.0, 1.0) * 0.75 : 0.0) +
        (uEffIds[1] == 10 ? clamp(uEffInts.y, 0.0, 1.0) * 0.75 : 0.0) +
        (uEffIds[2] == 10 ? clamp(uEffInts.z, 0.0, 1.0) * 0.75 : 0.0) +
        (uEffIds[3] == 10 ? clamp(uEffInts.w, 0.0, 1.0) * 0.75 : 0.0);
    float totalGrain = clamp(uGrain + effGrain, 0.0, 1.0);
    if (totalGrain > 0.005) {
        float n = (hash12(vFrameUv * 512.0 + vec2(uEffectTimeSec * 13.7, uEffectTimeSec * 7.3)) - 0.5) * 0.18 * totalGrain;
        c += vec3(n);
    }

    // Transition flashes / dips
    if (uTransProgress < 0.999) {
        float p = clamp(uTransProgress, 0.0, 1.0);
        if (uTransKind == 2) { // DIP_BLACK
            c *= p;
        } else if (uTransKind == 3) { // DIP_WHITE
            c = mix(vec3(1.0), c, p);
        } else if (uTransKind == 12) { // LIGHT_FLASH
            c = mix(vec3(1.0, 0.96, 0.85), c, smoothstep(0.0, 0.85, p));
        }
    }

    float alpha = src.a * uAlpha * evalMask(vFrameUv) * evalTransitionAlpha(vFrameUv);
    if (uChromaEnabled != 0) {
        float dist = distance(src.rgb, uChromaKey);
        float thresh = max(uChromaStrength, 0.01);
        float shadAdj = thresh * (0.55 - clamp(uChromaShadow, 0.0, 0.5) * 0.35);
        float keyAlpha = smoothstep(shadAdj, thresh * 1.15, dist);
        alpha *= keyAlpha;
        if (uChromaSpill > 0.01) {
            // Color-aware spill suppression targeting the dominant channel of uChromaKey.
            if (uChromaKey.g >= uChromaKey.r && uChromaKey.g >= uChromaKey.b) {
                float excess = max(0.0, c.g - max(c.r, c.b));
                c.g -= excess * uChromaSpill;
            } else if (uChromaKey.b >= uChromaKey.r) {
                float excess = max(0.0, c.b - max(c.r, c.g));
                c.b -= excess * uChromaSpill;
            } else {
                float excess = max(0.0, c.r - max(c.g, c.b));
                c.r -= excess * uChromaSpill;
            }
        }
    }
    fragColor = vec4(clamp(c, 0.0, 1.0) * alpha, alpha);
}
)";

const char* kOverlayVertexShader = R"(#version 300 es
layout(location = 0) in vec2 aPos;
layout(location = 1) in vec2 aTexCoord;
uniform mat4 uTransform;
out vec2 vTexCoord;
out vec2 vLocalUv;
void main() {
    gl_Position = uTransform * vec4(aPos, 0.0, 1.0);
    // Flip Y because RGBA raster buffers are top-down.
    vTexCoord = vec2(aTexCoord.x, 1.0 - aTexCoord.y);
    vLocalUv = vec2(aTexCoord.x, 1.0 - aTexCoord.y);
}
)";

const char* kOverlayFragmentShader = R"(#version 300 es
precision mediump float;
in vec2 vTexCoord;
in vec2 vLocalUv;
uniform sampler2D uTex;
uniform float uOpacity;
uniform int uMaskShape;
uniform vec4 uMaskRect;
uniform float uMaskCornerRadius;
uniform float uMaskRotationRad;
uniform float uMaskFeather;
uniform int uMaskInvert;
uniform int uChromaEnabled;
uniform vec3 uChromaKey;
uniform float uChromaStrength;
uniform float uChromaShadow;
uniform float uChromaSpill;
out vec4 fragColor;

float evalOverlayMask(vec2 uv) {
    if (uMaskShape == 0) return 1.0;
    vec2 p = uv - uMaskRect.xy;
    if (abs(uMaskRotationRad) > 0.0001) {
        float cr = cos(uMaskRotationRad);
        float sr = sin(uMaskRotationRad);
        p = vec2(p.x * cr - p.y * sr, p.x * sr + p.y * cr);
    }
    vec2 halfSz = max(uMaskRect.zw * 0.5, vec2(0.01));
    float d = 1.0;
    if (uMaskShape == 1) {
        d = p.y;
    } else if (uMaskShape == 2) {
        d = abs(p.y) - halfSz.y * 0.5;
    } else if (uMaskShape == 3) {
        d = length(p / halfSz) - 1.0;
    } else if (uMaskShape == 4) {
        float cr = clamp(uMaskCornerRadius, 0.0, min(halfSz.x, halfSz.y));
        vec2 q = abs(p) - (halfSz - vec2(cr));
        d = length(max(q, vec2(0.0))) + min(max(q.x, q.y), 0.0) - cr;
    } else if (uMaskShape == 5) {
        vec2 h = vec2(p.x / halfSz.x, -p.y / halfSz.y) * 1.3;
        h.y -= sqrt(abs(h.x) + 0.001) * 0.65;
        d = length(h) - 0.85;
    } else if (uMaskShape == 6) {
        float a = atan(p.y, p.x);
        float r = length(p / halfSz);
        d = r - (0.65 + 0.35 * cos(a * 5.0));
    } else if (uMaskShape == 7) {
        d = abs(p.x) - halfSz.x * 0.5;
    } else if (uMaskShape == 8) {
        d = abs(p.y) - halfSz.y * 0.65;
    }
    float f = max(uMaskFeather, 0.005);
    float m = 1.0 - smoothstep(-f, f, d);
    return (uMaskInvert != 0) ? (1.0 - m) : m;
}

void main() {
    vec4 c = texture(uTex, vTexCoord);
    float maskA = evalOverlayMask(vLocalUv);
    float outA = c.a * uOpacity * maskA;
    vec3 rgb = c.rgb * uOpacity * maskA;
    if (uChromaEnabled != 0 && c.a > 0.001) {
        vec3 straight = clamp(c.rgb / max(c.a, 0.001), 0.0, 1.0);
        float dist = distance(straight, uChromaKey);
        float thresh = max(uChromaStrength, 0.01);
        float shadAdj = thresh * (0.55 - clamp(uChromaShadow, 0.0, 0.5) * 0.35);
        float keyA = smoothstep(shadAdj, thresh * 1.15, dist);
        if (uChromaSpill > 0.01) {
            if (uChromaKey.g >= uChromaKey.r && uChromaKey.g >= uChromaKey.b) {
                straight.g -= max(0.0, straight.g - max(straight.r, straight.b)) * uChromaSpill;
            } else if (uChromaKey.b >= uChromaKey.r) {
                straight.b -= max(0.0, straight.b - max(straight.r, straight.g)) * uChromaSpill;
            } else {
                straight.r -= max(0.0, straight.r - max(straight.g, straight.b)) * uChromaSpill;
            }
        }
        outA = c.a * keyA * uOpacity * maskA;
        rgb = clamp(straight, 0.0, 1.0) * outA;
    }
    fragColor = vec4(rgb, outA);
}
)";

const char* kAdjFragmentShader = R"(#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uSceneTex;
uniform sampler2D uLutTex;
uniform sampler2D uCurveLutTex;
uniform vec2 uTexelStep;
uniform float uBrightness;
uniform float uContrast;
uniform float uSaturation;
uniform float uVibrance;
uniform float uExposure;
uniform float uHighlights;
uniform float uShadows;
uniform float uWhites;
uniform float uBlacks;
uniform float uTemperature;
uniform float uTint;
uniform float uVignette;
uniform float uFade;
uniform float uSharpen;
uniform float uGrain;
uniform vec4 uWheelShadow;
uniform vec4 uWheelMid;
uniform vec4 uWheelHigh;
uniform int uHasCurveLut;
uniform int uLutSize;
uniform float uLutIntensity;
uniform float uEffectTimeSec;
uniform float uOpacity;
out vec4 fragColor;

float hashAdj12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

vec3 sampleAdjLutAtlas(vec3 color, int lutN) {
    float n = float(lutN);
    float maxIdx = n - 1.0;
    float atlasW = n * n;
    vec3 cl = clamp(color, vec3(0.0), vec3(1.0));
    float bSlice = cl.b * maxIdx;
    float b0 = floor(bSlice);
    float b1 = min(b0 + 1.0, maxIdx);
    float bf = bSlice - b0;
    float u0 = (b0 * n + cl.r * maxIdx + 0.5) / atlasW;
    float u1 = (b1 * n + cl.r * maxIdx + 0.5) / atlasW;
    float v = (cl.g * maxIdx + 0.5) / n;
    return mix(texture(uLutTex, vec2(u0, v)).rgb, texture(uLutTex, vec2(u1, v)).rgb, bf);
}

void main() {
    vec4 base = texture(uSceneTex, vUv);
    vec3 c = base.rgb;
    if (uSharpen > 0.01) {
        vec3 nbs = (
            texture(uSceneTex, clamp(vUv + vec2(uTexelStep.x, 0.0), 0.0, 1.0)).rgb +
            texture(uSceneTex, clamp(vUv - vec2(uTexelStep.x, 0.0), 0.0, 1.0)).rgb +
            texture(uSceneTex, clamp(vUv + vec2(0.0, uTexelStep.y), 0.0, 1.0)).rgb +
            texture(uSceneTex, clamp(vUv - vec2(0.0, uTexelStep.y), 0.0, 1.0)).rgb) * 0.25;
        c += (base.rgb - nbs) * clamp(uSharpen, 0.0, 1.5);
    }
    c *= exp2(uExposure);
    c = (c - 0.5) * uContrast + 0.5 + uBrightness;
    c.r += uTemperature * 0.14;
    c.b -= uTemperature * 0.14;
    c.g += uTint * 0.10;
    float luma = dot(c, vec3(0.299, 0.587, 0.114));
    float highMask = smoothstep(0.45, 0.95, luma);
    float shadMask = 1.0 - smoothstep(0.05, 0.55, luma);
    float whiteMask = smoothstep(0.75, 1.0, luma);
    float blackMask = 1.0 - smoothstep(0.0, 0.25, luma);
    c += vec3(uHighlights * highMask * 0.28 + uShadows * shadMask * 0.28 +
              uWhites * whiteMask * 0.22 + uBlacks * blackMask * 0.22);
    float midMask = clamp(1.0 - highMask - shadMask, 0.0, 1.0);
    c += (uWheelShadow.rgb + vec3(uWheelShadow.a)) * shadMask * 0.25;
    c += (uWheelMid.rgb + vec3(uWheelMid.a)) * midMask * 0.25;
    c += (uWheelHigh.rgb + vec3(uWheelHigh.a)) * highMask * 0.25;
    if (uHasCurveLut == 1) {
        vec3 cl = clamp(c, 0.0, 1.0);
        c = vec3(
            texture(uCurveLutTex, vec2(cl.r, 0.5)).r,
            texture(uCurveLutTex, vec2(cl.g, 0.5)).g,
            texture(uCurveLutTex, vec2(cl.b, 0.5)).b);
    }
    float maxC = max(c.r, max(c.g, c.b));
    float minC = min(c.r, min(c.g, c.b));
    float vibScale = 1.0 + uVibrance * (1.0 - (maxC - minC));
    luma = dot(c, vec3(0.299, 0.587, 0.114));
    c = mix(vec3(luma), c, max(0.0, uSaturation * vibScale));
    c = mix(c, vec3(0.08), clamp(uFade, 0.0, 1.0) * 0.6);
    if (uLutSize >= 2 && uLutIntensity > 0.005) {
        c = mix(c, sampleAdjLutAtlas(c, uLutSize), clamp(uLutIntensity, 0.0, 1.0));
    }
    if (uVignette > 0.005) {
        float dist = length(vUv - vec2(0.5));
        c *= (1.0 - smoothstep(0.35, 0.85, dist) * clamp(uVignette, 0.0, 1.0) * 0.75);
    }
    if (uGrain > 0.005) {
        float n = (hashAdj12(vUv * 512.0 + vec2(uEffectTimeSec * 13.7, uEffectTimeSec * 7.3)) - 0.5) * 0.18 * clamp(uGrain, 0.0, 1.0);
        c += vec3(n);
    }
    fragColor = vec4(mix(base.rgb, clamp(c, 0.0, 1.0), clamp(uOpacity, 0.0, 1.0)), base.a);
}
)";

const char* kTransitionVertexShader = R"(#version 300 es
layout(location = 0) in vec2 aPos;
layout(location = 1) in vec2 aTexCoord;
out vec2 vUv;
void main() {
    gl_Position = vec4(aPos, 0.0, 1.0);
    vUv = aTexCoord;
}
)";

const char* kTransitionFragmentShader = R"(#version 300 es
precision mediump float;
in vec2 vUv;
uniform sampler2D uTexFrom;
uniform sampler2D uTexTo;
uniform int uTransKind;
uniform float uProgress;
uniform float uTimeSec;
uniform vec2 uTexelStep;
out vec4 fragColor;

float hashTrans12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

vec2 rotateCentered(vec2 uv, float angleRad, float scale) {
    vec2 p = (uv - vec2(0.5)) / max(scale, 0.05);
    float c = cos(angleRad);
    float s = sin(angleRad);
    return vec2(p.x * c - p.y * s, p.x * s + p.y * c) + vec2(0.5);
}

vec4 blurTap(sampler2D tex, vec2 uv, vec2 stepUv) {
    vec4 acc = texture(tex, clamp(uv, 0.0, 1.0)) * 2.0;
    acc += texture(tex, clamp(uv + vec2(stepUv.x, 0.0), 0.0, 1.0));
    acc += texture(tex, clamp(uv - vec2(stepUv.x, 0.0), 0.0, 1.0));
    acc += texture(tex, clamp(uv + vec2(0.0, stepUv.y), 0.0, 1.0));
    acc += texture(tex, clamp(uv - vec2(0.0, stepUv.y), 0.0, 1.0));
    return acc / 6.0;
}

void main() {
    vec2 uv = vUv;
    float p = clamp(uProgress, 0.0, 1.0);
    float eased = 1.0 - (1.0 - p) * (1.0 - p);
    float sm = smoothstep(0.0, 1.0, p);

    if (uTransKind == 1) { // CROSSFADE
        vec4 fromCol = texture(uTexFrom, uv);
        vec4 toCol = texture(uTexTo, uv);
        fragColor = mix(fromCol, toCol, sm);
        return;
    }
    if (uTransKind == 2) { // DIP_BLACK
        if (p < 0.5) {
            vec4 fromCol = texture(uTexFrom, uv);
            fragColor = vec4(fromCol.rgb * (1.0 - p * 2.0), 1.0);
        } else {
            vec4 toCol = texture(uTexTo, uv);
            fragColor = vec4(toCol.rgb * ((p - 0.5) * 2.0), 1.0);
        }
        return;
    }
    if (uTransKind == 3) { // DIP_WHITE
        if (p < 0.5) {
            fragColor = mix(texture(uTexFrom, uv), vec4(1.0), p * 2.0);
        } else {
            fragColor = mix(vec4(1.0), texture(uTexTo, uv), (p - 0.5) * 2.0);
        }
        return;
    }
    if (uTransKind == 4) { // WIPE_LEFT
        float m = smoothstep(1.0 - p - 0.02, 1.0 - p + 0.02, uv.x);
        fragColor = mix(texture(uTexFrom, uv), texture(uTexTo, uv), m);
        return;
    }
    if (uTransKind == 5) { // WIPE_RIGHT
        float m = 1.0 - smoothstep(p - 0.02, p + 0.02, uv.x);
        fragColor = mix(texture(uTexFrom, uv), texture(uTexTo, uv), m);
        return;
    }
    if (uTransKind == 6) { // WIPE_UP
        float m = 1.0 - smoothstep(p - 0.02, p + 0.02, uv.y);
        fragColor = mix(texture(uTexFrom, uv), texture(uTexTo, uv), m);
        return;
    }
    if (uTransKind == 7) { // WIPE_DOWN
        float m = smoothstep(1.0 - p - 0.02, 1.0 - p + 0.02, uv.y);
        fragColor = mix(texture(uTexFrom, uv), texture(uTexTo, uv), m);
        return;
    }
    if (uTransKind == 8) { // CIRCLE_REVEAL
        float r = length(uv - vec2(0.5)) / 0.72;
        float m = 1.0 - smoothstep(p - 0.04, p + 0.04, r);
        fragColor = mix(texture(uTexFrom, uv), texture(uTexTo, uv), m);
        return;
    }
    if (uTransKind == 9) { // HEART_REVEAL
        vec2 h = vec2((uv.x - 0.5) * 2.2, -(uv.y - 0.5) * 2.2);
        h.y -= sqrt(abs(h.x) + 0.001) * 0.6;
        float r = length(h) / max(0.05, p * 1.65);
        float m = 1.0 - smoothstep(0.92, 1.05, r);
        fragColor = mix(texture(uTexFrom, uv), texture(uTexTo, uv), m);
        return;
    }
    if (uTransKind == 10) { // BLUR_DISSOLVE
        vec2 d = uTexelStep * sin(p * 3.14159265) * 7.0;
        vec4 fromCol = blurTap(uTexFrom, uv, d);
        vec4 toCol = blurTap(uTexTo, uv, d);
        fragColor = mix(fromCol, toCol, sm);
        return;
    }
    if (uTransKind == 11) { // GLITCH_FLASH
        float pulse = sin(p * 3.14159265);
        float stripe = floor(uv.y * 24.0);
        float jitter = (hashTrans12(vec2(stripe, floor(uTimeSec * 30.0))) - 0.5) * 0.09 * pulse;
        vec2 guv = vec2(clamp(uv.x + jitter, 0.0, 1.0), uv.y);
        vec4 fromCol = texture(uTexFrom, guv);
        vec4 toCol = texture(uTexTo, guv);
        vec4 mixed = mix(fromCol, toCol, sm);
        mixed.r = mix(texture(uTexFrom, clamp(guv + vec2(0.02 * pulse, 0.0), 0.0, 1.0)).r,
                      texture(uTexTo, clamp(guv + vec2(0.02 * pulse, 0.0), 0.0, 1.0)).r, sm);
        fragColor = mixed;
        return;
    }
    if (uTransKind == 12) { // LIGHT_FLASH
        float flash = pow(sin(p * 3.14159265), 1.6);
        vec4 mixed = mix(texture(uTexFrom, uv), texture(uTexTo, uv), sm);
        fragColor = mix(mixed, vec4(1.0, 0.96, 0.86, 1.0), clamp(flash * 0.85, 0.0, 1.0));
        return;
    }
    if (uTransKind == 13) { // SPLIT_OPEN
        float d = abs(uv.x - 0.5);
        float m = 1.0 - smoothstep(p * 0.5 - 0.02, p * 0.5 + 0.02, d);
        fragColor = mix(texture(uTexFrom, uv), texture(uTexTo, uv), m);
        return;
    }
    if (uTransKind == 14) { // SPLIT_CLOSE
        float d = abs(uv.x - 0.5);
        float m = smoothstep((1.0 - p) * 0.5 - 0.02, (1.0 - p) * 0.5 + 0.02, d);
        fragColor = mix(texture(uTexFrom, uv), texture(uTexTo, uv), m);
        return;
    }
    if (uTransKind == 15 || uTransKind == 19 || uTransKind == 20) { // SLIDE_LEFT / PUSH_LEFT / WHIP_PAN
        if (uv.x >= 1.0 - eased) {
            fragColor = texture(uTexTo, vec2(uv.x - (1.0 - eased), uv.y));
        } else {
            fragColor = texture(uTexFrom, vec2(uv.x + eased, uv.y));
        }
        return;
    }
    if (uTransKind == 16) { // SLIDE_RIGHT
        if (uv.x <= eased) {
            fragColor = texture(uTexTo, vec2(uv.x + (1.0 - eased), uv.y));
        } else {
            fragColor = texture(uTexFrom, vec2(uv.x - eased, uv.y));
        }
        return;
    }
    if (uTransKind == 17) { // SLIDE_UP
        if (uv.y <= eased) {
            fragColor = texture(uTexTo, vec2(uv.x, uv.y + (1.0 - eased)));
        } else {
            fragColor = texture(uTexFrom, vec2(uv.x, uv.y - eased));
        }
        return;
    }
    if (uTransKind == 18) { // SLIDE_DOWN
        if (uv.y >= 1.0 - eased) {
            fragColor = texture(uTexTo, vec2(uv.x, uv.y - (1.0 - eased)));
        } else {
            fragColor = texture(uTexFrom, vec2(uv.x, uv.y + eased));
        }
        return;
    }
    if (uTransKind == 21) { // ZOOM_IN
        vec2 fromUv = clamp((uv - 0.5) / mix(1.0, 1.35, eased) + 0.5, 0.0, 1.0);
        vec2 toUv = clamp((uv - 0.5) / mix(0.55, 1.0, eased) + 0.5, 0.0, 1.0);
        fragColor = mix(texture(uTexFrom, fromUv), texture(uTexTo, toUv), sm);
        return;
    }
    if (uTransKind == 22) { // ZOOM_OUT
        vec2 fromUv = clamp((uv - 0.5) / mix(1.0, 0.72, eased) + 0.5, 0.0, 1.0);
        vec2 toUv = clamp((uv - 0.5) / mix(1.55, 1.0, eased) + 0.5, 0.0, 1.0);
        fragColor = mix(texture(uTexFrom, fromUv), texture(uTexTo, toUv), sm);
        return;
    }
    if (uTransKind == 23) { // SPIN
        vec2 fromUv = clamp(rotateCentered(uv, eased * 1.5708, mix(1.0, 0.75, eased)), 0.0, 1.0);
        vec2 toUv = clamp(rotateCentered(uv, (1.0 - eased) * -1.5708, mix(0.75, 1.0, eased)), 0.0, 1.0);
        fragColor = mix(texture(uTexFrom, fromUv), texture(uTexTo, toUv), sm);
        return;
    }
    fragColor = mix(texture(uTexFrom, uv), texture(uTexTo, uv), sm);
}
)";

int presetToIndex(const std::string& preset) {
    if (preset == "WARM") return 1;
    if (preset == "COOL") return 2;
    if (preset == "VINTAGE") return 3;
    if (preset == "BW") return 4;
    if (preset == "CINEMA") return 5;
    if (preset == "VIVID") return 6;
    if (preset == "TEAL_ORANGE") return 7;
    if (preset == "FILM_FADE") return 8;
    if (preset == "NOIR") return 9;
    if (preset == "PASTEL") return 10;
    if (preset == "GOLDEN_HOUR") return 11;
    if (preset == "CYBERPUNK") return 12;
    if (preset == "FOREST") return 13;
    if (preset == "SUNSET") return 14;
    if (preset == "MONO_SOFT") return 15;
    if (preset == "CRISP_HD") return 16;
    return 0;
}

int maskShapeToIndex(const std::string& shape) {
    if (shape == "LINEAR") return 1;
    if (shape == "MIRROR") return 2;
    if (shape == "CIRCLE") return 3;
    if (shape == "RECTANGLE") return 4;
    if (shape == "HEART") return 5;
    if (shape == "STAR") return 6;
    if (shape == "SPLIT") return 7;
    if (shape == "FILMSTRIP") return 8;
    return 0;
}

int transitionKindToIndex(const std::string& kind) {
    if (kind == "CROSSFADE") return 1;
    if (kind == "DIP_BLACK") return 2;
    if (kind == "DIP_WHITE") return 3;
    if (kind == "WIPE_LEFT") return 4;
    if (kind == "WIPE_RIGHT") return 5;
    if (kind == "WIPE_UP") return 6;
    if (kind == "WIPE_DOWN") return 7;
    if (kind == "CIRCLE_REVEAL") return 8;
    if (kind == "HEART_REVEAL") return 9;
    if (kind == "BLUR_DISSOLVE") return 10;
    if (kind == "GLITCH_FLASH") return 11;
    if (kind == "LIGHT_FLASH") return 12;
    if (kind == "SPLIT_OPEN") return 13;
    if (kind == "SPLIT_CLOSE") return 14;
    if (kind == "SLIDE_LEFT") return 15;
    if (kind == "SLIDE_RIGHT") return 16;
    if (kind == "SLIDE_UP") return 17;
    if (kind == "SLIDE_DOWN") return 18;
    if (kind == "PUSH_LEFT") return 19;
    if (kind == "WHIP_PAN") return 20;
    if (kind == "ZOOM_IN") return 21;
    if (kind == "ZOOM_OUT") return 22;
    if (kind == "SPIN") return 23;
    return 0;
}

int effectIdToIndex(const std::string& effectId) {
    if (effectId == "blur_gaussian") return 1;
    if (effectId == "blur_radial") return 2;
    if (effectId == "vignette") return 3;
    if (effectId == "sharpen") return 4;
    if (effectId == "zoom_pulse") return 5;
    if (effectId == "camera_shake") return 6;
    if (effectId == "glitch_rgb") return 7;
    if (effectId == "scanline") return 8;
    if (effectId == "vhs") return 9;
    if (effectId == "film_grain") return 10;
    if (effectId == "sepia_old") return 11;
    if (effectId == "duotone") return 12;
    if (effectId == "light_leak") return 13;
    if (effectId == "flash_white") return 14;
    if (effectId == "neon_glow") return 15;
    if (effectId == "pixelate") return 16;
    if (effectId == "mirror_split") return 17;
    if (effectId == "kaleidoscope") return 18;
    if (effectId == "wave_distort") return 19;
    if (effectId == "chromatic") return 20;
    if (effectId == "rgb_split") return 21;
    if (effectId == "motion_blur") return 22;
    if (effectId == "noise_static") return 23;
    if (effectId == "light_bloom") return 24;
    if (effectId == "fisheye_distort") return 25;
    return 0;
}

void applyBlendMode(const std::string& mode) {
    if (mode == "DARKEN") {
        glBlendEquation(GL_MIN);
        glBlendFunc(GL_ONE, GL_ONE);
    } else if (mode == "LIGHTEN") {
        glBlendEquation(GL_MAX);
        glBlendFunc(GL_ONE, GL_ONE);
    } else {
        glBlendEquation(GL_FUNC_ADD);
        if (mode == "ADD") {
            glBlendFunc(GL_ONE, GL_ONE);
        } else if (mode == "SCREEN") {
            glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_COLOR);
        } else if (mode == "MULTIPLY") {
            glBlendFunc(GL_DST_COLOR, GL_ONE_MINUS_SRC_ALPHA);
        } else {
            glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
        }
    }
}

GLuint compileShader(GLenum type, const char* src, std::string& errorOut) {
    GLuint s = glCreateShader(type);
    if (!s) {
        errorOut = "glCreateShader failed";
        return 0;
    }
    glShaderSource(s, 1, &src, nullptr);
    glCompileShader(s);
    GLint ok = 0;
    glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        GLint len = 0;
        glGetShaderiv(s, GL_INFO_LOG_LENGTH, &len);
        std::string log(static_cast<size_t>(std::max(1, len)), '\0');
        glGetShaderInfoLog(s, len, nullptr, log.data());
        errorOut = "Shader compile failed: " + log;
        glDeleteShader(s);
        return 0;
    }
    return s;
}

GLuint linkProgram(const char* vsSrc, const char* fsSrc, std::string& errorOut) {
    GLuint vs = compileShader(GL_VERTEX_SHADER, vsSrc, errorOut);
    if (!vs) return 0;
    GLuint fs = compileShader(GL_FRAGMENT_SHADER, fsSrc, errorOut);
    if (!fs) {
        glDeleteShader(vs);
        return 0;
    }
    GLuint prog = glCreateProgram();
    glAttachShader(prog, vs);
    glAttachShader(prog, fs);
    glLinkProgram(prog);
    glDeleteShader(vs);
    glDeleteShader(fs);
    GLint ok = 0;
    glGetProgramiv(prog, GL_LINK_STATUS, &ok);
    if (!ok) {
        GLint len = 0;
        glGetProgramiv(prog, GL_INFO_LOG_LENGTH, &len);
        std::string log(static_cast<size_t>(std::max(1, len)), '\0');
        glGetProgramInfoLog(prog, len, nullptr, log.data());
        errorOut = "Program link failed: " + log;
        glDeleteProgram(prog);
        return 0;
    }
    return prog;
}

void buildMat4Identity(float m[16]) {
    for (int i = 0; i < 16; ++i) m[i] = 0.0f;
    m[0] = m[5] = m[10] = m[15] = 1.0f;
}

void mat4Multiply(const float a[16], const float b[16], float out[16]) {
    float r[16];
    for (int col = 0; col < 4; ++col) {
        for (int row = 0; row < 4; ++row) {
            r[col * 4 + row] =
                a[0 * 4 + row] * b[col * 4 + 0] +
                a[1 * 4 + row] * b[col * 4 + 1] +
                a[2 * 4 + row] * b[col * 4 + 2] +
                a[3 * 4 + row] * b[col * 4 + 3];
        }
    }
    for (int i = 0; i < 16; ++i) out[i] = r[i];
}

void buildTransform2D(
    float translateX,
    float translateY,
    float scaleX,
    float scaleY,
    float rotateDeg,
    float out[16]) {
    const float rad = rotateDeg * 3.1415926535f / 180.0f;
    const float c = std::cos(rad);
    const float s = std::sin(rad);

    float t[16], r[16], sc[16], tr[16];
    buildMat4Identity(t);
    buildMat4Identity(r);
    buildMat4Identity(sc);

    t[12] = translateX;
    t[13] = translateY;
    r[0] = c; r[4] = -s;
    r[1] = s; r[5] = c;
    sc[0] = scaleX;
    sc[5] = scaleY;

    mat4Multiply(t, r, tr);
    mat4Multiply(tr, sc, out);
}

using EglPresentationTimeFunc = EGLBoolean (*)(EGLDisplay, EGLSurface, EGLnsecsANDROID);

}  // namespace

FrameCompositor::~FrameCompositor() {
    release();
}

Status FrameCompositor::initialize(
    ANativeWindow* outputWindow,
    int32_t width,
    int32_t height,
    bool recordable,
    std::string& errorOut) {
    release();
    width_ = std::max(16, width);
    height_ = std::max(16, height);
    recordable_ = recordable;

    eglDisplay_ = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (eglDisplay_ == EGL_NO_DISPLAY) {
        errorOut = "eglGetDisplay failed";
        return Status::GlError;
    }
    EGLint major = 0, minor = 0;
    if (!eglInitialize(eglDisplay_, &major, &minor)) {
        errorOut = "eglInitialize failed";
        return Status::GlError;
    }

    const EGLint configAttribs[] = {
        EGL_RED_SIZE, 8,
        EGL_GREEN_SIZE, 8,
        EGL_BLUE_SIZE, 8,
        EGL_ALPHA_SIZE, 8,
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
        EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
        kEglRecordableAndroid, recordable ? EGL_TRUE : EGL_DONT_CARE,
        EGL_NONE
    };
    EGLint numConfigs = 0;
    if (!eglChooseConfig(eglDisplay_, configAttribs, &eglConfig_, 1, &numConfigs) || numConfigs <= 0) {
        errorOut = "eglChooseConfig failed";
        return Status::GlError;
    }

    const EGLint ctxAttribs[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
    eglContext_ = eglCreateContext(eglDisplay_, eglConfig_, EGL_NO_CONTEXT, ctxAttribs);
    if (eglContext_ == EGL_NO_CONTEXT) {
        errorOut = "eglCreateContext failed";
        return Status::GlError;
    }

    if (outputWindow) {
        eglSurface_ = eglCreateWindowSurface(eglDisplay_, eglConfig_, outputWindow, nullptr);
        if (eglSurface_ == EGL_NO_SURFACE) {
            errorOut = "eglCreateWindowSurface failed";
            return Status::GlError;
        }
        if (!eglMakeCurrent(eglDisplay_, eglSurface_, eglSurface_, eglContext_)) {
            errorOut = "eglMakeCurrent failed";
            return Status::GlError;
        }
    }

    if (!compilePrograms(errorOut)) {
        release();
        return Status::GlError;
    }

    // Interleaved quad: (x, y, u, v)
    static constexpr float kQuad[] = {
        -1.0f, -1.0f, 0.0f, 0.0f,
         1.0f, -1.0f, 1.0f, 0.0f,
        -1.0f,  1.0f, 0.0f, 1.0f,
         1.0f,  1.0f, 1.0f, 1.0f,
    };
    glGenVertexArrays(1, &vao_);
    glGenBuffers(1, &vbo_);
    glBindVertexArray(vao_);
    glBindBuffer(GL_ARRAY_BUFFER, vbo_);
    glBufferData(GL_ARRAY_BUFFER, sizeof(kQuad), kQuad, GL_STATIC_DRAW);
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 4 * sizeof(float), nullptr);
    glEnableVertexAttribArray(1);
    glVertexAttribPointer(1, 2, GL_FLOAT, GL_FALSE, 4 * sizeof(float), reinterpret_cast<const void*>(2 * sizeof(float)));
    glBindVertexArray(0);

    return Status::Ok;
}

Status FrameCompositor::attachWindow(ANativeWindow* outputWindow, int32_t width, int32_t height, std::string& errorOut) {
    if (eglDisplay_ == EGL_NO_DISPLAY || eglContext_ == EGL_NO_CONTEXT) {
        return initialize(outputWindow, width, height, recordable_, errorOut);
    }
    if (eglSurface_ != EGL_NO_SURFACE) {
        eglMakeCurrent(eglDisplay_, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        eglDestroySurface(eglDisplay_, eglSurface_);
        eglSurface_ = EGL_NO_SURFACE;
    }
    if (!outputWindow) return Status::Ok;
    width_ = std::max(16, width);
    height_ = std::max(16, height);
    eglSurface_ = eglCreateWindowSurface(eglDisplay_, eglConfig_, outputWindow, nullptr);
    if (eglSurface_ == EGL_NO_SURFACE) {
        errorOut = "eglCreateWindowSurface failed";
        return Status::GlError;
    }
    if (!eglMakeCurrent(eglDisplay_, eglSurface_, eglSurface_, eglContext_)) {
        errorOut = "eglMakeCurrent failed";
        return Status::GlError;
    }
    return Status::Ok;
}

bool FrameCompositor::compilePrograms(std::string& errorOut) {
    oesProgram_ = linkProgram(kOesVertexShader, kOesFragmentShader, errorOut);
    if (!oesProgram_) return false;
    overlayProgram_ = linkProgram(kOverlayVertexShader, kOverlayFragmentShader, errorOut);
    if (!overlayProgram_) return false;
    transitionProgram_ = linkProgram(kTransitionVertexShader, kTransitionFragmentShader, errorOut);
    if (!transitionProgram_) return false;
    adjProgram_ = linkProgram(kTransitionVertexShader, kAdjFragmentShader, errorOut);
    return adjProgram_ != 0;
}

GLuint FrameCompositor::createExternalOesTexture() {
    GLuint tex = 0;
    glGenTextures(1, &tex);
    glBindTexture(GL_TEXTURE_EXTERNAL_OES, tex);
    glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    createdOesTextures_.push_back(tex);
    return tex;
}

GLuint FrameCompositor::getOrLoadOverlayTexture(const std::string& path, int32_t width, int32_t height) {
    if (path.empty() || width <= 0 || height <= 0) return 0;
    auto it = overlayCache_.find(path);
    if (it != overlayCache_.end()) return it->second.id;

    std::ifstream ifs(path, std::ios::binary);
    if (!ifs) return 0;
    const size_t expected = static_cast<size_t>(width) * static_cast<size_t>(height) * 4;
    std::vector<uint8_t> rgba(expected);
    ifs.read(reinterpret_cast<char*>(rgba.data()), static_cast<std::streamsize>(expected));
    if (static_cast<size_t>(ifs.gcount()) != expected) return 0;

    GLuint tex = 0;
    glGenTextures(1, &tex);
    glBindTexture(GL_TEXTURE_2D, tex);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, rgba.data());
    overlayCache_[path] = CachedTex{tex, width, height, 0};
    return tex;
}

GLuint FrameCompositor::getOrLoadLutTexture(const std::string& path, int32_t& outSize) {
    outSize = 0;
    if (path.empty()) return 0;
    auto it = lutCache_.find(path);
    if (it != lutCache_.end()) {
        outSize = it->second.size;
        return it->second.id;
    }

    Lut3DAtlas atlas;
    std::string err;
    if (!loadCubeLutFile(path, atlas, err) || !atlas.valid()) {
        lutCache_[path] = CachedTex{0, 0, 0, 0};
        return 0;
    }

    GLuint tex = 0;
    glGenTextures(1, &tex);
    glBindTexture(GL_TEXTURE_2D, tex);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, atlas.width, atlas.height, 0, GL_RGBA, GL_UNSIGNED_BYTE, atlas.rgba.data());
    lutCache_[path] = CachedTex{tex, atlas.width, atlas.height, atlas.size};
    outSize = atlas.size;
    return tex;
}

void FrameCompositor::drawQuadOes(
    GLuint oesTex,
    const float stMatrix[16],
    const FrameDrawParams& params,
    float xShiftNdc,
    float yShiftNdc,
    float extraScale,
    float extraRotDeg,
    float alpha) {
    const int32_t totalRot = ((params.srcRotationDeg + params.clipRotationDeg) % 360 + 360) % 360;
    const bool swapped = (totalRot == 90 || totalRot == 270);
    const float cropW = params.hasCrop ? static_cast<float>(params.crop.right - params.crop.left) : 1.0f;
    const float cropH = params.hasCrop ? static_cast<float>(params.crop.bottom - params.crop.top) : 1.0f;
    const float effSrcW = std::max(1.0f, static_cast<float>(swapped ? params.srcHeight : params.srcWidth) * (swapped ? cropH : cropW));
    const float effSrcH = std::max(1.0f, static_cast<float>(swapped ? params.srcWidth : params.srcHeight) * (swapped ? cropW : cropH));
    const float dstW = static_cast<float>(width_);
    const float dstH = static_cast<float>(height_);

    const float srcAspect = effSrcW / effSrcH;
    const float dstAspect = dstW / dstH;
    const bool cover = (params.canvas.fit == "COVER");
    float scaleX = 1.0f;
    float scaleY = 1.0f;
    if (cover) {
        if (srcAspect > dstAspect) scaleX = srcAspect / dstAspect;
        else scaleY = dstAspect / srcAspect;
    } else {
        if (srcAspect > dstAspect) scaleY = dstAspect / srcAspect;
        else scaleX = srcAspect / dstAspect;
    }
    scaleX *= params.scaleX * extraScale;
    scaleY *= params.scaleY * extraScale;
    if (params.flipH) scaleX = -scaleX;
    if (params.flipV) scaleY = -scaleY;

    const float totalXShift = ((params.posX - 0.5f) * 2.0f) + xShiftNdc;
    const float totalYShift = ((0.5f - params.posY) * 2.0f) + yShiftNdc;
    const float totalRotDeg = -static_cast<float>(params.clipRotationDeg) - params.transformRotationDeg + extraRotDeg;

    float transform[16];
    buildTransform2D(totalXShift, totalYShift, scaleX, scaleY, totalRotDeg, transform);

    glUseProgram(oesProgram_);
    glUniformMatrix4fv(glGetUniformLocation(oesProgram_, "uStMatrix"), 1, GL_FALSE, stMatrix);
    glUniformMatrix4fv(glGetUniformLocation(oesProgram_, "uTransform"), 1, GL_FALSE, transform);

    const float cL = params.hasCrop ? static_cast<float>(params.crop.left) : 0.0f;
    const float cT = params.hasCrop ? static_cast<float>(params.crop.top) : 0.0f;
    const float cR = params.hasCrop ? static_cast<float>(params.crop.right) : 1.0f;
    const float cB = params.hasCrop ? static_cast<float>(params.crop.bottom) : 1.0f;
    glUniform4f(glGetUniformLocation(oesProgram_, "uCropRect"), cL, cT, cR, cB);
    glUniform2f(glGetUniformLocation(oesProgram_, "uTexelStep"), 1.0f / std::max(1.0f, dstW), 1.0f / std::max(1.0f, dstH));

    const auto& adj = params.adjustments;
    glUniform1f(glGetUniformLocation(oesProgram_, "uBrightness"), static_cast<float>(params.filter.brightness + adj.brightness));
    glUniform1f(glGetUniformLocation(oesProgram_, "uContrast"), static_cast<float>(params.filter.contrast + adj.contrast * 0.5));
    glUniform1f(glGetUniformLocation(oesProgram_, "uSaturation"), static_cast<float>(params.filter.saturation + adj.saturation));
    glUniform1f(glGetUniformLocation(oesProgram_, "uVibrance"), static_cast<float>(adj.vibrance));
    glUniform1f(glGetUniformLocation(oesProgram_, "uExposure"), static_cast<float>(adj.exposure));
    glUniform1f(glGetUniformLocation(oesProgram_, "uHighlights"), static_cast<float>(adj.highlights));
    glUniform1f(glGetUniformLocation(oesProgram_, "uShadows"), static_cast<float>(adj.shadows));
    glUniform1f(glGetUniformLocation(oesProgram_, "uWhites"), static_cast<float>(adj.whites));
    glUniform1f(glGetUniformLocation(oesProgram_, "uBlacks"), static_cast<float>(adj.blacks));
    glUniform1f(glGetUniformLocation(oesProgram_, "uTemperature"), static_cast<float>(adj.temperature));
    glUniform1f(glGetUniformLocation(oesProgram_, "uTint"), static_cast<float>(adj.tint));
    glUniform1f(glGetUniformLocation(oesProgram_, "uVignette"), static_cast<float>(adj.vignette));
    glUniform1f(glGetUniformLocation(oesProgram_, "uFade"), static_cast<float>(adj.fade));
    glUniform1f(glGetUniformLocation(oesProgram_, "uSharpen"), static_cast<float>(adj.sharpen));
    glUniform1f(glGetUniformLocation(oesProgram_, "uGrain"), static_cast<float>(adj.grain));
    glUniform4f(
        glGetUniformLocation(oesProgram_, "uWheelShadow"),
        static_cast<float>(adj.wheels.shadows.r),
        static_cast<float>(adj.wheels.shadows.g),
        static_cast<float>(adj.wheels.shadows.b),
        static_cast<float>(adj.wheels.shadows.luminance));
    glUniform4f(
        glGetUniformLocation(oesProgram_, "uWheelMid"),
        static_cast<float>(adj.wheels.midtones.r),
        static_cast<float>(adj.wheels.midtones.g),
        static_cast<float>(adj.wheels.midtones.b),
        static_cast<float>(adj.wheels.midtones.luminance));
    glUniform4f(
        glGetUniformLocation(oesProgram_, "uWheelHigh"),
        static_cast<float>(adj.wheels.highlights.r),
        static_cast<float>(adj.wheels.highlights.g),
        static_cast<float>(adj.wheels.highlights.b),
        static_cast<float>(adj.wheels.highlights.luminance));

    int32_t loadedLutSize = 0;
    const GLuint lutTex = (!adj.lutPath.empty()) ? getOrLoadLutTexture(adj.lutPath, loadedLutSize) : 0;
    glActiveTexture(GL_TEXTURE1);
    glBindTexture(GL_TEXTURE_2D, lutTex);
    glUniform1i(glGetUniformLocation(oesProgram_, "uLutTex"), 1);
    glUniform1i(glGetUniformLocation(oesProgram_, "uLutSize"), lutTex ? loadedLutSize : 0);
    glUniform1f(glGetUniformLocation(oesProgram_, "uLutIntensity"), lutTex ? static_cast<float>(adj.lutIntensity) : 0.0f);

    uploadCurveLutIfNeeded(adj, oesProgram_, 2);

    glUniform1i(glGetUniformLocation(oesProgram_, "uFilterPreset"), presetToIndex(params.filter.preset));
    glUniform1f(glGetUniformLocation(oesProgram_, "uFilterIntensity"), static_cast<float>(params.filter.intensity));
    glUniform1f(glGetUniformLocation(oesProgram_, "uAlpha"), alpha * std::clamp(params.opacity, 0.0f, 1.0f));

    const int transIdx = (params.transition.isEnabled() && params.transitionProgress < 1.0f)
        ? transitionKindToIndex(params.transition.kind)
        : 0;
    glUniform1i(glGetUniformLocation(oesProgram_, "uTransKind"), transIdx);
    glUniform1f(glGetUniformLocation(oesProgram_, "uTransProgress"), std::clamp(params.transitionProgress, 0.0f, 1.0f));

    int effIds[4] = {0, 0, 0, 0};
    float effInts[4] = {0.0f, 0.0f, 0.0f, 0.0f};
    float effTimes[4] = {0.0f, 0.0f, 0.0f, 0.0f};
    const size_t nEff = std::min<size_t>(4, params.activeEffects.size());
    for (size_t i = 0; i < nEff; ++i) {
        effIds[i] = effectIdToIndex(params.activeEffects[i].effectId);
        effInts[i] = params.activeEffects[i].intensity;
        effTimes[i] = params.activeEffects[i].timeSec;
    }
    glUniform1iv(glGetUniformLocation(oesProgram_, "uEffIds"), 4, effIds);
    glUniform4fv(glGetUniformLocation(oesProgram_, "uEffInts"), 1, effInts);
    glUniform4fv(glGetUniformLocation(oesProgram_, "uEffTimes"), 1, effTimes);
    glUniform1f(glGetUniformLocation(oesProgram_, "uEffectTimeSec"), static_cast<float>(static_cast<double>(params.presentationTimeNs) / 1.0e9));

    glUniform1i(glGetUniformLocation(oesProgram_, "uMaskShape"), maskShapeToIndex(params.mask.shape));
    glUniform4f(
        glGetUniformLocation(oesProgram_, "uMaskRect"),
        static_cast<float>(params.mask.centerX),
        static_cast<float>(params.mask.centerY),
        static_cast<float>(params.mask.width),
        static_cast<float>(params.mask.height));
    glUniform1f(glGetUniformLocation(oesProgram_, "uMaskCornerRadius"), static_cast<float>(params.mask.cornerRadius));
    glUniform1f(
        glGetUniformLocation(oesProgram_, "uMaskRotationRad"),
        static_cast<float>(params.mask.rotationDeg * 3.1415926535 / 180.0));
    glUniform1f(glGetUniformLocation(oesProgram_, "uMaskFeather"), static_cast<float>(params.mask.feather));
    glUniform1i(glGetUniformLocation(oesProgram_, "uMaskInvert"), params.mask.invert ? 1 : 0);

    glUniform1i(glGetUniformLocation(oesProgram_, "uChromaEnabled"), params.chromaKey.enabled ? 1 : 0);
    const uint32_t ck = params.chromaKey.keyColorArgb;
    glUniform3f(
        glGetUniformLocation(oesProgram_, "uChromaKey"),
        static_cast<float>((ck >> 16) & 0xFF) / 255.0f,
        static_cast<float>((ck >> 8) & 0xFF) / 255.0f,
        static_cast<float>(ck & 0xFF) / 255.0f);
    glUniform1f(glGetUniformLocation(oesProgram_, "uChromaStrength"), static_cast<float>(params.chromaKey.strength));
    glUniform1f(glGetUniformLocation(oesProgram_, "uChromaShadow"), static_cast<float>(params.chromaKey.shadow));
    glUniform1f(glGetUniformLocation(oesProgram_, "uChromaSpill"), static_cast<float>(params.chromaKey.edgeSpill));

    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_EXTERNAL_OES, oesTex);
    glUniform1i(glGetUniformLocation(oesProgram_, "uTex"), 0);

    glBindVertexArray(vao_);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    glBindVertexArray(0);
}

void FrameCompositor::uploadCurveLutIfNeeded(
    const ColorAdjustmentsNative& adj,
    GLuint program,
    int texUnit) {
    auto toFloatVec = [](const std::vector<double>& src) {
        std::vector<float> dst;
        dst.reserve(src.size());
        for (double v : src) dst.push_back(static_cast<float>(v));
        return dst;
    };
    const std::vector<float> lumaPts = toFloatVec(adj.curves.lumaPoints);
    const std::vector<float> redPts = toFloatVec(adj.curves.redPoints);
    const std::vector<float> greenPts = toFloatVec(adj.curves.greenPoints);
    const std::vector<float> bluePts = toFloatVec(adj.curves.bluePoints);
    const bool hasCustomCurve =
        !isToneCurveChannelIdentity(lumaPts) ||
        !isToneCurveChannelIdentity(redPts) ||
        !isToneCurveChannelIdentity(greenPts) ||
        !isToneCurveChannelIdentity(bluePts);
    glActiveTexture(GL_TEXTURE0 + texUnit);
    if (hasCustomCurve) {
        std::vector<uint8_t> curveRgba;
        buildToneCurveRgba(lumaPts, redPts, greenPts, bluePts, curveRgba);
        if (!curveLutTex_) {
            glGenTextures(1, &curveLutTex_);
            glBindTexture(GL_TEXTURE_2D, curveLutTex_);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, 256, 1, 0, GL_RGBA, GL_UNSIGNED_BYTE, curveRgba.data());
            lastCurveRgba_ = std::move(curveRgba);
        } else {
            glBindTexture(GL_TEXTURE_2D, curveLutTex_);
            if (curveRgba != lastCurveRgba_) {
                glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, 256, 1, GL_RGBA, GL_UNSIGNED_BYTE, curveRgba.data());
                lastCurveRgba_ = std::move(curveRgba);
            }
        }
        glUniform1i(glGetUniformLocation(program, "uHasCurveLut"), 1);
    } else {
        glBindTexture(GL_TEXTURE_2D, curveLutTex_);
        glUniform1i(glGetUniformLocation(program, "uHasCurveLut"), 0);
    }
    glUniform1i(glGetUniformLocation(program, "uCurveLutTex"), texUnit);
}

void FrameCompositor::drawOverlayQuad(GLuint tex, const OverlayDrawItem& item, int32_t canvasW, int32_t canvasH) {
    if (!tex || canvasW <= 0 || canvasH <= 0) return;
    const float ndcX = item.centerX * 2.0f - 1.0f;
    const float ndcY = 1.0f - item.centerY * 2.0f;
    const float scaleX = (static_cast<float>(item.width) / static_cast<float>(canvasW)) * item.scale;
    const float scaleY = (static_cast<float>(item.height) / static_cast<float>(canvasH)) * item.scaleY;

    float transform[16];
    buildTransform2D(ndcX, ndcY, scaleX, scaleY, -item.rotationDeg, transform);

    glUseProgram(overlayProgram_);
    glUniformMatrix4fv(glGetUniformLocation(overlayProgram_, "uTransform"), 1, GL_FALSE, transform);
    glUniform1f(glGetUniformLocation(overlayProgram_, "uOpacity"), std::clamp(item.opacity, 0.0f, 1.0f));
    glUniform1i(glGetUniformLocation(overlayProgram_, "uMaskShape"), maskShapeToIndex(item.mask.shape));
    glUniform4f(
        glGetUniformLocation(overlayProgram_, "uMaskRect"),
        static_cast<float>(item.mask.centerX),
        static_cast<float>(item.mask.centerY),
        static_cast<float>(item.mask.width),
        static_cast<float>(item.mask.height));
    glUniform1f(glGetUniformLocation(overlayProgram_, "uMaskCornerRadius"), static_cast<float>(item.mask.cornerRadius));
    glUniform1f(
        glGetUniformLocation(overlayProgram_, "uMaskRotationRad"),
        static_cast<float>(item.mask.rotationDeg * 3.1415926535 / 180.0));
    glUniform1f(glGetUniformLocation(overlayProgram_, "uMaskFeather"), static_cast<float>(item.mask.feather));
    glUniform1i(glGetUniformLocation(overlayProgram_, "uMaskInvert"), item.mask.invert ? 1 : 0);

    glUniform1i(glGetUniformLocation(overlayProgram_, "uChromaEnabled"), item.chromaKey.enabled ? 1 : 0);
    const uint32_t ck = item.chromaKey.keyColorArgb;
    glUniform3f(
        glGetUniformLocation(overlayProgram_, "uChromaKey"),
        static_cast<float>((ck >> 16) & 0xFF) / 255.0f,
        static_cast<float>((ck >> 8) & 0xFF) / 255.0f,
        static_cast<float>(ck & 0xFF) / 255.0f);
    glUniform1f(glGetUniformLocation(overlayProgram_, "uChromaStrength"), static_cast<float>(item.chromaKey.strength));
    glUniform1f(glGetUniformLocation(overlayProgram_, "uChromaShadow"), static_cast<float>(item.chromaKey.shadow));
    glUniform1f(glGetUniformLocation(overlayProgram_, "uChromaSpill"), static_cast<float>(item.chromaKey.edgeSpill));

    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, tex);
    glUniform1i(glGetUniformLocation(overlayProgram_, "uTex"), 0);

    glBindVertexArray(vao_);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    glBindVertexArray(0);
}

void FrameCompositor::drawPipOesOverlay(const OverlayDrawItem& item, const CanvasSpec& canvas, int64_t ptsNs) {
    if (!item.oesTex || item.srcWidth <= 0 || item.srcHeight <= 0) return;
    FrameDrawParams pipParams{};
    pipParams.srcWidth = item.srcWidth;
    pipParams.srcHeight = item.srcHeight;
    pipParams.srcRotationDeg = item.srcRotationDeg;
    pipParams.canvas = canvas;
    pipParams.canvas.fit = "CONTAIN";
    pipParams.adjustments = item.adjustments;
    pipParams.mask = item.mask;
    pipParams.chromaKey = item.chromaKey;
    pipParams.blendMode = item.blendMode.empty() ? "NORMAL" : item.blendMode;
    pipParams.opacity = item.opacity;
    pipParams.posX = item.centerX;
    pipParams.posY = item.centerY;
    pipParams.scaleX = item.scale;
    pipParams.scaleY = item.scaleY;
    pipParams.transformRotationDeg = item.rotationDeg;
    pipParams.presentationTimeNs = ptsNs;
    applyBlendMode(pipParams.blendMode);
    drawQuadOes(item.oesTex, item.stMatrix, pipParams, 0.0f, 0.0f, 1.0f, 0.0f, 1.0f);
}

bool FrameCompositor::ensureAdjFbo(std::string& errorOut) {
    if (adjFbo_ && adjTex_ && adjFboWidth_ == width_ && adjFboHeight_ == height_) {
        return true;
    }
    destroyAdjFbo();
    glGenTextures(1, &adjTex_);
    glBindTexture(GL_TEXTURE_2D, adjTex_);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, width_, height_, 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
    glGenFramebuffers(1, &adjFbo_);
    glBindFramebuffer(GL_FRAMEBUFFER, adjFbo_);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, adjTex_, 0);
    const GLenum st = glCheckFramebufferStatus(GL_FRAMEBUFFER);
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    if (st != GL_FRAMEBUFFER_COMPLETE) {
        destroyAdjFbo();
        errorOut = "Failed to initialize adjustment FBO";
        return false;
    }
    adjFboWidth_ = width_;
    adjFboHeight_ = height_;
    return true;
}

void FrameCompositor::destroyAdjFbo() {
    if (adjFbo_) { glDeleteFramebuffers(1, &adjFbo_); adjFbo_ = 0; }
    if (adjTex_) { glDeleteTextures(1, &adjTex_); adjTex_ = 0; }
    adjFboWidth_ = 0;
    adjFboHeight_ = 0;
}

void FrameCompositor::applyAdjustmentPass(
    const OverlayDrawItem& item,
    int64_t ptsNs,
    bool sceneAlreadyInAdjFbo) {
    if (!adjProgram_ || !adjFbo_ || !adjTex_) return;
    if (!sceneAlreadyInAdjFbo) {
        glBindFramebuffer(GL_READ_FRAMEBUFFER, 0);
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, adjFbo_);
        glBlitFramebuffer(0, 0, width_, height_, 0, 0, width_, height_, GL_COLOR_BUFFER_BIT, GL_NEAREST);
    }
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    glViewport(0, 0, width_, height_);
    glDisable(GL_BLEND);

    glUseProgram(adjProgram_);
    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, adjTex_);
    glUniform1i(glGetUniformLocation(adjProgram_, "uSceneTex"), 0);
    glUniform2f(glGetUniformLocation(adjProgram_, "uTexelStep"),
                1.0f / std::max(1.0f, static_cast<float>(width_)),
                1.0f / std::max(1.0f, static_cast<float>(height_)));

    const auto& adj = item.adjustments;
    glUniform1f(glGetUniformLocation(adjProgram_, "uBrightness"), static_cast<float>(adj.brightness));
    glUniform1f(glGetUniformLocation(adjProgram_, "uContrast"), static_cast<float>(1.0 + adj.contrast * 0.5));
    glUniform1f(glGetUniformLocation(adjProgram_, "uSaturation"), static_cast<float>(1.0 + adj.saturation));
    glUniform1f(glGetUniformLocation(adjProgram_, "uVibrance"), static_cast<float>(adj.vibrance));
    glUniform1f(glGetUniformLocation(adjProgram_, "uExposure"), static_cast<float>(adj.exposure));
    glUniform1f(glGetUniformLocation(adjProgram_, "uHighlights"), static_cast<float>(adj.highlights));
    glUniform1f(glGetUniformLocation(adjProgram_, "uShadows"), static_cast<float>(adj.shadows));
    glUniform1f(glGetUniformLocation(adjProgram_, "uWhites"), static_cast<float>(adj.whites));
    glUniform1f(glGetUniformLocation(adjProgram_, "uBlacks"), static_cast<float>(adj.blacks));
    glUniform1f(glGetUniformLocation(adjProgram_, "uTemperature"), static_cast<float>(adj.temperature));
    glUniform1f(glGetUniformLocation(adjProgram_, "uTint"), static_cast<float>(adj.tint));
    glUniform1f(glGetUniformLocation(adjProgram_, "uVignette"), static_cast<float>(adj.vignette));
    glUniform1f(glGetUniformLocation(adjProgram_, "uFade"), static_cast<float>(adj.fade));
    glUniform1f(glGetUniformLocation(adjProgram_, "uSharpen"), static_cast<float>(adj.sharpen));
    glUniform1f(glGetUniformLocation(adjProgram_, "uGrain"), static_cast<float>(adj.grain));
    glUniform4f(
        glGetUniformLocation(adjProgram_, "uWheelShadow"),
        static_cast<float>(adj.wheels.shadows.r),
        static_cast<float>(adj.wheels.shadows.g),
        static_cast<float>(adj.wheels.shadows.b),
        static_cast<float>(adj.wheels.shadows.luminance));
    glUniform4f(
        glGetUniformLocation(adjProgram_, "uWheelMid"),
        static_cast<float>(adj.wheels.midtones.r),
        static_cast<float>(adj.wheels.midtones.g),
        static_cast<float>(adj.wheels.midtones.b),
        static_cast<float>(adj.wheels.midtones.luminance));
    glUniform4f(
        glGetUniformLocation(adjProgram_, "uWheelHigh"),
        static_cast<float>(adj.wheels.highlights.r),
        static_cast<float>(adj.wheels.highlights.g),
        static_cast<float>(adj.wheels.highlights.b),
        static_cast<float>(adj.wheels.highlights.luminance));

    int32_t loadedLutSize = 0;
    const GLuint lutTex = (!adj.lutPath.empty()) ? getOrLoadLutTexture(adj.lutPath, loadedLutSize) : 0;
    glActiveTexture(GL_TEXTURE1);
    glBindTexture(GL_TEXTURE_2D, lutTex);
    glUniform1i(glGetUniformLocation(adjProgram_, "uLutTex"), 1);
    glUniform1i(glGetUniformLocation(adjProgram_, "uLutSize"), lutTex ? loadedLutSize : 0);
    glUniform1f(glGetUniformLocation(adjProgram_, "uLutIntensity"), lutTex ? static_cast<float>(adj.lutIntensity) : 0.0f);

    uploadCurveLutIfNeeded(adj, adjProgram_, 2);

    glUniform1f(glGetUniformLocation(adjProgram_, "uEffectTimeSec"), static_cast<float>(static_cast<double>(ptsNs) / 1.0e9));
    glUniform1f(glGetUniformLocation(adjProgram_, "uOpacity"), std::clamp(item.opacity, 0.0f, 1.0f));

    glBindVertexArray(vao_);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    glBindVertexArray(0);

    glEnable(GL_BLEND);
    glBlendEquation(GL_FUNC_ADD);
    glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
}

Status FrameCompositor::drawFrame(
    GLuint oesTextureId,
    const float stMatrix[16],
    const FrameDrawParams& params,
    std::string& errorOut) {
    if (eglSurface_ == EGL_NO_SURFACE) {
        errorOut = "No active EGLSurface";
        return Status::GlError;
    }

    int firstAdjIdx = -1;
    for (size_t i = 0; i < params.activeOverlays.size(); ++i) {
        const auto& ov = params.activeOverlays[i];
        if (ov.kind == "ADJUSTMENT" && ov.hasAdjustments && ov.opacity > 0.001f) {
            firstAdjIdx = static_cast<int>(i);
            break;
        }
    }
    const bool useAdjFbo = (firstAdjIdx >= 0) && ensureAdjFbo(errorOut);
    if (firstAdjIdx >= 0 && !useAdjFbo) {
        errorOut.clear();
    }

    glBindFramebuffer(GL_FRAMEBUFFER, useAdjFbo ? adjFbo_ : 0);
    glViewport(0, 0, width_, height_);
    const uint32_t bg = params.canvas.bgColorArgb;
    const float bgR = static_cast<float>((bg >> 16) & 0xFF) / 255.0f;
    const float bgG = static_cast<float>((bg >> 8) & 0xFF) / 255.0f;
    const float bgB = static_cast<float>(bg & 0xFF) / 255.0f;
    glClearColor(bgR, bgG, bgB, 1.0f);
    glClear(GL_COLOR_BUFFER_BIT);

    glEnable(GL_BLEND);
    glBlendEquation(GL_FUNC_ADD);
    glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);

    float alpha = 1.0f;
    float xShift = 0.0f;
    float yShift = 0.0f;
    float extraScale = 1.0f;
    float extraRotDeg = 0.0f;
    if (params.transition.isEnabled() && params.transitionProgress < 1.0f) {
        const float p = std::clamp(params.transitionProgress, 0.0f, 1.0f);
        const float eased = 1.0f - (1.0f - p) * (1.0f - p);
        const std::string& kind = params.transition.kind;
        if (kind == "CROSSFADE" || kind == "BLUR_DISSOLVE") {
            alpha = eased;
        } else if (kind == "SLIDE_LEFT" || kind == "PUSH_LEFT" || kind == "WHIP_PAN") {
            xShift = (1.0f - eased) * 2.0f;
        } else if (kind == "SLIDE_RIGHT") {
            xShift = -(1.0f - eased) * 2.0f;
        } else if (kind == "SLIDE_UP") {
            yShift = -(1.0f - eased) * 2.0f;
        } else if (kind == "SLIDE_DOWN") {
            yShift = (1.0f - eased) * 2.0f;
        } else if (kind == "ZOOM_IN") {
            extraScale = 0.55f + 0.45f * eased;
            alpha = eased;
        } else if (kind == "ZOOM_OUT") {
            extraScale = 1.55f - 0.55f * eased;
            alpha = eased;
        } else if (kind == "SPIN") {
            extraScale = 0.45f + 0.55f * eased;
            extraRotDeg = (1.0f - eased) * 180.0f;
            alpha = eased;
        }
    }

    applyBlendMode(params.blendMode);
    drawQuadOes(oesTextureId, stMatrix, params, xShift, yShift, extraScale, extraRotDeg, alpha);

    bool consumedFirstAdj = false;
    for (size_t i = 0; i < params.activeOverlays.size(); ++i) {
        const auto& ov = params.activeOverlays[i];
        if (ov.kind == "ADJUSTMENT") {
            if (useAdjFbo && ov.hasAdjustments && ov.opacity > 0.001f) {
                applyAdjustmentPass(ov, params.presentationTimeNs, !consumedFirstAdj);
                consumedFirstAdj = true;
            }
            continue;
        }
        if (ov.kind == "PIP_VIDEO") {
            if (ov.oesTex != 0) {
                drawPipOesOverlay(ov, params.canvas, params.presentationTimeNs);
            }
            continue;
        }
        if (ov.bitmapPath.empty()) continue;
        const GLuint tex = getOrLoadOverlayTexture(ov.bitmapPath, ov.width, ov.height);
        if (tex) {
            applyBlendMode(ov.blendMode);
            drawOverlayQuad(tex, ov, width_, height_);
        }
    }

    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    glBlendEquation(GL_FUNC_ADD);
    glDisable(GL_BLEND);
    return Status::Ok;
}

bool FrameCompositor::ensureTransitionFbos(std::string& errorOut) {
    if (fromFbo_ && toFbo_ && fboWidth_ == width_ && fboHeight_ == height_) {
        return true;
    }
    destroyTransitionFbos();
    auto createTarget = [&](GLuint& fbo, GLuint& tex) -> bool {
        glGenTextures(1, &tex);
        glBindTexture(GL_TEXTURE_2D, tex);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, width_, height_, 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
        glGenFramebuffers(1, &fbo);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0);
        const GLenum st = glCheckFramebufferStatus(GL_FRAMEBUFFER);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        return st == GL_FRAMEBUFFER_COMPLETE;
    };
    if (!createTarget(fromFbo_, fromTex_) || !createTarget(toFbo_, toTex_)) {
        destroyTransitionFbos();
        errorOut = "Failed to initialize transition FBOs";
        return false;
    }
    fboWidth_ = width_;
    fboHeight_ = height_;
    return true;
}

void FrameCompositor::destroyTransitionFbos() {
    if (fromFbo_) { glDeleteFramebuffers(1, &fromFbo_); fromFbo_ = 0; }
    if (fromTex_) { glDeleteTextures(1, &fromTex_); fromTex_ = 0; }
    if (toFbo_) { glDeleteFramebuffers(1, &toFbo_); toFbo_ = 0; }
    if (toTex_) { glDeleteTextures(1, &toTex_); toTex_ = 0; }
    fboWidth_ = 0;
    fboHeight_ = 0;
}

void FrameCompositor::drawClipToFbo(
    GLuint fbo,
    GLuint oesTex,
    const float stMatrix[16],
    const FrameDrawParams& params) {
    glBindFramebuffer(GL_FRAMEBUFFER, fbo);
    glViewport(0, 0, width_, height_);
    const uint32_t bg = params.canvas.bgColorArgb;
    const float bgR = static_cast<float>((bg >> 16) & 0xFF) / 255.0f;
    const float bgG = static_cast<float>((bg >> 8) & 0xFF) / 255.0f;
    const float bgB = static_cast<float>(bg & 0xFF) / 255.0f;
    glClearColor(bgR, bgG, bgB, 1.0f);
    glClear(GL_COLOR_BUFFER_BIT);

    glEnable(GL_BLEND);
    applyBlendMode(params.blendMode);

    FrameDrawParams clean = params;
    clean.transition = TransitionSpec{};
    clean.transitionProgress = 1.0f;
    drawQuadOes(oesTex, stMatrix, clean, 0.0f, 0.0f, 1.0f, 0.0f, 1.0f);

    glBlendEquation(GL_FUNC_ADD);
    glDisable(GL_BLEND);
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
}

Status FrameCompositor::renderClipToFromFbo(
    GLuint oesTextureId,
    const float stMatrix[16],
    const FrameDrawParams& params,
    std::string& errorOut) {
    if (eglSurface_ == EGL_NO_SURFACE) {
        errorOut = "No active EGLSurface";
        return Status::GlError;
    }
    if (!ensureTransitionFbos(errorOut)) {
        return Status::GlError;
    }
    drawClipToFbo(fromFbo_, oesTextureId, stMatrix, params);
    return Status::Ok;
}

Status FrameCompositor::renderTransition(
    GLuint fromOesTex,
    const float* fromStMatrix,
    const FrameDrawParams* fromParams,
    GLuint toOesTex,
    const float toStMatrix[16],
    const FrameDrawParams& toParams,
    const TransitionSpec& transition,
    float progress,
    float timeSec,
    std::string& errorOut) {
    if (eglSurface_ == EGL_NO_SURFACE) {
        errorOut = "No active EGLSurface";
        return Status::GlError;
    }
    if (!ensureTransitionFbos(errorOut)) {
        return Status::GlError;
    }

    if (fromOesTex != 0 && fromStMatrix != nullptr && fromParams != nullptr) {
        drawClipToFbo(fromFbo_, fromOesTex, fromStMatrix, *fromParams);
    }
    drawClipToFbo(toFbo_, toOesTex, toStMatrix, toParams);

    int firstAdjIdx = -1;
    for (size_t i = 0; i < toParams.activeOverlays.size(); ++i) {
        const auto& ov = toParams.activeOverlays[i];
        if (ov.kind == "ADJUSTMENT" && ov.hasAdjustments && ov.opacity > 0.001f) {
            firstAdjIdx = static_cast<int>(i);
            break;
        }
    }
    const bool useAdjFbo = (firstAdjIdx >= 0) && ensureAdjFbo(errorOut);
    if (firstAdjIdx >= 0 && !useAdjFbo) {
        errorOut.clear();
    }

    glBindFramebuffer(GL_FRAMEBUFFER, useAdjFbo ? adjFbo_ : 0);
    glViewport(0, 0, width_, height_);
    glDisable(GL_BLEND);

    glUseProgram(transitionProgram_);
    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, fromTex_);
    glUniform1i(glGetUniformLocation(transitionProgram_, "uTexFrom"), 0);
    glActiveTexture(GL_TEXTURE1);
    glBindTexture(GL_TEXTURE_2D, toTex_);
    glUniform1i(glGetUniformLocation(transitionProgram_, "uTexTo"), 1);

    const int transIdx = transition.isEnabled() ? transitionKindToIndex(transition.kind) : 1;
    glUniform1i(glGetUniformLocation(transitionProgram_, "uTransKind"), transIdx > 0 ? transIdx : 1);
    glUniform1f(glGetUniformLocation(transitionProgram_, "uProgress"), std::clamp(progress, 0.0f, 1.0f));
    glUniform1f(glGetUniformLocation(transitionProgram_, "uTimeSec"), timeSec);
    glUniform2f(glGetUniformLocation(transitionProgram_, "uTexelStep"),
                1.0f / std::max(1.0f, static_cast<float>(width_)),
                1.0f / std::max(1.0f, static_cast<float>(height_)));

    glBindVertexArray(vao_);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    glBindVertexArray(0);

    glEnable(GL_BLEND);
    glBlendEquation(GL_FUNC_ADD);
    glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
    bool consumedFirstAdj = false;
    for (const auto& ov : toParams.activeOverlays) {
        if (ov.kind == "ADJUSTMENT") {
            if (useAdjFbo && ov.hasAdjustments && ov.opacity > 0.001f) {
                applyAdjustmentPass(ov, toParams.presentationTimeNs, !consumedFirstAdj);
                consumedFirstAdj = true;
            }
            continue;
        }
        if (ov.kind == "PIP_VIDEO") {
            if (ov.oesTex != 0) {
                drawPipOesOverlay(ov, toParams.canvas, toParams.presentationTimeNs);
            }
            continue;
        }
        if (ov.bitmapPath.empty()) continue;
        const GLuint tex = getOrLoadOverlayTexture(ov.bitmapPath, ov.width, ov.height);
        if (tex) {
            applyBlendMode(ov.blendMode);
            drawOverlayQuad(tex, ov, width_, height_);
        }
    }
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    glBlendEquation(GL_FUNC_ADD);
    glDisable(GL_BLEND);
    return Status::Ok;
}

void FrameCompositor::setPresentationTimeNs(int64_t ptsNs) {
    if (eglDisplay_ == EGL_NO_DISPLAY || eglSurface_ == EGL_NO_SURFACE) return;
    static auto fn = reinterpret_cast<EglPresentationTimeFunc>(
        eglGetProcAddress("eglPresentationTimeANDROID"));
    if (fn) {
        fn(eglDisplay_, eglSurface_, static_cast<EGLnsecsANDROID>(ptsNs));
    }
}

bool FrameCompositor::swapBuffers() {
    if (eglDisplay_ == EGL_NO_DISPLAY || eglSurface_ == EGL_NO_SURFACE) return false;
    return eglSwapBuffers(eglDisplay_, eglSurface_) == EGL_TRUE;
}

void FrameCompositor::clearOverlayCache() {
    for (const auto& kv : overlayCache_) {
        GLuint id = kv.second.id;
        if (id) glDeleteTextures(1, &id);
    }
    overlayCache_.clear();
    for (const auto& kv : lutCache_) {
        GLuint id = kv.second.id;
        if (id) glDeleteTextures(1, &id);
    }
    lutCache_.clear();
    if (curveLutTex_) {
        glDeleteTextures(1, &curveLutTex_);
        curveLutTex_ = 0;
    }
    lastCurveRgba_.clear();
}

void FrameCompositor::release() {
    if (eglDisplay_ != EGL_NO_DISPLAY && eglContext_ != EGL_NO_CONTEXT) {
        clearOverlayCache();
        destroyTransitionFbos();
        destroyAdjFbo();
        for (GLuint tex : createdOesTextures_) {
            glDeleteTextures(1, &tex);
        }
        createdOesTextures_.clear();
        if (oesProgram_) { glDeleteProgram(oesProgram_); oesProgram_ = 0; }
        if (overlayProgram_) { glDeleteProgram(overlayProgram_); overlayProgram_ = 0; }
        if (transitionProgram_) { glDeleteProgram(transitionProgram_); transitionProgram_ = 0; }
        if (adjProgram_) { glDeleteProgram(adjProgram_); adjProgram_ = 0; }
        if (vao_) { glDeleteVertexArrays(1, &vao_); vao_ = 0; }
        if (vbo_) { glDeleteBuffers(1, &vbo_); vbo_ = 0; }
        eglMakeCurrent(eglDisplay_, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    }
    if (eglDisplay_ != EGL_NO_DISPLAY && eglSurface_ != EGL_NO_SURFACE) {
        eglDestroySurface(eglDisplay_, eglSurface_);
        eglSurface_ = EGL_NO_SURFACE;
    }
    if (eglDisplay_ != EGL_NO_DISPLAY && eglContext_ != EGL_NO_CONTEXT) {
        eglDestroyContext(eglDisplay_, eglContext_);
        eglContext_ = EGL_NO_CONTEXT;
    }
    if (eglDisplay_ != EGL_NO_DISPLAY) {
        eglTerminate(eglDisplay_);
        eglDisplay_ = EGL_NO_DISPLAY;
    }
}

}  // namespace nexo::edit
