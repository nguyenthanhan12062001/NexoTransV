#ifndef NEXO_EDIT_DSP_AUDIO_FX_H
#define NEXO_EDIT_DSP_AUDIO_FX_H

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace nexo::edit {

enum class BiquadMode {
    LowPass,
    HighPass,
    PeakingEq,
};

// Direct Form II Transposed biquad filter for multi-channel interleaved float audio.
class BiquadFilter {
public:
    void configure(BiquadMode mode, double sampleRate, double freqHz, double q, double gainDb, int32_t channels);
    void reset();
    void processInPlace(std::vector<float>& interleaved, int32_t channels);

private:
    double b0_ = 1.0;
    double b1_ = 0.0;
    double b2_ = 0.0;
    double a1_ = 0.0;
    double a2_ = 0.0;
    std::vector<double> z1_;
    std::vector<double> z2_;
    bool configured_ = false;
};

// Applies a smooth soft-knee noise gate below thresholdDb on interleaved PCM float samples.
void applyNoiseGate(
    std::vector<float>& interleaved,
    int32_t channels,
    double sampleRate,
    float thresholdDb = -46.0f,
    float reductionDb = -18.0f,
    float attackMs = 5.0f,
    float releaseMs = 60.0f
);

// Applies a transparent soft limiter using hyperbolic tangent above kneeThreshold.
void applySoftLimiter(std::vector<float>& interleaved, float ceiling = 0.98f, float kneeThreshold = 0.80f);

// Applies an AudioFxUtil-equivalent preset ("NONE", "BASS_BOOST", "TREBLE", "WARM", "RADIO", "ECHO_LIGHT").
void applyAudioEffectPreset(
    std::vector<float>& interleaved,
    int32_t channels,
    double sampleRate,
    const std::string& preset
);

// Mixes clipSamples into mixed at startFrame with equal-power fade-in/out over transition overlaps.
void mixClipWithOverlapCrossfade(
    std::vector<float>& mixed,
    const std::vector<float>& clipSamples,
    int32_t channels,
    size_t startFrame,
    size_t overlapInFrames,
    size_t overlapOutFrames
);

}  // namespace nexo::edit

#endif  // NEXO_EDIT_DSP_AUDIO_FX_H
