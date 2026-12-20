#ifndef NEXO_EDIT_RENDER_AUDIO_TIMELINE_RENDERER_H
#define NEXO_EDIT_RENDER_AUDIO_TIMELINE_RENDERER_H

#include <functional>
#include <string>
#include <vector>

#include "nexo_edit/edit_plan.h"
#include "nexo_edit/status.h"

namespace nexo::edit {

// Decodes audio tracks referenced in EditPlan, applies trim, WSOLA speed, gain/fades,
// mixes optional music tracks and writes a 16-bit PCM WAV (atomic .tmp rename).
Status renderAudioTimeline(
    const EditPlanSpec& plan,
    const std::string& outWavPath,
    const std::function<bool()>& isCancelled,
    const std::function<void(float, const std::string&)>& onProgress,
    std::string& errorOut);

}  // namespace nexo::edit

#endif  // NEXO_EDIT_RENDER_AUDIO_TIMELINE_RENDERER_H
