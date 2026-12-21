#include "dsp/audio_fx.h"

#include <algorithm>
#include <cmath>

namespace nexo::edit {
namespace {

constexpr double kPi = 3.14159265358979323846;

double dbToLinear(double db) {
    return std::pow(10.0, db / 20.0);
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

}  // namespace nexo::edit
