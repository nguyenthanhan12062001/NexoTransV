#ifndef NEXO_EDIT_GL_FRAME_COMPOSITOR_H
#define NEXO_EDIT_GL_FRAME_COMPOSITOR_H

#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <android/native_window.h>

#include <cstdint>
#include <string>
#include <unordered_map>
#include <vector>

#include "nexo_edit/edit_plan.h"
#include "nexo_edit/status.h"
#include "plan/anim_eval.h"

namespace nexo::edit {

struct OverlayDrawItem {
    std::string id;
    std::string kind = "TEXT";
    std::string bitmapPath;
    int32_t width = 0;
    int32_t height = 0;
    float centerX = 0.5f;
    float centerY = 0.85f;
    float scale = 1.0f;
    float scaleY = 1.0f;
    float rotationDeg = 0.0f;
    float opacity = 1.0f;
    std::string blendMode = "NORMAL";
    MaskSpec mask{};
    ChromaKeySpecNative chromaKey{};
    ColorAdjustmentsNative adjustments{};
    bool hasAdjustments = false;
    GLuint oesTex = 0;
    float stMatrix[16] = {
        1.0f, 0.0f, 0.0f, 0.0f,
        0.0f, 1.0f, 0.0f, 0.0f,
        0.0f, 0.0f, 1.0f, 0.0f,
        0.0f, 0.0f, 0.0f, 1.0f
    };
    int32_t srcWidth = 0;
    int32_t srcHeight = 0;
    int32_t srcRotationDeg = 0;
    int32_t zIndex = 0;
};

struct FrameDrawParams {
    int32_t srcWidth = 0;
    int32_t srcHeight = 0;
    int32_t srcRotationDeg = 0;
    int32_t clipRotationDeg = 0;
    bool flipH = false;
    bool flipV = false;
    bool hasCrop = false;
    NormalizedRect crop{};
    CanvasSpec canvas{};
    FilterSpec filter{};
    ColorAdjustmentsNative adjustments{};
    MaskSpec mask{};
    ChromaKeySpecNative chromaKey{};
    std::string blendMode = "NORMAL";
    float opacity = 1.0f;
    float posX = 0.5f;
    float posY = 0.5f;
    float scaleX = 1.0f;
    float scaleY = 1.0f;
    float transformRotationDeg = 0.0f;
    TransitionSpec transition{};
    float transitionProgress = 1.0f;  // [0..1] within transition window
    std::vector<ActiveEffectSlot> activeEffects;
    int64_t presentationTimeNs = 0;
    std::vector<OverlayDrawItem> activeOverlays;
};

// EGL + GLES 3.0 frame compositor supporting:
// - External OES video frames with surface transform matrix
// - Rotation/flip/crop + CONTAIN/COVER canvas with background fill
// - Built-in filter presets, full color grading (vibrance, highlights/shadows/whites/blacks,
//   sharpen, grain, color wheels), and 3D .cube LUT (2D atlas)
// - Rotated SDF masks (LINEAR/MIRROR/CIRCLE/RECT/HEART/STAR/SPLIT/FILMSTRIP) and color-aware chroma key
// - All 24 TransitionKinds and 20 VFX EffectInstance post-processing shaders
// - Premultiplied RGBA overlay textures with scaleY, rotation, opacity, and blend modes
class FrameCompositor {
public:
    FrameCompositor() = default;
    ~FrameCompositor();

    FrameCompositor(const FrameCompositor&) = delete;
    FrameCompositor& operator=(const FrameCompositor&) = delete;

    Status initialize(ANativeWindow* outputWindow, int32_t width, int32_t height, bool recordable, std::string& errorOut);
    Status attachWindow(ANativeWindow* outputWindow, int32_t width, int32_t height, std::string& errorOut);

    GLuint createExternalOesTexture();
    Status drawFrame(GLuint oesTextureId, const float stMatrix[16], const FrameDrawParams& params, std::string& errorOut);
    Status renderClipToFromFbo(GLuint oesTextureId, const float stMatrix[16], const FrameDrawParams& params, std::string& errorOut);
    Status renderTransition(
        GLuint fromOesTex,
        const float* fromStMatrix,
        const FrameDrawParams* fromParams,
        GLuint toOesTex,
        const float toStMatrix[16],
        const FrameDrawParams& toParams,
        const TransitionSpec& transition,
        float progress,
        float timeSec,
        std::string& errorOut);
    void setPresentationTimeNs(int64_t ptsNs);
    bool swapBuffers();

    // Clears cached overlay and LUT GPU textures (must be called on GL thread).
    void clearOverlayCache();
    void release();

private:
    bool compilePrograms(std::string& errorOut);
    GLuint getOrLoadOverlayTexture(const std::string& path, int32_t width, int32_t height);
    GLuint getOrLoadLutTexture(const std::string& path, int32_t& outSize);
    void drawQuadOes(
        GLuint oesTex,
        const float stMatrix[16],
        const FrameDrawParams& params,
        float xShiftNdc,
        float yShiftNdc,
        float extraScale,
        float extraRotDeg,
        float alpha);
    void drawOverlayQuad(GLuint tex, const OverlayDrawItem& item, int32_t canvasW, int32_t canvasH);
    void drawPipOesOverlay(const OverlayDrawItem& item, const CanvasSpec& canvas, int64_t ptsNs);
    void uploadCurveLutIfNeeded(const ColorAdjustmentsNative& adj, GLuint program, int texUnit);
    bool ensureAdjFbo(std::string& errorOut);
    void destroyAdjFbo();
    void applyAdjustmentPass(const OverlayDrawItem& item, int64_t ptsNs, bool sceneAlreadyInAdjFbo);
    bool ensureTransitionFbos(std::string& errorOut);
    void destroyTransitionFbos();
    void drawClipToFbo(GLuint fbo, GLuint oesTex, const float stMatrix[16], const FrameDrawParams& params);

    EGLDisplay eglDisplay_ = EGL_NO_DISPLAY;
    EGLConfig eglConfig_ = nullptr;
    EGLContext eglContext_ = EGL_NO_CONTEXT;
    EGLSurface eglSurface_ = EGL_NO_SURFACE;
    int32_t width_ = 0;
    int32_t height_ = 0;
    bool recordable_ = false;

    GLuint oesProgram_ = 0;
    GLuint overlayProgram_ = 0;
    GLuint transitionProgram_ = 0;
    GLuint adjProgram_ = 0;
    GLuint fromFbo_ = 0;
    GLuint fromTex_ = 0;
    GLuint toFbo_ = 0;
    GLuint toTex_ = 0;
    int32_t fboWidth_ = 0;
    int32_t fboHeight_ = 0;
    GLuint adjFbo_ = 0;
    GLuint adjTex_ = 0;
    int32_t adjFboWidth_ = 0;
    int32_t adjFboHeight_ = 0;
    GLuint vao_ = 0;
    GLuint vbo_ = 0;
    std::vector<GLuint> createdOesTextures_;

    struct CachedTex {
        GLuint id = 0;
        int32_t w = 0;
        int32_t h = 0;
        int32_t size = 0;
    };
    std::unordered_map<std::string, CachedTex> overlayCache_;
    std::unordered_map<std::string, CachedTex> lutCache_;
    GLuint curveLutTex_ = 0;
    std::vector<uint8_t> lastCurveRgba_;
};

}  // namespace nexo::edit

#endif  // NEXO_EDIT_GL_FRAME_COMPOSITOR_H
