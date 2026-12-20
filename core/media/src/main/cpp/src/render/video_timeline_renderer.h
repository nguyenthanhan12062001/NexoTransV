#ifndef NEXO_EDIT_RENDER_VIDEO_TIMELINE_RENDERER_H
#define NEXO_EDIT_RENDER_VIDEO_TIMELINE_RENDERER_H

#include <jni.h>

#include <functional>
#include <string>

#include "nexo_edit/edit_plan.h"
#include "nexo_edit/status.h"

namespace nexo::edit {

// Renders EditPlan to MP4 using either:
// - Mode A: zero-reencode passthrough remux (single H.264 clip, no GL/filter/overlay/transform edits)
// - Mode B: API 26+ MediaCodec decoder -> SurfaceTexture -> EGL/GLES3 FrameCompositor -> MediaCodec encoder input surface
// Falls back cleanly with Status::Unsupported if API < 26 or device codec/GL path is unavailable.
Status renderVideoTimeline(
    JNIEnv* env,
    const EditPlanSpec& plan,
    const std::string& outMp4Path,
    const std::function<bool()>& isCancelled,
    const std::function<void(float, const std::string&)>& onProgress,
    std::string& errorOut);

}  // namespace nexo::edit

#endif  // NEXO_EDIT_RENDER_VIDEO_TIMELINE_RENDERER_H
