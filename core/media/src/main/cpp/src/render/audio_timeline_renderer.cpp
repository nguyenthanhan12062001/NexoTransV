#include "render/audio_timeline_renderer.h"

#include <media/NdkMediaCodec.h>
#include <media/NdkMediaExtractor.h>
#include <media/NdkMediaFormat.h>
#include <unistd.h>

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <fstream>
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
    if (trackCount == 0) {
        AMediaExtractor_delete(extractor);
        errorOut = "Media source contains no tracks (corrupt or unsupported): " + pathOrUri;
        return Status::IoError;
    }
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
        // Silent audio when valid container has video/other tracks and no audio track.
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
            if (info.size > 0 && (endUs <= startUs || info.presentationTimeUs < endUs)) {
                size_t outSize = 0;
                uint8_t* outBuf = AMediaCodec_getOutputBuffer(codec, static_cast<size_t>(outIdx), &outSize);
                if (outBuf) {
                    const size_t ch = static_cast<size_t>(std::max(1, out.channels));
                    const size_t totalFrames = (static_cast<size_t>(info.size) / sizeof(int16_t)) / ch;
                    const int64_t srSafe = std::max(1, out.sampleRate);
                    const int64_t bufDurUs = (static_cast<int64_t>(totalFrames) * 1'000'000LL) / srSafe;
                    const int64_t bufEndUs = info.presentationTimeUs + bufDurUs;
                    if (bufEndUs > startUs && totalFrames > 0) {
                        size_t startFrame = 0;
                        if (info.presentationTimeUs < startUs) {
                            startFrame = static_cast<size_t>(
                                std::min<int64_t>(static_cast<int64_t>(totalFrames),
                                                  ((startUs - info.presentationTimeUs) * srSafe) / 1'000'000LL));
                        }
                        size_t endFrame = totalFrames;
                        if (endUs > startUs && bufEndUs > endUs) {
                            endFrame = static_cast<size_t>(
                                std::min<int64_t>(static_cast<int64_t>(totalFrames),
                                                  ((endUs - info.presentationTimeUs) * srSafe) / 1'000'000LL));
                        }
                        if (endFrame > startFrame) {
                            const size_t keepSamples = (endFrame - startFrame) * ch;
                            const size_t offsetSamples = startFrame * ch;
                            const auto* pcm = reinterpret_cast<const int16_t*>(outBuf + info.offset);
                            const size_t prevSize = out.samples.size();
                            out.samples.resize(prevSize + keepSamples);
                            for (size_t s = 0; s < keepSamples; ++s) {
                                out.samples[prevSize + s] = static_cast<float>(pcm[offsetSamples + s]) / 32768.0f;
                            }
                        }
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

    const int64_t totalTimelineUs = totalTimelineDurationUs(plan.clips);
    const size_t totalFrames = static_cast<size_t>(
        std::max<int64_t>(1, (totalTimelineUs * targetRate) / 1'000'000));
    const std::vector<int64_t> offsetsUs = clipStartOffsetsUs(plan.clips);
    const size_t clipCount = plan.clips.size();

    struct TempAudioSpan {
        std::string path;
        size_t startFrame = 0;
        size_t frameCount = 0;
    };
    struct TempSpanGuard {
        std::vector<TempAudioSpan> spans;
        ~TempSpanGuard() {
            for (const auto& sp : spans) {
                if (!sp.path.empty()) std::remove(sp.path.c_str());
            }
        }
    } spanGuard;

    auto writeTempFloatSpan = [&](const std::string& path,
                                  const std::vector<float>& interleaved,
                                  size_t frameCount) -> bool {
        if (frameCount == 0 || interleaved.empty()) return true;
        std::ofstream os(path, std::ios::binary | std::ios::trunc);
        if (!os.is_open()) return false;
        const size_t sampleCount = std::min(interleaved.size(), frameCount * static_cast<size_t>(targetCh));
        os.write(reinterpret_cast<const char*>(interleaved.data()),
                 static_cast<std::streamsize>(sampleCount * sizeof(float)));
        os.flush();
        return os.good();
    };

    for (size_t i = 0; i < clipCount; ++i) {
        if (isCancelled && isCancelled()) {
            errorOut = "Cancelled";
            return Status::Cancelled;
        }
        const auto& clip = plan.clips[i];
        const SourceSpec* src = findSource(plan, clip.sourceId);
        if (!src) {
            errorOut = "Clip " + clip.id + " references missing source: " + clip.sourceId;
            return Status::InvalidPlan;
        }

        const bool isImageSource = (src->mimeType.rfind("image/", 0) == 0);
        const bool isFreezeHold = (clip.freezeAtSrcUs >= 0 && clip.freezeHoldUs > 0);
        const int64_t expectedClipDurUs = clipTimelineDurationUs(clip);
        const size_t expectedFrames = static_cast<size_t>(
            std::max<int64_t>(1, (expectedClipDurUs * targetRate) / 1'000'000));

        if (!isImageSource && !isFreezeHold && !clip.muted &&
            (clip.volume > 0.0001 || !clip.volumeKeyframes.empty())) {
            DecodedAudio decoded;
            std::string clipErr;
            const Status dst = decodeAudioRange(
                src->uriString, src->fd, clip.srcStartUs, clip.srcEndUs, decoded, isCancelled, clipErr);
            if (dst != Status::Ok) {
                errorOut = (dst == Status::Cancelled)
                    ? "Cancelled"
                    : ("Clip " + clip.id + ": " + clipErr);
                return dst;
            }
            if (!decoded.samples.empty()) {
                std::vector<float> chFixed = convertChannels(decoded.samples, decoded.channels, targetCh);
                decoded.samples.clear();
                decoded.samples.shrink_to_fit();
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

                const size_t startFrame = static_cast<size_t>(
                    std::max<int64_t>(0, (offsetsUs[i] * targetRate) / 1'000'000));
                const size_t usableFrames = std::min(expectedFrames, stretched.size() / static_cast<size_t>(targetCh));
                const int64_t overlapInUs = clipTransitionOverlapUs(plan.clips, i);
                const int64_t overlapOutUs = (i + 1 < clipCount) ? clipTransitionOverlapUs(plan.clips, i + 1) : 0;
                const size_t inFrames = static_cast<size_t>(std::max<int64_t>(0, (overlapInUs * targetRate) / 1'000'000));
                const size_t outFrames = static_cast<size_t>(std::max<int64_t>(0, (overlapOutUs * targetRate) / 1'000'000));
                constexpr double kHalfPi = 1.5707963267948966;
                for (size_t f = 0; f < usableFrames; ++f) {
                    float gain = 1.0f;
                    if (inFrames > 0 && f < inFrames) {
                        const double p = (static_cast<double>(f) + 0.5) / static_cast<double>(inFrames);
                        gain *= static_cast<float>(std::sin(p * kHalfPi));
                    }
                    if (outFrames > 0 && usableFrames >= outFrames && f >= (usableFrames - outFrames)) {
                        const size_t rem = (usableFrames - 1) - f;
                        const double p = (static_cast<double>(rem) + 0.5) / static_cast<double>(outFrames);
                        gain *= static_cast<float>(std::sin(p * kHalfPi));
                    }
                    if (gain < 0.9999f) {
                        for (int32_t c = 0; c < targetCh; ++c) {
                            stretched[f * static_cast<size_t>(targetCh) + static_cast<size_t>(c)] *= gain;
                        }
                    }
                }
                const size_t clampedFrames = (startFrame < totalFrames)
                    ? std::min(usableFrames, totalFrames - startFrame)
                    : 0;
                if (clampedFrames > 0) {
                    const std::string partPath = outWavPath + ".c" + std::to_string(i) + ".f32";
                    if (!writeTempFloatSpan(partPath, stretched, clampedFrames)) {
                        std::remove(partPath.c_str());
                        errorOut = "Failed to stage clip audio temp chunk";
                        return Status::IoError;
                    }
                    spanGuard.spans.push_back({partPath, startFrame, clampedFrames});
                }
            }
        }

        if (onProgress) {
            onProgress(static_cast<float>(i + 1) / static_cast<float>(std::max<size_t>(1, clipCount)) * 0.65f, "audio_clips");
        }
    }

    // Decode & stage optional music tracks one at a time.
    for (size_t m = 0; m < plan.musicTracks.size(); ++m) {
        if (isCancelled && isCancelled()) {
            errorOut = "Cancelled";
            return Status::Cancelled;
        }
        const auto& mt = plan.musicTracks[m];
        if ((mt.uriString.empty() && mt.fd < 0) ||
            (mt.volume <= 0.0001 && mt.volumeKeyframes.empty())) {
            continue;
        }
        DecodedAudio music;
        std::string musicErr;
        const int64_t trimStartUs = std::max<int64_t>(0, mt.trimOffsetUs);
        const int64_t endUs = (mt.durationUs > 0) ? (trimStartUs + mt.durationUs) : 0;
        const Status mst = decodeAudioRange(mt.uriString, mt.fd, trimStartUs, endUs, music, isCancelled, musicErr);
        if (mst != Status::Ok) {
            errorOut = (mst == Status::Cancelled)
                ? "Cancelled"
                : ("Music " + mt.id + ": " + musicErr);
            return mst;
        }
        if (music.samples.empty()) continue;

        std::vector<float> chFixed = convertChannels(music.samples, music.channels, targetCh);
        music.samples.clear();
        music.samples.shrink_to_fit();
        std::vector<float> resampled = (music.sampleRate != targetRate)
            ? resampleLinear(chFixed, targetCh, music.sampleRate, targetRate)
            : std::move(chFixed);
        applyAudioEffectPreset(resampled, targetCh, static_cast<double>(targetRate), mt.audioEffect);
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
        const size_t clampedFrames = (startFrame < totalFrames)
            ? std::min(musicFrames, totalFrames - startFrame)
            : 0;
        if (clampedFrames > 0) {
            const std::string partPath = outWavPath + ".m" + std::to_string(m) + ".f32";
            if (!writeTempFloatSpan(partPath, resampled, clampedFrames)) {
                std::remove(partPath.c_str());
                errorOut = "Failed to stage music temp chunk";
                return Status::IoError;
            }
            spanGuard.spans.push_back({partPath, startFrame, clampedFrames});
        }
    }

    // Decode & stage optional PIP_VIDEO overlay audio tracks one at a time.
    for (size_t o = 0; o < plan.overlays.size(); ++o) {
        if (isCancelled && isCancelled()) {
            errorOut = "Cancelled";
            return Status::Cancelled;
        }
        const auto& ov = plan.overlays[o];
        if (ov.kind != "PIP_VIDEO" || ov.sourceId.empty() || ov.muted || ov.volume <= 0.0001) {
            continue;
        }
        const SourceSpec* src = findSource(plan, ov.sourceId);
        if (!src || src->mimeType.rfind("image/", 0) == 0) {
            continue;
        }
        const int64_t ovDurUs = std::max<int64_t>(0, ov.timelineEndUs - ov.timelineStartUs);
        if (ovDurUs <= 0) continue;

        DecodedAudio pipAudio;
        std::string pipErr;
        const int64_t pipSrcStartUs = std::max<int64_t>(0, ov.srcStartUs);
        const int64_t pipSrcEndUs = (ov.srcEndUs > pipSrcStartUs) ? ov.srcEndUs : 0;
        const Status pst = decodeAudioRange(
            src->uriString, src->fd, pipSrcStartUs, pipSrcEndUs, pipAudio, isCancelled, pipErr);
        if (pst == Status::Cancelled) {
            errorOut = "Cancelled";
            return Status::Cancelled;
        }
        // Gracefully skip video-only PIP containers without an audio stream.
        if (pst != Status::Ok || pipAudio.samples.empty()) {
            continue;
        }

        std::vector<float> chFixed = convertChannels(pipAudio.samples, pipAudio.channels, targetCh);
        pipAudio.samples.clear();
        pipAudio.samples.shrink_to_fit();
        std::vector<float> resampled = (pipAudio.sampleRate != targetRate)
            ? resampleLinear(chFixed, targetCh, pipAudio.sampleRate, targetRate)
            : std::move(chFixed);
        std::vector<float> stretched;
        if (std::abs(ov.speed - 1.0) > 0.01) {
            stretched = timeStretchWsola(resampled, targetCh, targetRate, std::clamp(ov.speed, 0.1, 10.0));
        } else {
            stretched = std::move(resampled);
        }
        std::vector<KeyframeNative> emptyKf;
        applyGainKeyframesAndFades(
            stretched,
            targetCh,
            targetRate,
            static_cast<float>(std::clamp(ov.volume, 0.0, 2.0)),
            emptyKf,
            false,
            0,
            0);

        const size_t startFrame = static_cast<size_t>(std::max<int64_t>(0, (ov.timelineStartUs * targetRate) / 1'000'000));
        const size_t expectedOvFrames = static_cast<size_t>(std::max<int64_t>(1, (ovDurUs * targetRate) / 1'000'000));
        const size_t decodedFrames = stretched.size() / static_cast<size_t>(targetCh);
        const size_t usableFrames = std::min(expectedOvFrames, decodedFrames);
        const size_t clampedFrames = (startFrame < totalFrames)
            ? std::min(usableFrames, totalFrames - startFrame)
            : 0;
        if (clampedFrames > 0) {
            const std::string partPath = outWavPath + ".p" + std::to_string(o) + ".f32";
            if (!writeTempFloatSpan(partPath, stretched, clampedFrames)) {
                std::remove(partPath.c_str());
                errorOut = "Failed to stage PIP overlay audio temp chunk";
                return Status::IoError;
            }
            spanGuard.spans.push_back({partPath, startFrame, clampedFrames});
        }
    }

    // Stream mix in bounded 4-second chunks -> apply soft limiter -> write PCM16 via WavStreamWriter.
    const std::string tmpWav = outWavPath + ".tmp";
    WavStreamWriter writer;
    if (!writer.open(tmpWav, targetRate, targetCh)) {
        errorOut = "Failed to open temporary streaming timeline WAV";
        return Status::IoError;
    }

    const size_t kChunkFrames = static_cast<size_t>(targetRate) * 4u;
    std::vector<float> chunkBuf;
    std::vector<float> spanReadBuf;
    for (size_t chunkStart = 0; chunkStart < totalFrames; chunkStart += kChunkFrames) {
        if (isCancelled && isCancelled()) {
            writer.abort();
            errorOut = "Cancelled";
            return Status::Cancelled;
        }
        const size_t chunkFrames = std::min(kChunkFrames, totalFrames - chunkStart);
        const size_t chunkEnd = chunkStart + chunkFrames;
        chunkBuf.assign(chunkFrames * static_cast<size_t>(targetCh), 0.0f);

        for (const auto& sp : spanGuard.spans) {
            const size_t spEnd = sp.startFrame + sp.frameCount;
            if (spEnd <= chunkStart || sp.startFrame >= chunkEnd) continue;
            const size_t ovStart = std::max(chunkStart, sp.startFrame);
            const size_t ovEnd = std::min(chunkEnd, spEnd);
            const size_t ovFrames = ovEnd - ovStart;
            if (ovFrames == 0) continue;

            const size_t samplesToRead = ovFrames * static_cast<size_t>(targetCh);
            spanReadBuf.resize(samplesToRead);
            std::ifstream is(sp.path, std::ios::binary);
            if (!is.is_open()) {
                writer.abort();
                errorOut = "Failed to open staged audio span";
                return Status::IoError;
            }
            const std::streamoff byteOffset = static_cast<std::streamoff>(
                (ovStart - sp.startFrame) * static_cast<size_t>(targetCh) * sizeof(float));
            is.seekg(byteOffset, std::ios::beg);
            is.read(reinterpret_cast<char*>(spanReadBuf.data()),
                    static_cast<std::streamsize>(samplesToRead * sizeof(float)));
            if (!is.good()) {
                writer.abort();
                errorOut = "Failed to read staged audio span";
                return Status::IoError;
            }
            const size_t dstBase = (ovStart - chunkStart) * static_cast<size_t>(targetCh);
            for (size_t k = 0; k < samplesToRead; ++k) {
                chunkBuf[dstBase + k] += spanReadBuf[k];
            }
        }

        // Stateless soft-knee limiter per chunk keeps headroom identical to full-buffer pass.
        applySoftLimiter(chunkBuf, 0.98f, 0.82f);
        if (!writer.writeFloats(chunkBuf.data(), chunkBuf.size())) {
            writer.abort();
            errorOut = "Failed to write streaming timeline WAV chunk";
            return Status::IoError;
        }
        if (onProgress) {
            const float mixRatio = static_cast<float>(chunkEnd) / static_cast<float>(totalFrames);
            onProgress(0.65f + mixRatio * 0.30f, "audio_mix_stream");
        }
    }

    if (!writer.finalize()) {
        std::remove(tmpWav.c_str());
        errorOut = "Failed to finalize streaming timeline WAV";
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
