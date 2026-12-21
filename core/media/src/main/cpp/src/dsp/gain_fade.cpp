#include "dsp/gain_fade.h"

#include <algorithm>
#include <cmath>
#include <string>

namespace nexo::edit {
namespace {

float applyEasing(float rawT, const std::string& easing) {
    const float t = std::clamp(rawT, 0.0f, 1.0f);
    if (easing == "HOLD") {
        return (t < 1.0f) ? 0.0f : 1.0f;
    }
    if (easing == "EASE_IN") {
        return t * t * t;
    }
    if (easing == "EASE_OUT") {
        const float inv = 1.0f - t;
        return 1.0f - inv * inv * inv;
    }
    if (easing == "EASE_IN_OUT" || easing == "BEZIER") {
        return (t < 0.5f)
            ? (4.0f * t * t * t)
            : (1.0f - std::pow(-2.0f * t + 2.0f, 3.0f) * 0.5f);
    }
    return t;
}

}  // namespace

float evalKeyframeEnvelope(
    float baseValue,
    const std::vector<KeyframeNative>& keyframes,
    int64_t localUs) {
    if (keyframes.empty()) {
        return baseValue;
    }
    // Assume keyframes sorted, but handle unsorted safely via local scan.
    if (keyframes.size() == 1) {
        return static_cast<float>(keyframes[0].value);
    }
    std::vector<const KeyframeNative*> sorted;
    sorted.reserve(keyframes.size());
    for (const auto& kf : keyframes) {
        sorted.push_back(&kf);
    }
    std::sort(sorted.begin(), sorted.end(), [](const KeyframeNative* a, const KeyframeNative* b) {
        return a->tUs < b->tUs;
    });

    if (localUs <= sorted.front()->tUs) {
        return static_cast<float>(sorted.front()->value);
    }
    if (localUs >= sorted.back()->tUs) {
        return static_cast<float>(sorted.back()->value);
    }
    for (size_t i = 0; i + 1 < sorted.size(); ++i) {
        const KeyframeNative* a = sorted[i];
        const KeyframeNative* b = sorted[i + 1];
        if (localUs >= a->tUs && localUs <= b->tUs) {
            const double span = static_cast<double>(std::max<int64_t>(1, b->tUs - a->tUs));
            const float raw = static_cast<float>(static_cast<double>(localUs - a->tUs) / span);
            const float eased = applyEasing(raw, a->easing);
            return static_cast<float>(a->value + (b->value - a->value) * eased);
        }
    }
    return baseValue;
}

void applyGainKeyframesAndFades(
    std::vector<float>& interleaved,
    int32_t channels,
    int32_t sampleRate,
    float gain,
    const std::vector<KeyframeNative>& volumeKeyframes,
    bool muted,
    int64_t fadeInUs,
    int64_t fadeOutUs) {
    if (channels <= 0 || sampleRate <= 0 || interleaved.empty()) {
        return;
    }
    if (muted || (volumeKeyframes.empty() && gain <= 0.0f)) {
        std::fill(interleaved.begin(), interleaved.end(), 0.0f);
        return;
    }

    const size_t totalFrames = interleaved.size() / static_cast<size_t>(channels);
    const size_t fadeInFrames = std::min(
        totalFrames,
        static_cast<size_t>(std::max<int64_t>(0, (fadeInUs * sampleRate) / 1'000'000LL)));
    const size_t fadeOutFrames = std::min(
        totalFrames,
        static_cast<size_t>(std::max<int64_t>(0, (fadeOutUs * sampleRate) / 1'000'000LL)));

    // Sort keyframes once per buffer rather than per sample.
    std::vector<KeyframeNative> sortedKfs = volumeKeyframes;
    if (sortedKfs.size() > 1) {
        std::sort(sortedKfs.begin(), sortedKfs.end(), [](const KeyframeNative& a, const KeyframeNative& b) {
            return a.tUs < b.tUs;
        });
    }

    size_t kfIdx = 0;
    for (size_t f = 0; f < totalFrames; ++f) {
        float env = gain;
        if (!sortedKfs.empty()) {
            const int64_t localUs = static_cast<int64_t>((f * 1'000'000ULL) / static_cast<size_t>(sampleRate));
            if (localUs <= sortedKfs.front().tUs) {
                env = static_cast<float>(sortedKfs.front().value);
            } else if (localUs >= sortedKfs.back().tUs) {
                env = static_cast<float>(sortedKfs.back().value);
            } else {
                while (kfIdx + 1 < sortedKfs.size() && localUs > sortedKfs[kfIdx + 1].tUs) {
                    ++kfIdx;
                }
                const auto& a = sortedKfs[kfIdx];
                const auto& b = sortedKfs[std::min(kfIdx + 1, sortedKfs.size() - 1)];
                const double span = static_cast<double>(std::max<int64_t>(1, b.tUs - a.tUs));
                const float raw = static_cast<float>(static_cast<double>(localUs - a.tUs) / span);
                const float eased = applyEasing(raw, a.easing);
                env = static_cast<float>(a.value + (b.value - a.value) * eased);
            }
            env = std::clamp(env, 0.0f, 2.0f);
        }

        if (fadeInFrames > 0 && f < fadeInFrames) {
            env *= static_cast<float>(f) / static_cast<float>(fadeInFrames);
        }
        if (fadeOutFrames > 0 && f >= totalFrames - fadeOutFrames) {
            const size_t remaining = totalFrames - 1 - f;
            env *= static_cast<float>(remaining) / static_cast<float>(fadeOutFrames);
        }
        const size_t base = f * static_cast<size_t>(channels);
        for (int32_t c = 0; c < channels; ++c) {
            interleaved[base + static_cast<size_t>(c)] *= env;
        }
    }
}

void applyGainAndFades(
    std::vector<float>& interleaved,
    int32_t channels,
    int32_t sampleRate,
    float gain,
    bool muted,
    int64_t fadeInUs,
    int64_t fadeOutUs) {
    static const std::vector<KeyframeNative> kEmpty;
    applyGainKeyframesAndFades(interleaved, channels, sampleRate, gain, kEmpty, muted, fadeInUs, fadeOutUs);
}

}  // namespace nexo::edit
