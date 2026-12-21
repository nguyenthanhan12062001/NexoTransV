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
uniform int uLutSize;
uniform float uLutIntensity;
uniform int uFilterPreset;
uniform float uFilterIntensity;
uniform float uAlpha;
uniform int uTransKind; // 0=NONE,1=CROSSFADE,2=DIP_BLACK,3=DIP_WHITE,4=WIPE_LEFT,5=WIPE_RIGHT,6=WIPE_UP,7=WIPE_DOWN,8=CIRCLE_REVEAL,9=HEART_REVEAL,10=BLUR_DISSOLVE,11=GLITCH_FLASH,12=LIGHT_FLASH,13=SPLIT_OPEN,14=SPLIT_CLOSE
uniform float uTransProgress;
uniform int uEffectId; // 0=NONE, 1..20 matching BuiltInEditCatalog.videoEffects
uniform float uEffectIntensity;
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

void main() {
    float effAmt = clamp(uEffectIntensity, 0.0, 1.0);
    vec2 uv = applyVfxUv(vFrameUv, uEffectId, effAmt, uEffectTimeSec);

    if (uTransKind == 11 && uTransProgress < 0.999) { // GLITCH_FLASH UV jitter
        float stripe = floor(uv.y * 24.0);
        uv.x += (hash12(vec2(stripe, floor(uEffectTimeSec * 30.0))) - 0.5) * 0.08 * (1.0 - uTransProgress);
    }

    vec4 src = sampleOes(uv);
    vec3 baseRgb = src.rgb;

    // Spatial VFX sampling (blur / chromatic / sharpen / vhs / glitch_rgb)
    if (uEffectId == 1 && effAmt > 0.01) { // blur_gaussian
        vec2 d = uTexelStep * (1.5 + effAmt * 4.5);
        baseRgb = (src.rgb * 4.0 +
            sampleOes(uv + vec2(d.x, 0.0)).rgb + sampleOes(uv - vec2(d.x, 0.0)).rgb +
            sampleOes(uv + vec2(0.0, d.y)).rgb + sampleOes(uv - vec2(0.0, d.y)).rgb +
            sampleOes(uv + d).rgb + sampleOes(uv - d).rgb +
            sampleOes(uv + vec2(d.x, -d.y)).rgb + sampleOes(uv + vec2(-d.x, d.y)).rgb) / 12.0;
    } else if (uEffectId == 2 && effAmt > 0.01) { // blur_radial
        vec2 dir = (uv - vec2(0.5)) * (0.018 * effAmt);
        baseRgb = (src.rgb + sampleOes(uv - dir).rgb + sampleOes(uv - dir * 2.0).rgb + sampleOes(uv - dir * 3.0).rgb) * 0.25;
    } else if ((uEffectId == 7 || uEffectId == 20) && effAmt > 0.01) { // glitch_rgb / chromatic
        float shift = (uEffectId == 7 ? 0.022 : 0.012) * effAmt;
        float wave = (uEffectId == 7) ? sin(uEffectTimeSec * 40.0 + uv.y * 18.0) : 1.0;
        baseRgb.r = sampleOes(uv + vec2(shift * wave, 0.0)).r;
        baseRgb.b = sampleOes(uv - vec2(shift * wave, 0.0)).b;
    } else if (uEffectId == 9 && effAmt > 0.01) { // vhs
        float shift = 0.008 * effAmt;
        baseRgb.r = sampleOes(uv + vec2(shift, 0.0)).r;
        baseRgb.b = sampleOes(uv - vec2(shift, 0.0)).b;
        float line = sin(uv.y * 420.0 + uEffectTimeSec * 12.0) * 0.04 * effAmt;
        baseRgb += vec3(line);
    } else if (uEffectId == 21 && effAmt > 0.01) { // rgb_split
        float shift = 0.026 * effAmt * (0.65 + 0.35 * sin(uEffectTimeSec * 7.0));
        baseRgb.r = sampleOes(uv + vec2(shift, shift * 0.35)).r;
        baseRgb.b = sampleOes(uv - vec2(shift, shift * 0.35)).b;
    } else if (uEffectId == 22 && effAmt > 0.01) { // motion_blur
        vec2 dir = vec2(cos(uEffectTimeSec * 0.8), sin(uEffectTimeSec * 0.8)) * (0.014 * effAmt);
        baseRgb = (src.rgb * 2.0 +
            sampleOes(uv + dir).rgb + sampleOes(uv - dir).rgb +
            sampleOes(uv + dir * 2.0).rgb + sampleOes(uv - dir * 2.0).rgb) / 6.0;
    }

    if (uTransKind == 10 && uTransProgress < 0.999) { // BLUR_DISSOLVE
        vec2 d = uTexelStep * (1.0 - uTransProgress) * 6.0;
        baseRgb = (baseRgb * 2.0 + sampleOes(uv + vec2(d.x, 0.0)).rgb + sampleOes(uv - vec2(d.x, 0.0)).rgb +
                   sampleOes(uv + vec2(0.0, d.y)).rgb + sampleOes(uv - vec2(0.0, d.y)).rgb) / 6.0;
    }

    vec3 presetCol = applyPreset(baseRgb, uFilterPreset);
    vec3 c = mix(baseRgb, presetCol, clamp(uFilterIntensity, 0.0, 1.0));

    // Sharpen (combining adjustment + VFX effect #4)
    float totalSharpen = clamp(uSharpen + (uEffectId == 4 ? effAmt * 0.9 : 0.0), 0.0, 1.5);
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

    // Remaining VFX stylization passes
    if (uEffectId == 8 && effAmt > 0.01) { // scanline
        float s = 0.85 + 0.15 * sin(vFrameUv.y * 600.0 + uEffectTimeSec * 8.0);
        c *= mix(1.0, s, effAmt);
    } else if (uEffectId == 11 && effAmt > 0.01) { // sepia_old
        vec3 sep = vec3(dot(c, vec3(0.393, 0.769, 0.189)), dot(c, vec3(0.349, 0.686, 0.168)), dot(c, vec3(0.272, 0.534, 0.131)));
        c = mix(c, sep, effAmt);
    } else if (uEffectId == 12 && effAmt > 0.01) { // duotone
        float g = dot(c, vec3(0.299, 0.587, 0.114));
        vec3 duo = mix(vec3(0.16, 0.08, 0.36), vec3(0.18, 0.84, 0.76), g);
        c = mix(c, duo, effAmt);
    } else if (uEffectId == 13 && effAmt > 0.01) { // light_leak
        float leak = smoothstep(0.2, 1.0, 1.0 - vFrameUv.x + 0.3 * sin(uEffectTimeSec * 1.6));
        c += vec3(1.0, 0.45, 0.18) * leak * 0.42 * effAmt;
    } else if (uEffectId == 14 && effAmt > 0.01) { // flash_white
        float pulse = pow(0.5 + 0.5 * sin(uEffectTimeSec * 9.0), 4.0);
        c = mix(c, vec3(1.0), pulse * 0.65 * effAmt);
    } else if (uEffectId == 15 && effAmt > 0.01) { // neon_glow
        float lum = dot(c, vec3(0.299, 0.587, 0.114));
        c += vec3(0.48, 0.36, 1.0) * smoothstep(0.55, 0.95, lum) * 0.55 * effAmt;
    } else if (uEffectId == 23 && effAmt > 0.01) { // noise_static
        float n = (hash12(floor(vFrameUv * 240.0) + vec2(uEffectTimeSec * 41.3, uEffectTimeSec * 29.1)) - 0.5) * 0.55 * effAmt;
        c += vec3(n);
    } else if (uEffectId == 24 && effAmt > 0.01) { // light_bloom
        float lum = dot(c, vec3(0.299, 0.587, 0.114));
        float bloom = smoothstep(0.48, 0.98, lum) * 0.52 * effAmt;
        c += vec3(1.0, 0.95, 0.88) * bloom;
    }

    // Vignette (adjustment + VFX #3)
    float totalVig = clamp(uVignette + (uEffectId == 3 ? effAmt * 0.85 : 0.0), 0.0, 1.0);
    if (totalVig > 0.005) {
        float dist = length(vFrameUv - vec2(0.5));
        float vig = smoothstep(0.35, 0.85, dist);
        c *= (1.0 - vig * totalVig * 0.75);
    }

    // Film grain (adjustment + VFX #10)
    float totalGrain = clamp(uGrain + (uEffectId == 10 ? effAmt * 0.75 : 0.0), 0.0, 1.0);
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
void main() {
    gl_Position = uTransform * vec4(aPos, 0.0, 1.0);
    // Flip Y because RGBA raster buffers are top-down.
    vTexCoord = vec2(aTexCoord.x, 1.0 - aTexCoord.y);
}
)";

