#ifndef NEXO_EDIT_DSP_MIXER_H
#define NEXO_EDIT_DSP_MIXER_H

#include <cstdint>
#include <functional>
#include <string>
#include <vector>

#include "nexo_edit/status.h"

namespace nexo::edit {

struct DubPlacement {
    std::string wavPath;
    int64_t startMs = 0;
    int64_t maxDurationMs = 0;
    float dubVolume = 1.0f;
};

struct MixOptions {
    float originalVolume = 0.15f;
    bool autoDucking = true;
    bool isAccompanimentStem = false;
    std::string vocalsStemWavPath;
    float vocalsStemVolume = 0.0f;
    bool normalizeDubClips = false;
    bool stereoOutput = true;
};

// Computes RMS loudness gain matching StreamingAudioEngine.computeLoudnessGain.
float computeClipLoudnessGain(const std::vector<int16_t>& pcm16Samples);

// Exact C++ port of StreamingAudioEngine.mixMonoTracksStreaming / mixStereoTracksStreaming.
// Pure C++17 (no Android headers) so host CTest can validate parity against Kotlin golden vectors.
Status mixDubbedTrackWav(
    const std::string& originalWavPath,
    const std::vector<DubPlacement>& placements,
    const MixOptions& options,
    const std::string& outputWavPath,
    std::string& errorOut,
    const std::function<bool()>& isCancelled = {},
    const std::function<void(float)>& onProgress = {});

}  // namespace nexo::edit

#endif  // NEXO_EDIT_DSP_MIXER_H
