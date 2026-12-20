#include "gl/frame_compositor.h"

#include <EGL/eglext.h>
#include <GLES2/gl2ext.h>

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <fstream>
#include <vector>

namespace nexo::edit {
namespace {

constexpr EGLint kEglRecordableAndroid = 0x3142;

const char* kOesVertexShader = R"(#version 300 es
layout(location = 0) in vec2 aPos;
layout(location = 1) in vec2 aTexCoord;
uniform mat4 uStMatrix;
uniform mat4 uTransform;
uniform vec4 uCropRect; // left, top, right, bottom
out vec2 vTexCoord;
void main() {
    gl_Position = uTransform * vec4(aPos, 0.0, 1.0);
    vec2 cropped = vec2(
        mix(uCropRect.x, uCropRect.z, aTexCoord.x),
        mix(uCropRect.y, uCropRect.w, aTexCoord.y)
    );
    vTexCoord = (uStMatrix * vec4(cropped, 0.0, 1.0)).xy;
}
)";

const char* kOesFragmentShader = R"(#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
in vec2 vTexCoord;
uniform samplerExternalOES uTex;
uniform float uBrightness;
uniform float uContrast;
uniform float uSaturation;
uniform float uExposure;
uniform float uTemperature;
uniform float uTint;
uniform float uVignette;
uniform float uFade;
uniform int uFilterPreset;
uniform float uFilterIntensity;
uniform float uAlpha;
uniform float uWipeEdge; // >= 0.0 enables horizontal wipe mask
uniform int uMaskShape;  // 0=NONE, 1=LINEAR, 2=MIRROR, 3=CIRCLE, 4=RECT, 5=HEART, 6=STAR, 7=SPLIT
uniform vec4 uMaskRect;  // cx, cy, w, h
uniform float uMaskFeather;
uniform int uMaskInvert;
uniform int uChromaEnabled;
uniform vec3 uChromaKey;
uniform float uChromaStrength;
uniform float uChromaSpill;
out vec4 fragColor;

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
    vec2 halfSz = max(uMaskRect.zw * 0.5, vec2(0.01));
    float d = 1.0;
    if (uMaskShape == 1) { // LINEAR
        d = p.y;
    } else if (uMaskShape == 2) { // MIRROR
        d = abs(p.y) - halfSz.y * 0.5;
    } else if (uMaskShape == 3) { // CIRCLE
        d = length(p / halfSz) - 1.0;
    } else if (uMaskShape == 4) { // RECT
        vec2 q = abs(p) - halfSz;
        d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0);
    } else if (uMaskShape == 5) { // HEART
        vec2 h = vec2(p.x / halfSz.x, -p.y / halfSz.y) * 1.3;
        h.y -= sqrt(abs(h.x) + 0.001) * 0.65;
        d = length(h) - 0.85;
    } else if (uMaskShape == 6) { // STAR (approx 5-point radial)
        float a = atan(p.y, p.x);
        float r = length(p / halfSz);
        d = r - (0.65 + 0.35 * cos(a * 5.0));
    } else if (uMaskShape == 7) { // SPLIT
        d = abs(p.x) - halfSz.x * 0.5;
    }
    float f = max(uMaskFeather, 0.005);
    float m = 1.0 - smoothstep(-f, f, d);
    return (uMaskInvert != 0) ? (1.0 - m) : m;
}

