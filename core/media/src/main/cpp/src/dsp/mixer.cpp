#include "dsp/mixer.h"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <string>
#include <vector>

#include "dsp/wav_io.h"

namespace nexo::edit {

namespace {

constexpr int64_t kDefaultFadeMs = 15;
constexpr int64_t kTruncatedFadeOutMs = 25;
constexpr int64_t kDuckFadeMs = 80;
constexpr float kTargetClipRms = 0.16f;
constexpr float kMaxClipPeak = 0.92f;

struct LoadedPlacement {
    WavData wav;
    int64_t startFrame = 0;
    int64_t endFrame = 0;
    float dubVolume = 1.0f;
    float normGain = 1.0f;
    bool wasTruncated = false;
};

float computeLoudnessGainFloat(const std::vector<float>& samples) {
    if (samples.empty()) return 1.0f;
    double sumSq = 0.0;
    float peak = 0.0f;
    for (float v : samples) {
        float a = std::fabs(v);
        if (a > peak) peak = a;
        sumSq += static_cast<double>(v) * static_cast<double>(v);
    }
    const float rms = static_cast<float>(std::sqrt(sumSq / static_cast<double>(samples.size())));
    if (rms < 0.005f || peak < 0.01f) return 1.0f;
    const float rmsGain = kTargetClipRms / rms;
    const float peakCap = kMaxClipPeak / peak;
    return std::clamp(std::min(rmsGain, peakCap), 0.4f, 3.0f);
}

void samplePairAt(
    const LoadedPlacement& clip,
    int64_t globalFrame,
    int32_t targetRate,
    float& outL,
    float& outR) {
    const int64_t rel = globalFrame - clip.startFrame;
    if (rel < 0 || globalFrame >= clip.endFrame) {
        outL = 0.0f;
        outR = 0.0f;
        return;
    }
    const int32_t ch = std::clamp(clip.wav.channels, 1, 2);
    const size_t totalSrcFrames = clip.wav.samples.size() / static_cast<size_t>(ch);
    if (totalSrcFrames == 0) {
        outL = 0.0f;
        outR = 0.0f;
        return;
    }
    const double srcPos = (clip.wav.sampleRate == targetRate)
        ? static_cast<double>(rel)
        : static_cast<double>(rel) * static_cast<double>(clip.wav.sampleRate) / static_cast<double>(targetRate);
    const size_t idx0 = static_cast<size_t>(srcPos);
    if (idx0 >= totalSrcFrames) {
        outL = 0.0f;
        outR = 0.0f;
        return;
    }
    const size_t idx1 = std::min(idx0 + 1, totalSrcFrames - 1);
    const float frac = static_cast<float>(srcPos - static_cast<double>(idx0));

    const float l0 = clip.wav.samples[idx0 * static_cast<size_t>(ch)];
    const float l1 = clip.wav.samples[idx1 * static_cast<size_t>(ch)];
    const float r0 = (ch == 2) ? clip.wav.samples[idx0 * static_cast<size_t>(ch) + 1] : l0;
    const float r1 = (ch == 2) ? clip.wav.samples[idx1 * static_cast<size_t>(ch) + 1] : l1;

    const int64_t clipLen = std::max<int64_t>(1, clip.endFrame - clip.startFrame);
    const int64_t fadeInFrames = std::max<int64_t>(1, std::min((static_cast<int64_t>(targetRate) * kDefaultFadeMs) / 1000, clipLen / 2));
    const int64_t fadeOutMs = clip.wasTruncated ? kTruncatedFadeOutMs : kDefaultFadeMs;
    const int64_t fadeOutFrames = std::max<int64_t>(1, std::min((static_cast<int64_t>(targetRate) * fadeOutMs) / 1000, clipLen / 2));
    const int64_t remaining = std::max<int64_t>(0, clip.endFrame - globalFrame);

    const float fadeIn = (rel < fadeInFrames)
        ? std::clamp(static_cast<float>(rel) / static_cast<float>(fadeInFrames), 0.0f, 1.0f)
        : 1.0f;
    const float fadeOut = (remaining <= fadeOutFrames)
        ? std::clamp(static_cast<float>(std::max<int64_t>(0, remaining - 1)) / static_cast<float>(fadeOutFrames), 0.0f, 1.0f)
        : 1.0f;
    const float gain = clip.dubVolume * clip.normGain * std::min(fadeIn, fadeOut);
    outL = (l0 + (l1 - l0) * frac) * gain;
    outR = (r0 + (r1 - r0) * frac) * gain;
}

}  // namespace

float computeClipLoudnessGain(const std::vector<int16_t>& pcm16Samples) {
    if (pcm16Samples.empty()) return 1.0f;
    double sumSq = 0.0;
    float peak = 0.0f;
    for (int16_t s : pcm16Samples) {
        const float v = static_cast<float>(s) / 32768.0f;
        const float a = std::fabs(v);
        if (a > peak) peak = a;
        sumSq += static_cast<double>(v) * static_cast<double>(v);
    }
    const float rms = static_cast<float>(std::sqrt(sumSq / static_cast<double>(pcm16Samples.size())));
    if (rms < 0.005f || peak < 0.01f) return 1.0f;
    const float rmsGain = kTargetClipRms / rms;
    const float peakCap = kMaxClipPeak / peak;
    return std::clamp(std::min(rmsGain, peakCap), 0.4f, 3.0f);
}

Status mixDubbedTrackWav(
    const std::string& originalWavPath,
    const std::vector<DubPlacement>& placements,
    const MixOptions& options,
    const std::string& outputWavPath,
    std::string& errorOut,
    const std::function<bool()>& isCancelled,
    const std::function<void(float)>& onProgress) {
    WavData orig;
    if (!readWav16(originalWavPath, orig)) {
        errorOut = "Failed to read base WAV: " + originalWavPath;
        return Status::IoError;
    }
    const int32_t targetRate = std::max(8000, orig.sampleRate);
    const int32_t origCh = std::max(1, orig.channels);
    const int64_t totalFrames = static_cast<int64_t>(orig.samples.size() / static_cast<size_t>(origCh));
    const int32_t outCh = options.stereoOutput ? 2 : 1;

    WavData vocals;
    bool hasVocals = false;
    if (options.vocalsStemVolume > 0.001f && !options.vocalsStemWavPath.empty()) {
        hasVocals = readWav16(options.vocalsStemWavPath, vocals);
    }

    std::vector<LoadedPlacement> clips;
    clips.reserve(placements.size());
    for (const auto& p : placements) {
        if (p.wavPath.empty()) continue;
        WavData w;
        if (!readWav16(p.wavPath, w)) continue;
        const int32_t wCh = std::max(1, w.channels);
        const int64_t wFrames = static_cast<int64_t>(w.samples.size() / static_cast<size_t>(wCh));
        const int64_t startFrame = std::max<int64_t>(0, (p.startMs * targetRate) / 1000);
        const int64_t maxFrames = std::max<int64_t>(1, (p.maxDurationMs * targetRate) / 1000);
        const int64_t resampledFrames = (w.sampleRate == targetRate)
            ? wFrames
            : (wFrames * targetRate) / std::max(1, w.sampleRate);
        const int64_t clipFrames = std::min(resampledFrames, maxFrames);
        LoadedPlacement lp;
        lp.wav = std::move(w);
        lp.startFrame = startFrame;
        lp.endFrame = startFrame + clipFrames;
        lp.dubVolume = p.dubVolume;
        lp.normGain = options.normalizeDubClips ? computeLoudnessGainFloat(lp.wav.samples) : 1.0f;
        lp.wasTruncated = resampledFrames > maxFrames;
        clips.push_back(std::move(lp));
    }
    std::sort(clips.begin(), clips.end(), [](const LoadedPlacement& a, const LoadedPlacement& b) {
        return a.startFrame < b.startFrame;
    });

    WavData out;
    out.sampleRate = targetRate;
    out.channels = outCh;
    out.samples.resize(static_cast<size_t>(totalFrames) * static_cast<size_t>(outCh), 0.0f);

    const bool effectiveDuck = options.autoDucking && !options.isAccompanimentStem;
    const int64_t duckFadeFrames = (static_cast<int64_t>(targetRate) * kDuckFadeMs) / 1000;
    const int32_t vocCh = hasVocals ? std::max(1, vocals.channels) : 1;
    const int64_t vocFrames = hasVocals ? static_cast<int64_t>(vocals.samples.size() / static_cast<size_t>(vocCh)) : 0;

    for (int64_t f = 0; f < totalFrames; ++f) {
        if ((f & 4095) == 0) {
            if (isCancelled && isCancelled()) {
                errorOut = "Audio mixing cancelled";
                return Status::Cancelled;
            }
            if (onProgress && totalFrames > 0) {
                onProgress(static_cast<float>(f) / static_cast<float>(totalFrames));
            }
        }

        float origL = 0.0f;
        float origR = 0.0f;
        if (origCh == 1) {
            origL = orig.samples[static_cast<size_t>(f)];
            origR = origL;
        } else {
            origL = orig.samples[static_cast<size_t>(f * origCh)];
            origR = orig.samples[static_cast<size_t>(f * origCh + 1)];
        }

        float vocL = 0.0f;
        float vocR = 0.0f;
        if (hasVocals && f < vocFrames) {
            if (vocCh == 1) {
                const float m = vocals.samples[static_cast<size_t>(f)] * options.vocalsStemVolume;
                vocL = m;
                vocR = m;
            } else {
                vocL = vocals.samples[static_cast<size_t>(f * vocCh)] * options.vocalsStemVolume;
                vocR = vocals.samples[static_cast<size_t>(f * vocCh + 1)] * options.vocalsStemVolume;
            }
        }

        float dubL = 0.0f;
        float dubR = 0.0f;
        float duckFactor = 1.0f;
        for (const auto& c : clips) {
            if (f >= c.startFrame && f < c.endFrame) {
                float dl = 0.0f;
                float dr = 0.0f;
                samplePairAt(c, f, targetRate, dl, dr);
                dubL += dl;
                dubR += dr;
                if (effectiveDuck) {
                    const int64_t edge = std::min(f - c.startFrame, c.endFrame - f);
                    const float ramp = (duckFadeFrames > 0)
                        ? std::clamp(static_cast<float>(edge) / static_cast<float>(duckFadeFrames), 0.0f, 1.0f)
                        : 1.0f;
                    duckFactor = std::min(duckFactor, 1.0f - (0.75f * ramp));
                }
            }
        }

        if (outCh == 1) {
            const float monoOrig = (origCh == 1) ? origL : 0.5f * (origL + origR);
            const float monoDub = 0.5f * (dubL + dubR);
            out.samples[static_cast<size_t>(f)] =
                std::clamp(monoOrig * options.originalVolume * duckFactor + monoDub, -1.0f, 1.0f);
        } else {
            out.samples[static_cast<size_t>(f * 2)] =
                std::clamp(origL * options.originalVolume * duckFactor + vocL + dubL, -1.0f, 1.0f);
            out.samples[static_cast<size_t>(f * 2 + 1)] =
                std::clamp(origR * options.originalVolume * duckFactor + vocR + dubR, -1.0f, 1.0f);
        }
    }

    if (!writeWav16(outputWavPath, out)) {
        errorOut = "Failed to write mixed WAV: " + outputWavPath;
        return Status::IoError;
    }
    if (onProgress) onProgress(1.0f);
    return Status::Ok;
}

}  // namespace nexo::edit
