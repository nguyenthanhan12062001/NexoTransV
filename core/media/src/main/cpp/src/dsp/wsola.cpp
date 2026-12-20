#include "dsp/wsola.h"

#include <algorithm>
#include <cmath>
#include <limits>

namespace nexo::edit {

std::vector<float> timeStretchWsola(
    const std::vector<float>& interleaved,
    int32_t channels,
    int32_t sampleRate,
    double speed) {
    if (channels <= 0 || sampleRate <= 0 || interleaved.empty()) {
        return {};
    }
    const double safeSpeed = std::isfinite(speed) ? std::clamp(speed, 0.25, 4.0) : 1.0;
    if (std::fabs(safeSpeed - 1.0) < 1e-4) {
        return interleaved;
    }

    const size_t ch = static_cast<size_t>(channels);
    const size_t inFrames = interleaved.size() / ch;
    const size_t outFrames = std::max<size_t>(
        1, static_cast<size_t>(std::llround(static_cast<double>(inFrames) / safeSpeed)));

    // 40 ms Hann window, 20 ms synthesis hop, 10 ms search tolerance.
    const size_t winSize = std::max<size_t>(64, static_cast<size_t>(sampleRate / 25));
    const size_t synHop = std::max<size_t>(32, winSize / 2);
    const size_t searchMax = std::max<size_t>(16, winSize / 4);

    if (inFrames <= winSize) {
        // Fallback linear time map for ultra-short segments.
        std::vector<float> shortOut(outFrames * ch, 0.0f);
        for (size_t i = 0; i < outFrames; ++i) {
            const double pos = static_cast<double>(i) * safeSpeed;
            const size_t idx = std::min(static_cast<size_t>(std::floor(pos)), inFrames - 1);
            for (size_t c = 0; c < ch; ++c) {
                shortOut[i * ch + c] = interleaved[idx * ch + c];
            }
        }
        return shortOut;
    }

    constexpr double kTwoPi = 6.28318530717958647692;
    std::vector<float> window(winSize, 0.0f);
    for (size_t i = 0; i < winSize; ++i) {
        window[i] = static_cast<float>(0.5 * (1.0 - std::cos(kTwoPi * static_cast<double>(i) /
                                                             static_cast<double>(winSize - 1))));
    }

    std::vector<float> out((outFrames + winSize) * ch, 0.0f);
    std::vector<float> norm(outFrames + winSize, 0.0f);

    size_t outPos = 0;
    size_t prevSrcPos = 0;
    while (outPos < outFrames) {
        const size_t nominalSrc = std::min(
            inFrames - winSize,
            static_cast<size_t>(std::llround(static_cast<double>(outPos) * safeSpeed)));

        size_t bestSrc = nominalSrc;
        if (outPos > 0) {
            const size_t expectedNat = std::min(inFrames - winSize, prevSrcPos + synHop);
            const size_t searchStart = (nominalSrc > searchMax) ? (nominalSrc - searchMax) : 0;
            const size_t searchEnd = std::min(inFrames - winSize, nominalSrc + searchMax);
            const size_t cmpLen = std::min<size_t>(synHop, winSize / 2);
            double bestCorr = -std::numeric_limits<double>::infinity();
            for (size_t cand = searchStart; cand <= searchEnd; cand += 2) {
                double num = 0.0;
                double denA = 0.0;
                double denB = 0.0;
                for (size_t i = 0; i < cmpLen; i += 2) {
                    const float a = interleaved[(expectedNat + i) * ch];
                    const float b = interleaved[(cand + i) * ch];
                    num += static_cast<double>(a) * static_cast<double>(b);
                    denA += static_cast<double>(a) * static_cast<double>(a);
                    denB += static_cast<double>(b) * static_cast<double>(b);
                }
                const double denom = std::sqrt(denA * denB) + 1e-9;
                const double corr = num / denom;
                if (corr > bestCorr) {
                    bestCorr = corr;
                    bestSrc = cand;
                }
            }
        }

        for (size_t i = 0; i < winSize; ++i) {
            const float w = window[i];
            norm[outPos + i] += w;
            for (size_t c = 0; c < ch; ++c) {
                out[(outPos + i) * ch + c] += interleaved[(bestSrc + i) * ch + c] * w;
            }
        }

        prevSrcPos = bestSrc;
        outPos += synHop;
    }

    std::vector<float> result(outFrames * ch, 0.0f);
    for (size_t i = 0; i < outFrames; ++i) {
        const float n = norm[i] > 1e-4f ? norm[i] : 1.0f;
        for (size_t c = 0; c < ch; ++c) {
            result[i * ch + c] = std::clamp(out[i * ch + c] / n, -1.0f, 1.0f);
        }
    }
    return result;
}

}  // namespace nexo::edit