void main() {
    if (uWipeEdge >= 0.0 && gl_FragCoord.x > uWipeEdge) {
        discard;
    }
    vec4 src = texture(uTex, vTexCoord);
    vec3 presetCol = applyPreset(src.rgb, uFilterPreset);
    vec3 c = mix(src.rgb, presetCol, clamp(uFilterIntensity, 0.0, 1.0));
    c *= exp2(uExposure);
    c = (c - 0.5) * uContrast + 0.5 + uBrightness;
    c.r += uTemperature * 0.14;
    c.b -= uTemperature * 0.14;
    c.g += uTint * 0.10;
    float luma = dot(c, vec3(0.299, 0.587, 0.114));
    c = mix(vec3(luma), c, uSaturation);
    c = mix(c, vec3(0.08), clamp(uFade, 0.0, 1.0) * 0.6);
    if (uVignette > 0.005) {
        float dist = length(vTexCoord - vec2(0.5));
        float vig = smoothstep(0.35, 0.85, dist);
        c *= (1.0 - vig * clamp(uVignette, 0.0, 1.0) * 0.75);
    }
    float alpha = src.a * uAlpha * evalMask(vTexCoord);
    if (uChromaEnabled != 0) {
        float dist = distance(src.rgb, uChromaKey);
        float thresh = max(uChromaStrength, 0.01);
        float keyAlpha = smoothstep(thresh * 0.6, thresh * 1.15, dist);
        alpha *= keyAlpha;
        if (uChromaSpill > 0.01) {
            float gExcess = max(0.0, c.g - max(c.r, c.b));
            c.g -= gExcess * uChromaSpill;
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
    return 0;
}

void applyBlendMode(const std::string& mode) {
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
    overlayCache_[path] = CachedTex{tex, width, height};
    return tex;
}

void FrameCompositor::drawQuadOes(
    GLuint oesTex,
    const float stMatrix[16],
    const FrameDrawParams& params,
    float xShiftNdc,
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
    if (params.flipH) scaleX = -scaleX;
    if (params.flipV) scaleY = -scaleY;

    float transform[16];
    buildTransform2D(xShiftNdc, 0.0f, scaleX, scaleY, static_cast<float>(-params.clipRotationDeg), transform);

    glUseProgram(oesProgram_);
    glUniformMatrix4fv(glGetUniformLocation(oesProgram_, "uStMatrix"), 1, GL_FALSE, stMatrix);
    glUniformMatrix4fv(glGetUniformLocation(oesProgram_, "uTransform"), 1, GL_FALSE, transform);

    const float cL = params.hasCrop ? static_cast<float>(params.crop.left) : 0.0f;
    const float cT = params.hasCrop ? static_cast<float>(params.crop.top) : 0.0f;
    const float cR = params.hasCrop ? static_cast<float>(params.crop.right) : 1.0f;
    const float cB = params.hasCrop ? static_cast<float>(params.crop.bottom) : 1.0f;
    glUniform4f(glGetUniformLocation(oesProgram_, "uCropRect"), cL, cT, cR, cB);

    glUniform1f(glGetUniformLocation(oesProgram_, "uBrightness"), static_cast<float>(params.filter.brightness + params.adjustments.brightness));
    glUniform1f(glGetUniformLocation(oesProgram_, "uContrast"), static_cast<float>(params.filter.contrast + params.adjustments.contrast * 0.5));
    glUniform1f(glGetUniformLocation(oesProgram_, "uSaturation"), static_cast<float>(params.filter.saturation + params.adjustments.saturation));
    glUniform1f(glGetUniformLocation(oesProgram_, "uExposure"), static_cast<float>(params.adjustments.exposure));
    glUniform1f(glGetUniformLocation(oesProgram_, "uTemperature"), static_cast<float>(params.adjustments.temperature));
    glUniform1f(glGetUniformLocation(oesProgram_, "uTint"), static_cast<float>(params.adjustments.tint));
    glUniform1f(glGetUniformLocation(oesProgram_, "uVignette"), static_cast<float>(params.adjustments.vignette));
    glUniform1f(glGetUniformLocation(oesProgram_, "uFade"), static_cast<float>(params.adjustments.fade));
    glUniform1i(glGetUniformLocation(oesProgram_, "uFilterPreset"), presetToIndex(params.filter.preset));
    glUniform1f(glGetUniformLocation(oesProgram_, "uFilterIntensity"), static_cast<float>(params.filter.intensity));
    glUniform1f(glGetUniformLocation(oesProgram_, "uAlpha"), alpha * std::clamp(params.opacity, 0.0f, 1.0f));
    glUniform1i(glGetUniformLocation(oesProgram_, "uMaskShape"), maskShapeToIndex(params.mask.shape));
    glUniform4f(
        glGetUniformLocation(oesProgram_, "uMaskRect"),
        static_cast<float>(params.mask.centerX),
        static_cast<float>(params.mask.centerY),
        static_cast<float>(params.mask.width),
        static_cast<float>(params.mask.height));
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
    glUniform1f(glGetUniformLocation(oesProgram_, "uChromaSpill"), static_cast<float>(params.chromaKey.edgeSpill));

    float wipeEdge = -1.0f;
    if ((params.transition.kind == "WIPE_LEFT" || params.transition.kind == "WIPE_RIGHT") && params.transitionProgress < 1.0f) {
        wipeEdge = params.transitionProgress * static_cast<float>(width_);
    }
    glUniform1f(glGetUniformLocation(oesProgram_, "uWipeEdge"), wipeEdge);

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
    const float scaleY = (static_cast<float>(item.height) / static_cast<float>(canvasH)) * item.scale;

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
    glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);

    float alpha = 1.0f;
    float xShift = 0.0f;
    if (params.transition.isEnabled() && params.transitionProgress < 1.0f) {
        const float p = std::clamp(params.transitionProgress, 0.0f, 1.0f);
        if (params.transition.kind == "CROSSFADE") {
            alpha = p;
        } else if (params.transition.kind == "SLIDE_LEFT") {
            xShift = (1.0f - p) * 2.0f;
        }
    }

    applyBlendMode(params.blendMode);
    drawQuadOes(oesTextureId, stMatrix, params, xShift, alpha);

    for (const auto& ov : params.activeOverlays) {
        if (ov.bitmapPath.empty()) continue;
        const GLuint tex = getOrLoadOverlayTexture(ov.bitmapPath, ov.width, ov.height);
        if (tex) {
            applyBlendMode(ov.blendMode);
            drawOverlayQuad(tex, ov, width_, height_);
        }
    }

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
        glDeleteTextures(1, &id);
    }
    overlayCache_.clear();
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