const char* kOverlayFragmentShader = R"(#version 300 es
precision mediump float;
in vec2 vTexCoord;
uniform sampler2D uTex;
uniform float uOpacity;
out vec4 fragColor;
void main() {
    vec4 c = texture(uTex, vTexCoord);
    fragColor = c * uOpacity;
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
    return overlayProgram_ != 0;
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
    scaleX *= extraScale;
    scaleY *= extraScale;
    if (params.flipH) scaleX = -scaleX;
    if (params.flipV) scaleY = -scaleY;

    float transform[16];
    buildTransform2D(xShiftNdc, yShiftNdc, scaleX, scaleY, static_cast<float>(-params.clipRotationDeg) + extraRotDeg, transform);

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

    glUniform1i(glGetUniformLocation(oesProgram_, "uFilterPreset"), presetToIndex(params.filter.preset));
    glUniform1f(glGetUniformLocation(oesProgram_, "uFilterIntensity"), static_cast<float>(params.filter.intensity));
    glUniform1f(glGetUniformLocation(oesProgram_, "uAlpha"), alpha * std::clamp(params.opacity, 0.0f, 1.0f));

    const int transIdx = (params.transition.isEnabled() && params.transitionProgress < 1.0f)
        ? transitionKindToIndex(params.transition.kind)
        : 0;
    glUniform1i(glGetUniformLocation(oesProgram_, "uTransKind"), transIdx);
    glUniform1f(glGetUniformLocation(oesProgram_, "uTransProgress"), std::clamp(params.transitionProgress, 0.0f, 1.0f));

    const int effIdx = (!params.activeEffect.effectId.empty())
        ? effectIdToIndex(params.activeEffect.effectId)
        : 0;
    glUniform1i(glGetUniformLocation(oesProgram_, "uEffectId"), effIdx);
    glUniform1f(glGetUniformLocation(oesProgram_, "uEffectIntensity"), static_cast<float>(params.activeEffect.intensity));
    glUniform1f(glGetUniformLocation(oesProgram_, "uEffectTimeSec"), params.effectTimeSec);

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
    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, tex);
    glUniform1i(glGetUniformLocation(overlayProgram_, "uTex"), 0);

    glBindVertexArray(vao_);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    glBindVertexArray(0);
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

    for (const auto& ov : params.activeOverlays) {
        if (ov.bitmapPath.empty()) continue;
        const GLuint tex = getOrLoadOverlayTexture(ov.bitmapPath, ov.width, ov.height);
        if (tex) {
            applyBlendMode(ov.blendMode);
            drawOverlayQuad(tex, ov, width_, height_);
        }
    }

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
}

void FrameCompositor::release() {
    if (eglDisplay_ != EGL_NO_DISPLAY && eglContext_ != EGL_NO_CONTEXT) {
        clearOverlayCache();
        for (GLuint tex : createdOesTextures_) {
            glDeleteTextures(1, &tex);
        }
        createdOesTextures_.clear();
        if (oesProgram_) { glDeleteProgram(oesProgram_); oesProgram_ = 0; }
        if (overlayProgram_) { glDeleteProgram(overlayProgram_); overlayProgram_ = 0; }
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
