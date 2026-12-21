#include "dsp/audio_fx.h"

#include <algorithm>
#include <cctype>
#include <cmath>

namespace nexo::edit {
namespace {

constexpr double kPi = 3.14159265358979323846;

double dbToLinear(double db) {
    return std::pow(10.0, db / 20.0);
}

std::string toUpperAscii(const std::string& s) {
    std::string out = s;
    for (char& ch : out) {
        ch = static_cast<char>(std::toupper(static_cast<unsigned char>(ch)));
    }
    return out;
}

}  // namespace

void BiquadFilter::configure(
    BiquadMode mode,
    double sampleRate,
    double freqHz,
    double q,
    double gainDb,
    int32_t channels
) {
    const int32_t ch = std::max<int32_t>(1, channels);
    const double sr = std::max(8000.0, sampleRate);
    const double f0 = std::max(20.0, std::min(freqHz, sr * 0.48));
    const double safeQ = std::max(0.1, q);

    const double omega = 2.0 * kPi * f0 / sr;
    const double sinW = std::sin(omega);
    const double cosW = std::cos(omega);
    const double alpha = sinW / (2.0 * safeQ);
    const double amp = std::pow(10.0, gainDb / 40.0);

    double a0 = 1.0;
    double rawB0 = 1.0;
    double rawB1 = 0.0;
    double rawB2 = 0.0;
    double rawA1 = 0.0;
    double rawA2 = 0.0;

    switch (mode) {
        case BiquadMode::LowPass:
            rawB0 = (1.0 - cosW) * 0.5;
            rawB1 = 1.0 - cosW;
            rawB2 = (1.0 - cosW) * 0.5;
            a0 = 1.0 + alpha;
            rawA1 = -2.0 * cosW;
            rawA2 = 1.0 - alpha;
            break;
        case BiquadMode::HighPass:
            rawB0 = (1.0 + cosW) * 0.5;
            rawB1 = -(1.0 + cosW);
            rawB2 = (1.0 + cosW) * 0.5;
            a0 = 1.0 + alpha;
            rawA1 = -2.0 * cosW;
            rawA2 = 1.0 - alpha;
            break;
        case BiquadMode::PeakingEq:
            rawB0 = 1.0 + alpha * amp;
            rawB1 = -2.0 * cosW;
            rawB2 = 1.0 - alpha * amp;
            a0 = 1.0 + alpha / amp;
            rawA1 = -2.0 * cosW;
            rawA2 = 1.0 - alpha / amp;
            break;
    }

    b0_ = rawB0 / a0;
    b1_ = rawB1 / a0;
    b2_ = rawB2 / a0;
    a1_ = rawA1 / a0;
    a2_ = rawA2 / a0;

    z1_.assign(static_cast<size_t>(ch), 0.0);
    z2_.assign(static_cast<size_t>(ch), 0.0);
    configured_ = true;
}

void BiquadFilter::reset() {
    std::fill(z1_.begin(), z1_.end(), 0.0);
    std::fill(z2_.begin(), z2_.end(), 0.0);
}

void BiquadFilter::processInPlace(std::vector<float>& interleaved, int32_t channels) {
    if (!configured_ || channels <= 0 || interleaved.empty()) return;
    const size_t ch = static_cast<size_t>(channels);
    if (z1_.size() != ch) {
        z1_.assign(ch, 0.0);
        z2_.assign(ch, 0.0);
    }
    const size_t frames = interleaved.size() / ch;
    for (size_t i = 0; i < frames; ++i) {
        const size_t base = i * ch;
        for (size_t c = 0; c < ch; ++c) {
            const double x = static_cast<double>(interleaved[base + c]);
            const double y = b0_ * x + z1_[c];
            z1_[c] = b1_ * x - a1_ * y + z2_[c];
            z2_[c] = b2_ * x - a2_ * y;
            interleaved[base + c] = static_cast<float>(y);
        }
    }
}

void applyNoiseGate(
    std::vector<float>& interleaved,
    int32_t channels,
    double sampleRate,
    float thresholdDb,
    float reductionDb,
    float attackMs,
    float releaseMs
) {
    if (channels <= 0 || interleaved.empty() || sampleRate <= 0.0) return;
    const size_t ch = static_cast<size_t>(channels);
    const size_t frames = interleaved.size() / ch;
    const double threshold = dbToLinear(static_cast<double>(thresholdDb));
    const double floorGain = dbToLinear(static_cast<double>(std::min(0.0f, reductionDb)));
    const double attackCoeff = std::exp(-1.0 / std::max(1.0, sampleRate * static_cast<double>(attackMs) * 0.001));
    const double releaseCoeff = std::exp(-1.0 / std::max(1.0, sampleRate * static_cast<double>(releaseMs) * 0.001));

    double env = 0.0;
    double gain = 1.0;
    for (size_t i = 0; i < frames; ++i) {
        const size_t base = i * ch;
        double peak = 0.0;
        for (size_t c = 0; c < ch; ++c) {
            peak = std::max(peak, static_cast<double>(std::abs(interleaved[base + c])));
        }
        const double envCoeff = (peak > env) ? attackCoeff : releaseCoeff;
        env = envCoeff * env + (1.0 - envCoeff) * peak;

        const double targetGain = (env >= threshold) ? 1.0 : floorGain;
        const double gainCoeff = (targetGain > gain) ? attackCoeff : releaseCoeff;
        gain = gainCoeff * gain + (1.0 - gainCoeff) * targetGain;

        for (size_t c = 0; c < ch; ++c) {
            interleaved[base + c] = static_cast<float>(static_cast<double>(interleaved[base + c]) * gain);
        }
    }
}

void applySoftLimiter(std::vector<float>& interleaved, float ceiling, float kneeThreshold) {
    if (interleaved.empty()) return;
    const float ceilVal = std::max(0.1f, std::min(1.0f, ceiling));
    const float knee = std::max(0.05f, std::min(ceilVal * 0.98f, kneeThreshold));
    const float headroom = std::max(1e-4f, ceilVal - knee);

    for (float& s : interleaved) {
        const float mag = std::abs(s);
        if (mag > knee) {
            const float sign = (s >= 0.0f) ? 1.0f : -1.0f;
            const float excess = (mag - knee) / headroom;
            s = sign * (knee + headroom * std::tanh(excess));
        }
    }
}

void applyAudioEffectPreset(
    std::vector<float>& interleaved,
    int32_t channels,
    double sampleRate,
    const std::string& preset
) {
    if (channels <= 0 || interleaved.size() < static_cast<size_t>(channels)) return;
    const std::string mode = toUpperAscii(preset);
    if (mode.empty() || mode == "NONE") return;

    const size_t ch = static_cast<size_t>(channels);
    const size_t frames = interleaved.size() / ch;
    const float sr = static_cast<float>(std::max(8000.0, sampleRate));

    auto clampUnit = [](float v) { return std::clamp(v, -1.0f, 1.0f); };

    if (mode == "BASS_BOOST") {
        constexpr float alpha = 0.08f;
        std::vector<float> lp(ch, 0.0f);
        for (size_t i = 0; i < frames; ++i) {
            const size_t base = i * ch;
            for (size_t c = 0; c < ch; ++c) {
                const float x = interleaved[base + c];
                lp[c] += alpha * (x - lp[c]);
                interleaved[base + c] = clampUnit(x + lp[c] * 0.85f);
            }
        }
    } else if (mode == "TREBLE") {
        constexpr float alpha = 0.22f;
        std::vector<float> lp(ch, 0.0f);
        for (size_t i = 0; i < frames; ++i) {
            const size_t base = i * ch;
            for (size_t c = 0; c < ch; ++c) {
                const float x = interleaved[base + c];
                lp[c] += alpha * (x - lp[c]);
                const float hp = x - lp[c];
                interleaved[base + c] = clampUnit(x + hp * 0.9f);
            }
        }
    } else if (mode == "WARM") {
        constexpr float alpha = 0.28f;
        std::vector<float> lp(ch, 0.0f);
        for (size_t i = 0; i < frames; ++i) {
            const size_t base = i * ch;
            for (size_t c = 0; c < ch; ++c) {
                const float x = interleaved[base + c];
                lp[c] += alpha * (x - lp[c]);
                interleaved[base + c] = clampUnit(lp[c] * 1.12f);
            }
        }
    } else if (mode == "RADIO") {
        constexpr float hpAlpha = 0.14f;
        constexpr float lpAlpha = 0.35f;
        std::vector<float> prevLp(ch, 0.0f);
        std::vector<float> band(ch, 0.0f);
        for (size_t i = 0; i < frames; ++i) {
            const size_t base = i * ch;
            for (size_t c = 0; c < ch; ++c) {
                const float x = interleaved[base + c];
                prevLp[c] += hpAlpha * (x - prevLp[c]);
                const float hp = x - prevLp[c];
                band[c] += lpAlpha * (hp - band[c]);
                interleaved[base + c] = clampUnit(band[c] * 1.65f);
            }
        }
    } else if (mode == "ECHO_LIGHT") {
        const size_t srInt = static_cast<size_t>(sr);
        const size_t delayFrames = std::clamp<size_t>(
            static_cast<size_t>(sr * 0.18f), 64, std::max<size_t>(64, srInt));
        constexpr float feedback = 0.30f;
        for (size_t i = delayFrames; i < frames; ++i) {
            const size_t cur = i * ch;
            const size_t prev = (i - delayFrames) * ch;
            for (size_t c = 0; c < ch; ++c) {
                interleaved[cur + c] = clampUnit(interleaved[cur + c] + interleaved[prev + c] * feedback);
            }
        }
    } else if (mode.rfind("VIB", 0) == 0) {
        for (size_t i = 0; i < frames; ++i) {
            const float mod = 0.85f + 0.15f * std::sin(static_cast<float>(i) * 0.002f);
            const size_t base = i * ch;
            for (size_t c = 0; c < ch; ++c) {
                interleaved[base + c] = clampUnit(interleaved[base + c] * mod);
            }
        }
    }
}

void mixClipWithOverlapCrossfade(
    std::vector<float>& mixed,
    const std::vector<float>& clipSamples,
    int32_t channels,
    size_t startFrame,
    size_t overlapInFrames,
    size_t overlapOutFrames
) {
    if (channels <= 0 || clipSamples.empty() || mixed.empty()) return;
    const size_t ch = static_cast<size_t>(channels);
    const size_t totalMixedFrames = mixed.size() / ch;
    const size_t clipFrames = clipSamples.size() / ch;
    if (startFrame >= totalMixedFrames || clipFrames == 0) return;

    const size_t inFrames = std::min(overlapInFrames, clipFrames);
    const size_t outFrames = std::min(overlapOutFrames, clipFrames);
    const size_t maxWritable = std::min(clipFrames, totalMixedFrames - startFrame);

    for (size_t f = 0; f < maxWritable; ++f) {
        float gain = 1.0f;
        if (inFrames > 0 && f < inFrames) {
            const double p = (static_cast<double>(f) + 0.5) / static_cast<double>(inFrames);
            gain *= static_cast<float>(std::sin(p * (kPi * 0.5)));
        }
        if (outFrames > 0 && f >= clipFrames - outFrames) {
            const size_t rem = (clipFrames - 1) - f;
            const double p = (static_cast<double>(rem) + 0.5) / static_cast<double>(outFrames);
            gain *= static_cast<float>(std::sin(p * (kPi * 0.5)));
        }
        const size_t dstBase = (startFrame + f) * ch;
        const size_t srcBase = f * ch;
        for (size_t c = 0; c < ch; ++c) {
            mixed[dstBase + c] += clipSamples[srcBase + c] * gain;
        }
    }
}

}  // namespace nexo::edit
