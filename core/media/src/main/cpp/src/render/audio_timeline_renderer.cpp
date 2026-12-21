#include "render/audio_timeline_renderer.h"

#include <media/NdkMediaCodec.h>
#include <media/NdkMediaExtractor.h>
#include <media/NdkMediaFormat.h>
#include <unistd.h>

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <unordered_map>
#include <vector>

#include "dsp/audio_fx.h"
#include "dsp/gain_fade.h"
#include "dsp/resampler.h"
#include "dsp/wav_io.h"
#include "dsp/wsola.h"
#include "media/media_helpers.h"
#include "plan/timeline_math.h"

namespace nexo::edit {
namespace {

struct DecodedAudio {
    int32_t sampleRate = 48000;
    int32_t channels = 2;
    std::vector<float> samples;
};

const SourceSpec* findSource(const EditPlanSpec& plan, const std::string& id) {
    for (const auto& s : plan.sources) {
        if (s.id == id) return &s;
    }
    return nullptr;
}

std::vector<float> convertChannels(const std::vector<float>& in, int32_t srcCh, int32_t dstCh) {
    if (srcCh == dstCh || srcCh <= 0 || dstCh <= 0) return in;
    const size_t frames = in.size() / static_cast<size_t>(srcCh);
    std::vector<float> out(frames * static_cast<size_t>(dstCh), 0.0f);
    for (size_t i = 0; i < frames; ++i) {
        if (dstCh == 1) {
            float sum = 0.0f;
            for (int32_t c = 0; c < srcCh; ++c) sum += in[i * srcCh + c];
            out[i] = sum / static_cast<float>(srcCh);
        } else if (srcCh == 1 && dstCh == 2) {
            const float v = in[i];
            out[i * 2] = v;
            out[i * 2 + 1] = v;
        } else {
            for (int32_t c = 0; c < dstCh; ++c) {
                out[i * dstCh + c] = in[i * srcCh + std::min(c, srcCh - 1)];
            }
        }
    }
    return out;
}

void reverseAudioFrames(std::vector<float>& interleaved, int32_t channels) {
    if (channels <= 0 || interleaved.empty()) return;
    const size_t totalFrames = interleaved.size() / static_cast<size_t>(channels);
    for (size_t f = 0; f < totalFrames / 2; ++f) {
        const size_t rev = totalFrames - 1 - f;
        for (int32_t c = 0; c < channels; ++c) {
            std::swap(
                interleaved[f * static_cast<size_t>(channels) + static_cast<size_t>(c)],
                interleaved[rev * static_cast<size_t>(channels) + static_cast<size_t>(c)]);
        }
    }
}

std::vector<float> stretchWithSpeedCurve(
    const std::vector<float>& pcm,
    int32_t channels,
    int32_t sampleRate,
    const SpeedCurveNative& curve) {
    if (!curve.isActive() || pcm.empty() || channels <= 0) {
        return pcm;
    }
    const size_t totalFrames = pcm.size() / static_cast<size_t>(channels);
    const size_t chunkCount = curve.bakedSpeeds.size();
    if (totalFrames < chunkCount * 4) {
        return timeStretchWsola(pcm, channels, sampleRate, clampSpeed(curve.bakedSpeeds[0]));
    }
    std::vector<float> result;
    result.reserve(pcm.size());
    for (size_t k = 0; k < chunkCount; ++k) {
        const size_t startFrame = (k * totalFrames) / chunkCount;
        const size_t endFrame = ((k + 1) * totalFrames) / chunkCount;
        if (endFrame <= startFrame) continue;
        std::vector<float> chunk(
            pcm.begin() + static_cast<ptrdiff_t>(startFrame * static_cast<size_t>(channels)),
            pcm.begin() + static_cast<ptrdiff_t>(endFrame * static_cast<size_t>(channels)));
        const double spd = clampSpeed(curve.bakedSpeeds[k]);
        if (std::abs(spd - 1.0) > 0.01) {
            chunk = timeStretchWsola(chunk, channels, sampleRate, spd);
        }
        result.insert(result.end(), chunk.begin(), chunk.end());
    }
    return result;
}

Status decodeAudioRange(
    const std::string& pathOrUri,
    int32_t explicitFd,
    int64_t startUs,
    int64_t endUs,
    DecodedAudio& out,
    const std::function<bool()>& isCancelled,
    std::string& errorOut) {
    out = DecodedAudio{};
    int64_t offset = 0, length = 0;
    const int fd = openSourceFd(pathOrUri, explicitFd, offset, length);
    if (fd < 0) {
        if (pathOrUri.rfind("content://", 0) == 0 && explicitFd < 0) {
            errorOut = "Unresolved content:// URI without fd: " + pathOrUri;
            return Status::Unsupported;
        }
        errorOut = "Unable to open audio source: " + pathOrUri;
        return Status::IoError;
    }

    AMediaExtractor* extractor = AMediaExtractor_new();
    if (!extractor) {
        close(fd);
        errorOut = "AMediaExtractor_new failed";
        return Status::CodecError;
    }
    const media_status_t st = AMediaExtractor_setDataSourceFd(extractor, fd, offset, length);
    close(fd);
    if (st != AMEDIA_OK) {
        AMediaExtractor_delete(extractor);
        errorOut = "AMediaExtractor_setDataSourceFd failed";
        return Status::IoError;
    }

    int32_t audioTrack = -1;
    AMediaFormat* fmt = nullptr;
    const char* mime = nullptr;
    const size_t trackCount = AMediaExtractor_getTrackCount(extractor);
    for (size_t i = 0; i < trackCount; ++i) {
        AMediaFormat* tf = AMediaExtractor_getTrackFormat(extractor, i);
        if (!tf) continue;
        const char* m = nullptr;
        if (AMediaFormat_getString(tf, AMEDIAFORMAT_KEY_MIME, &m) && m &&
            std::strncmp(m, "audio/", 6) == 0) {
            audioTrack = static_cast<int32_t>(i);
            fmt = tf;
            mime = m;
            break;
        }
        AMediaFormat_delete(tf);
    }

    if (audioTrack < 0 || !fmt || !mime) {
        if (fmt) AMediaFormat_delete(fmt);
        AMediaExtractor_delete(extractor);
        // Silent audio when source video has no audio track.
        return Status::Ok;
    }

    int32_t sr = 48000;
    int32_t ch = 2;
    AMediaFormat_getInt32(fmt, AMEDIAFORMAT_KEY_SAMPLE_RATE, &sr);
    AMediaFormat_getInt32(fmt, AMEDIAFORMAT_KEY_CHANNEL_COUNT, &ch);
    out.sampleRate = sr > 0 ? sr : 48000;
    out.channels = std::clamp(ch, 1, 2);

    AMediaCodec* codec = AMediaCodec_createDecoderByType(mime);
    if (!codec) {
        AMediaFormat_delete(fmt);
        AMediaExtractor_delete(extractor);
        errorOut = std::string("No audio decoder for ") + mime;
        return Status::Unsupported;
    }
    if (AMediaCodec_configure(codec, fmt, nullptr, nullptr, 0) != AMEDIA_OK ||
        AMediaCodec_start(codec) != AMEDIA_OK) {
        AMediaCodec_delete(codec);
        AMediaFormat_delete(fmt);
        AMediaExtractor_delete(extractor);
        errorOut = "Audio decoder configure/start failed";
        return Status::CodecError;
    }

    AMediaExtractor_selectTrack(extractor, static_cast<size_t>(audioTrack));
    if (startUs > 0) {
        AMediaExtractor_seekTo(extractor, startUs, AMEDIAEXTRACTOR_SEEK_PREVIOUS_SYNC);
    }

    bool sawInputEos = false;
    bool sawOutputEos = false;
    constexpr int64_t kTimeoutUs = 10000;
    int32_t actualSr = out.sampleRate;
    int32_t actualCh = out.channels;

    while (!sawOutputEos) {
        if (isCancelled && isCancelled()) {
            AMediaCodec_stop(codec);
            AMediaCodec_delete(codec);
            AMediaFormat_delete(fmt);
            AMediaExtractor_delete(extractor);
            errorOut = "Cancelled";
            return Status::Cancelled;
        }

        if (!sawInputEos) {
            const ssize_t inIdx = AMediaCodec_dequeueInputBuffer(codec, kTimeoutUs);
            if (inIdx >= 0) {
                size_t bufSize = 0;
                uint8_t* buf = AMediaCodec_getInputBuffer(codec, static_cast<size_t>(inIdx), &bufSize);
                const ssize_t sampleSize = buf ? AMediaExtractor_readSampleData(extractor, buf, bufSize) : -1;
                const int64_t ptsUs = AMediaExtractor_getSampleTime(extractor);
                if (sampleSize < 0 || (endUs > startUs && ptsUs > endUs + 200000)) {
                    AMediaCodec_queueInputBuffer(codec, static_cast<size_t>(inIdx), 0, 0, 0, AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM);
                    sawInputEos = true;
                } else {
                    AMediaCodec_queueInputBuffer(codec, static_cast<size_t>(inIdx), 0, static_cast<size_t>(sampleSize), static_cast<uint64_t>(std::max<int64_t>(0, ptsUs)), 0);
                    AMediaExtractor_advance(extractor);
                }
            }
        }

        AMediaCodecBufferInfo info{};
        const ssize_t outIdx = AMediaCodec_dequeueOutputBuffer(codec, &info, kTimeoutUs);
        if (outIdx == AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED) {
            AMediaFormat* outFmt = AMediaCodec_getOutputFormat(codec);
            if (outFmt) {
                AMediaFormat_getInt32(outFmt, AMEDIAFORMAT_KEY_SAMPLE_RATE, &actualSr);
                AMediaFormat_getInt32(outFmt, AMEDIAFORMAT_KEY_CHANNEL_COUNT, &actualCh);
                if (actualSr > 0) out.sampleRate = actualSr;
                if (actualCh > 0) out.channels = actualCh;
                AMediaFormat_delete(outFmt);
            }
        } else if (outIdx >= 0) {
            if ((info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM) != 0) {
                sawOutputEos = true;
            }
            if (info.size > 0 && (endUs <= startUs || info.presentationTimeUs <= endUs)) {
                size_t outSize = 0;
                uint8_t* outBuf = AMediaCodec_getOutputBuffer(codec, static_cast<size_t>(outIdx), &outSize);
                if (outBuf && info.presentationTimeUs + 50000 >= startUs) {
                    const size_t sampleCount = static_cast<size_t>(info.size) / sizeof(int16_t);
                    const auto* pcm = reinterpret_cast<const int16_t*>(outBuf + info.offset);
                    const size_t prevSize = out.samples.size();
                    out.samples.resize(prevSize + sampleCount);
                    for (size_t s = 0; s < sampleCount; ++s) {
                        out.samples[prevSize + s] = static_cast<float>(pcm[s]) / 32768.0f;
                    }
                }
            }
            AMediaCodec_releaseOutputBuffer(codec, static_cast<size_t>(outIdx), false);
        }
    }

    AMediaCodec_stop(codec);
    AMediaCodec_delete(codec);
    AMediaFormat_delete(fmt);
    AMediaExtractor_delete(extractor);
    return Status::Ok;
}

}  // namespace

Status renderAudioTimeline(
    const EditPlanSpec& plan,
    const std::string& outWavPath,
    const std::function<bool()>& isCancelled,
    const std::function<void(float, const std::string&)>& onProgress,
    std::string& errorOut) {
    if (outWavPath.empty()) {
        errorOut = "Empty output wav path";
        return Status::InvalidPlan;
    }

    const int32_t targetRate = plan.audioSampleRate > 0 ? plan.audioSampleRate : 48000;
    const int32_t targetCh = std::clamp(plan.audioChannels, 1, 2);

    std::vector<float> mixed;
    const size_t clipCount = plan.clips.size();

    for (size_t i = 0; i < clipCount; ++i) {
        if (isCancelled && isCancelled()) {
            errorOut = "Cancelled";
            return Status::Cancelled;
        }
        const auto& clip = plan.clips[i];
        const SourceSpec* src = findSource(plan, clip.sourceId);
        if (!src) {
            errorOut = "Clip references missing source: " + clip.sourceId;
            return Status::InvalidPlan;
        }

        const bool isFreezeHold = (clip.freezeAtSrcUs >= 0 && clip.freezeHoldUs > 0);
        const int64_t expectedClipDurUs = clipTimelineDurationUs(clip);
        const size_t expectedFrames = static_cast<size_t>(
            std::max<int64_t>(1, (expectedClipDurUs * targetRate) / 1'000'000));

        std::vector<float> clipSamples(expectedFrames * static_cast<size_t>(targetCh), 0.0f);
        if (!isFreezeHold && !clip.muted && (clip.volume > 0.0001 || !clip.volumeKeyframes.empty())) {
            DecodedAudio decoded;
            const Status dst = decodeAudioRange(
                src->uriString, src->fd, clip.srcStartUs, clip.srcEndUs, decoded, isCancelled, errorOut);
            if (dst == Status::Cancelled || dst == Status::Unsupported) return dst;
            if (dst == Status::Ok && !decoded.samples.empty()) {
                std::vector<float> chFixed = convertChannels(decoded.samples, decoded.channels, targetCh);
                std::vector<float> resampled = (decoded.sampleRate != targetRate)
                    ? resampleLinear(chFixed, targetCh, decoded.sampleRate, targetRate)
                    : std::move(chFixed);
                if (clip.reversed) {
                    reverseAudioFrames(resampled, targetCh);
                }
                std::vector<float> stretched;
                if (clip.speedCurve.isActive()) {
                    stretched = stretchWithSpeedCurve(resampled, targetCh, targetRate, clip.speedCurve);
                } else if (std::abs(clip.speed - 1.0) > 0.01) {
                    stretched = timeStretchWsola(resampled, targetCh, targetRate, clip.speed);
                } else {
                    stretched = std::move(resampled);
                }
                applyGainKeyframesAndFades(
                    stretched,
                    targetCh,
                    targetRate,
                    static_cast<float>(clip.volume),
                    clip.volumeKeyframes,
                    clip.muted,
                    clip.fadeInUs,
                    clip.fadeOutUs);
                const size_t copyCount = std::min(clipSamples.size(), stretched.size());
                std::copy_n(stretched.data(), copyCount, clipSamples.data());
            }
        }

        mixed.insert(mixed.end(), clipSamples.begin(), clipSamples.end());
        if (onProgress) {
            onProgress(static_cast<float>(i + 1) / static_cast<float>(std::max<size_t>(1, clipCount)) * 0.85f, "audio_clips");
        }
    }

    // Mix optional music tracks on top of timeline audio.
    const size_t totalFrames = mixed.size() / static_cast<size_t>(targetCh);
    for (const auto& mt : plan.musicTracks) {
        if (isCancelled && isCancelled()) {
            errorOut = "Cancelled";
            return Status::Cancelled;
        }
        if (mt.uriString.empty() && mt.fd < 0) continue;
        DecodedAudio music;
        const int64_t endUs = mt.durationUs > 0 ? mt.durationUs : 0;
        const Status mst = decodeAudioRange(mt.uriString, mt.fd, 0, endUs, music, isCancelled, errorOut);
        if (mst == Status::Cancelled || mst == Status::Unsupported) return mst;
        if (mst != Status::Ok || music.samples.empty()) continue;

        std::vector<float> chFixed = convertChannels(music.samples, music.channels, targetCh);
        std::vector<float> resampled = (music.sampleRate != targetRate)
            ? resampleLinear(chFixed, targetCh, music.sampleRate, targetRate)
            : std::move(chFixed);
        applyGainKeyframesAndFades(
            resampled,
            targetCh,
            targetRate,
            static_cast<float>(mt.volume),
            mt.volumeKeyframes,
            false,
            mt.fadeInUs,
            mt.fadeOutUs);
        const size_t startFrame = static_cast<size_t>(std::max<int64_t>(0, (mt.startUs * targetRate) / 1'000'000));
        const size_t musicFrames = resampled.size() / static_cast<size_t>(targetCh);
        for (size_t f = 0; f < musicFrames && (startFrame + f) < totalFrames; ++f) {
            for (int32_t c = 0; c < targetCh; ++c) {
                const size_t dstIdx = (startFrame + f) * static_cast<size_t>(targetCh) + static_cast<size_t>(c);
                const size_t srcIdx = f * static_cast<size_t>(targetCh) + static_cast<size_t>(c);
                mixed[dstIdx] += resampled[srcIdx];
            }
        }
    }

    // Transparent soft-knee limiting avoids harsh clipping when voice + music sum above 0 dBFS.
    applySoftLimiter(mixed, 0.98f, 0.82f);

    const std::string tmpWav = outWavPath + ".tmp";
    WavData wav;
    wav.sampleRate = targetRate;
    wav.channels = targetCh;
    wav.samples = std::move(mixed);
    if (!writeWav16(tmpWav, wav)) {
        std::remove(tmpWav.c_str());
        errorOut = "Failed to write temporary timeline WAV";
        return Status::IoError;
    }
    if (!atomicRenameFile(tmpWav, outWavPath)) {
        std::remove(tmpWav.c_str());
        errorOut = "Failed to finalize timeline WAV";
        return Status::IoError;
    }
    if (onProgress) onProgress(1.0f, "done");
    return Status::Ok;
}

}  // namespace nexo::edit
