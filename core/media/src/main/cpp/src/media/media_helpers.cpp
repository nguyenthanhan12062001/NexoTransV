#include "media/media_helpers.h"

#include <fcntl.h>
#include <media/NdkMediaCodec.h>
#include <media/NdkMediaExtractor.h>
#include <media/NdkMediaFormat.h>
#include <media/NdkMediaMuxer.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <cstdio>
#include <cstring>
#include <sstream>

namespace nexo::edit {
namespace {

struct ExtractorGuard {
    AMediaExtractor* ptr = nullptr;
    ~ExtractorGuard() {
        if (ptr) AMediaExtractor_delete(ptr);
    }
};

struct FormatGuard {
    AMediaFormat* ptr = nullptr;
    ~FormatGuard() {
        if (ptr) AMediaFormat_delete(ptr);
    }
};

struct MuxerGuard {
    AMediaMuxer* ptr = nullptr;
    ~MuxerGuard() {
        if (ptr) AMediaMuxer_delete(ptr);
    }
};

std::string jsonEscape(const std::string& s) {
    std::string out;
    out.reserve(s.size() + 4);
    for (char c : s) {
        switch (c) {
            case '\\': out += "\\\\"; break;
            case '"': out += "\\\""; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default: out.push_back(c); break;
        }
    }
    return out;
}

bool isHdrFormat(AMediaFormat* fmt) {
    if (!fmt) return false;
    int32_t transfer = 0;
    // Standard color-transfer values: 6 = ST2084 (PQ), 7 = HLG.
    if (AMediaFormat_getInt32(fmt, "color-transfer", &transfer)) {
        if (transfer == 6 || transfer == 7) return true;
    }
    int32_t profile = 0;
    if (AMediaFormat_getInt32(fmt, "profile", &profile)) {
        const char* mime = nullptr;
        if (AMediaFormat_getString(fmt, AMEDIAFORMAT_KEY_MIME, &mime) && mime) {
            // HEVCMain10HDR10 / HDR10Plus profiles = 0x1000 / 0x2000
            if (std::strstr(mime, "hevc") != nullptr && (profile == 4096 || profile == 8192)) {
                return true;
            }
        }
    }
    return false;
}

int64_t fileSizeFromFd(int fd) {
    struct stat st {};
    if (fstat(fd, &st) != 0) return -1;
    return static_cast<int64_t>(st.st_size);
}

std::string stripFileScheme(const std::string& uri) {
    if (uri.rfind("file://", 0) == 0) {
        return uri.substr(7);
    }
    return uri;
}

}  // namespace

int openSourceFd(const std::string& pathOrUri, int32_t explicitFd, int64_t& outOffset, int64_t& outLength) {
    outOffset = 0;
    outLength = 0;
    if (explicitFd >= 0) {
        const int dupFd = dup(explicitFd);
        if (dupFd >= 0) {
            const int64_t sz = fileSizeFromFd(dupFd);
            if (sz > 0) outLength = sz;
            return dupFd;
        }
    }
    if (pathOrUri.empty()) return -1;
    const std::string path = stripFileScheme(pathOrUri);
    if (path.empty() || path.rfind("content://", 0) == 0) {
        return -1;
    }
    const int fd = open(path.c_str(), O_RDONLY | O_CLOEXEC);
    if (fd < 0) return -1;
    const int64_t sz = fileSizeFromFd(fd);
    if (sz > 0) outLength = sz;
    return fd;
}

Status probeMediaFd(int fd, int64_t offset, int64_t length, MediaProbeResult& out, std::string& errorOut) {
    out = MediaProbeResult{};
    if (fd < 0) {
        errorOut = "Invalid media file descriptor";
        return Status::IoError;
    }
    if (length <= 0) {
        const int64_t sz = fileSizeFromFd(fd);
        if (sz <= 0) {
            errorOut = "Unable to determine media file size";
            return Status::IoError;
        }
        length = std::max<int64_t>(0, sz - offset);
    }

    ExtractorGuard extractor{AMediaExtractor_new()};
    if (!extractor.ptr) {
        errorOut = "AMediaExtractor_new failed";
        return Status::CodecError;
    }

    const media_status_t st = AMediaExtractor_setDataSourceFd(extractor.ptr, fd, offset, length);
    if (st != AMEDIA_OK) {
        errorOut = "AMediaExtractor_setDataSourceFd failed: " + std::to_string(static_cast<int>(st));
        return Status::IoError;
    }

    const size_t trackCount = AMediaExtractor_getTrackCount(extractor.ptr);
    for (size_t i = 0; i < trackCount; ++i) {
        FormatGuard fmt{AMediaExtractor_getTrackFormat(extractor.ptr, i)};
        if (!fmt.ptr) continue;
        const char* mime = nullptr;
        if (!AMediaFormat_getString(fmt.ptr, AMEDIAFORMAT_KEY_MIME, &mime) || !mime) continue;
        int64_t dur = 0;
        AMediaFormat_getInt64(fmt.ptr, AMEDIAFORMAT_KEY_DURATION, &dur);
        if (dur > out.durationUs) out.durationUs = dur;

        if (!out.hasVideo && std::strncmp(mime, "video/", 6) == 0) {
            out.hasVideo = true;
            out.videoTrackIndex = static_cast<int32_t>(i);
            out.videoMime = mime;
            AMediaFormat_getInt32(fmt.ptr, AMEDIAFORMAT_KEY_WIDTH, &out.width);
            AMediaFormat_getInt32(fmt.ptr, AMEDIAFORMAT_KEY_HEIGHT, &out.height);
            AMediaFormat_getInt32(fmt.ptr, "rotation-degrees", &out.rotationDeg);
            int32_t fps = 0;
            if (AMediaFormat_getInt32(fmt.ptr, AMEDIAFORMAT_KEY_FRAME_RATE, &fps) && fps > 0) {
                out.frameRate = fps;
            }
            out.isHdr = isHdrFormat(fmt.ptr);
        } else if (!out.hasAudio && std::strncmp(mime, "audio/", 6) == 0) {
            out.hasAudio = true;
            out.audioTrackIndex = static_cast<int32_t>(i);
            out.audioMime = mime;
            AMediaFormat_getInt32(fmt.ptr, AMEDIAFORMAT_KEY_SAMPLE_RATE, &out.audioSampleRate);
            AMediaFormat_getInt32(fmt.ptr, AMEDIAFORMAT_KEY_CHANNEL_COUNT, &out.audioChannels);
        }
    }

    if (!out.hasVideo && !out.hasAudio) {
        errorOut = "No audio or video tracks found";
        return Status::Unsupported;
    }
    return Status::Ok;
}

std::string probeResultToJson(const MediaProbeResult& info) {
    std::ostringstream oss;
    oss << "{"
        << "\"width\":" << info.width
        << ",\"height\":" << info.height
        << ",\"durationUs\":" << info.durationUs
        << ",\"rotationDeg\":" << info.rotationDeg
        << ",\"isHdr\":" << (info.isHdr ? "true" : "false")
        << ",\"hasAudio\":" << (info.hasAudio ? "true" : "false")
        << ",\"videoMime\":\"" << jsonEscape(info.videoMime) << "\""
        << ",\"audioMime\":\"" << jsonEscape(info.audioMime) << "\""
        << "}";
    return oss.str();
}

Status scanSyncSamplesFd(
    int fd,
    int64_t offset,
    int64_t length,
    std::vector<int64_t>& outTimestampsUs,
    std::string& errorOut) {
    outTimestampsUs.clear();
    if (fd < 0) {
        errorOut = "Invalid file descriptor";
        return Status::IoError;
    }
    if (length <= 0) {
        const int64_t sz = fileSizeFromFd(fd);
        if (sz <= 0) {
            errorOut = "Unable to determine media size";
            return Status::IoError;
        }
        length = std::max<int64_t>(0, sz - offset);
    }

    ExtractorGuard extractor{AMediaExtractor_new()};
    if (!extractor.ptr) {
        errorOut = "AMediaExtractor_new failed";
        return Status::CodecError;
    }
    if (AMediaExtractor_setDataSourceFd(extractor.ptr, fd, offset, length) != AMEDIA_OK) {
        errorOut = "AMediaExtractor_setDataSourceFd failed";
        return Status::IoError;
    }

    int32_t videoTrack = -1;
    const size_t trackCount = AMediaExtractor_getTrackCount(extractor.ptr);
    for (size_t i = 0; i < trackCount; ++i) {
        FormatGuard fmt{AMediaExtractor_getTrackFormat(extractor.ptr, i)};
        if (!fmt.ptr) continue;
        const char* mime = nullptr;
        if (AMediaFormat_getString(fmt.ptr, AMEDIAFORMAT_KEY_MIME, &mime) && mime &&
            std::strncmp(mime, "video/", 6) == 0) {
            videoTrack = static_cast<int32_t>(i);
            break;
        }
    }
    if (videoTrack < 0) {
        errorOut = "No video track found";
        return Status::Unsupported;
    }

    AMediaExtractor_selectTrack(extractor.ptr, static_cast<size_t>(videoTrack));
    constexpr size_t kMaxSyncSamples = 4096;
    while (outTimestampsUs.size() < kMaxSyncSamples) {
        const int64_t pts = AMediaExtractor_getSampleTime(extractor.ptr);
        if (pts < 0) break;
        const uint32_t flags = AMediaExtractor_getSampleFlags(extractor.ptr);
        if ((flags & AMEDIAEXTRACTOR_SAMPLE_FLAG_SYNC) != 0) {
            if (outTimestampsUs.empty() || pts > outTimestampsUs.back()) {
                outTimestampsUs.push_back(pts);
            }
        }
        if (!AMediaExtractor_advance(extractor.ptr)) break;
    }
    return Status::Ok;
}

bool atomicRenameFile(const std::string& tmpPath, const std::string& dstPath) {
    if (std::rename(tmpPath.c_str(), dstPath.c_str()) == 0) {
        return true;
    }
    std::remove(dstPath.c_str());
    return std::rename(tmpPath.c_str(), dstPath.c_str()) == 0;
}

Status passthroughRemuxSingleSource(
    int srcFd,
    int64_t srcOffset,
    int64_t srcLength,
    int64_t srcStartUs,
    int64_t srcEndUs,
    bool keepSourceAudio,
    const std::string& outputMp4Path,
    const std::function<bool()>& isCancelled,
    const std::function<void(float)>& onProgress,
    std::string& errorOut) {
    if (srcFd < 0 || outputMp4Path.empty() || srcEndUs <= srcStartUs) {
        errorOut = "Invalid passthrough remux arguments";
        return Status::InvalidPlan;
    }
    if (srcLength <= 0) {
        const int64_t sz = fileSizeFromFd(srcFd);
        if (sz <= 0) {
            errorOut = "Unable to stat source video";
            return Status::IoError;
        }
        srcLength = std::max<int64_t>(0, sz - srcOffset);
    }

    ExtractorGuard extractor{AMediaExtractor_new()};
    if (!extractor.ptr) {
        errorOut = "AMediaExtractor_new failed";
        return Status::CodecError;
    }
    if (AMediaExtractor_setDataSourceFd(extractor.ptr, srcFd, srcOffset, srcLength) != AMEDIA_OK) {
        errorOut = "AMediaExtractor_setDataSourceFd failed";
        return Status::IoError;
    }

    int32_t videoTrack = -1;
    int32_t audioTrack = -1;
    FormatGuard videoFmt{};
    FormatGuard audioFmt{};
    int32_t rotationDeg = 0;

    const size_t trackCount = AMediaExtractor_getTrackCount(extractor.ptr);
    for (size_t i = 0; i < trackCount; ++i) {
        FormatGuard fmt{AMediaExtractor_getTrackFormat(extractor.ptr, i)};
        if (!fmt.ptr) continue;
        const char* mime = nullptr;
        if (!AMediaFormat_getString(fmt.ptr, AMEDIAFORMAT_KEY_MIME, &mime) || !mime) continue;
        if (videoTrack < 0 && std::strncmp(mime, "video/", 6) == 0) {
            videoTrack = static_cast<int32_t>(i);
            AMediaFormat_getInt32(fmt.ptr, "rotation-degrees", &rotationDeg);
            videoFmt.ptr = fmt.ptr;
            fmt.ptr = nullptr;
        } else if (keepSourceAudio && audioTrack < 0 && std::strncmp(mime, "audio/", 6) == 0) {
            audioTrack = static_cast<int32_t>(i);
            audioFmt.ptr = fmt.ptr;
            fmt.ptr = nullptr;
        }
    }
    if (videoTrack < 0 || !videoFmt.ptr) {
        errorOut = "Source has no video track";
        return Status::Unsupported;
    }

    const std::string tmpPath = outputMp4Path + ".tmp";
    std::remove(tmpPath.c_str());
    const int outFd = open(tmpPath.c_str(), O_RDWR | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
    if (outFd < 0) {
        errorOut = "Failed to open temporary output mp4";
        return Status::IoError;
    }

    MuxerGuard muxer{AMediaMuxer_new(outFd, AMEDIAMUXER_OUTPUT_FORMAT_MPEG_4)};
    close(outFd);
    if (!muxer.ptr) {
        std::remove(tmpPath.c_str());
        errorOut = "AMediaMuxer_new failed";
        return Status::CodecError;
    }

    if (rotationDeg != 0) {
        AMediaMuxer_setOrientationHint(muxer.ptr, rotationDeg);
    }

    const ssize_t muxVideoTrack = AMediaMuxer_addTrack(muxer.ptr, videoFmt.ptr);
    if (muxVideoTrack < 0) {
        std::remove(tmpPath.c_str());
        errorOut = "AMediaMuxer_addTrack(video) failed";
        return Status::CodecError;
    }
    ssize_t muxAudioTrack = -1;
    if (audioTrack >= 0 && audioFmt.ptr) {
        muxAudioTrack = AMediaMuxer_addTrack(muxer.ptr, audioFmt.ptr);
    }

    AMediaExtractor_selectTrack(extractor.ptr, static_cast<size_t>(videoTrack));
    if (audioTrack >= 0 && muxAudioTrack >= 0) {
        AMediaExtractor_selectTrack(extractor.ptr, static_cast<size_t>(audioTrack));
    }

    AMediaExtractor_seekTo(extractor.ptr, srcStartUs, AMEDIAEXTRACTOR_SEEK_PREVIOUS_SYNC);

    if (AMediaMuxer_start(muxer.ptr) != AMEDIA_OK) {
        std::remove(tmpPath.c_str());
        errorOut = "AMediaMuxer_start failed";
        return Status::CodecError;
    }

    const int64_t rangeUs = std::max<int64_t>(1, srcEndUs - srcStartUs);
    int64_t basePtsUs = -1;
    std::vector<uint8_t> buffer(1024 * 1024);

    while (true) {
        if (isCancelled && isCancelled()) {
            AMediaMuxer_stop(muxer.ptr);
            std::remove(tmpPath.c_str());
            errorOut = "Cancelled";
            return Status::Cancelled;
        }
        const int trackIdx = AMediaExtractor_getSampleTrackIndex(extractor.ptr);
        if (trackIdx < 0) break;
        const int64_t sampleTime = AMediaExtractor_getSampleTime(extractor.ptr);
        if (sampleTime < 0) break;
        if (sampleTime > srcEndUs) {
            if (trackIdx == videoTrack) break;
            if (!AMediaExtractor_advance(extractor.ptr)) break;
            continue;
        }
        if (basePtsUs < 0) basePtsUs = sampleTime;

        const ssize_t sampleSize = AMediaExtractor_readSampleData(extractor.ptr, buffer.data(), buffer.size());
        if (sampleSize < 0) break;

        AMediaCodecBufferInfo info{};
        info.offset = 0;
        info.size = static_cast<int32_t>(sampleSize);
        info.presentationTimeUs = std::max<int64_t>(0, sampleTime - basePtsUs);
        const uint32_t exFlags = AMediaExtractor_getSampleFlags(extractor.ptr);
        info.flags = (exFlags & AMEDIAEXTRACTOR_SAMPLE_FLAG_SYNC) ? AMEDIACODEC_BUFFER_FLAG_KEY_FRAME : 0;

        const size_t dstTrack = (trackIdx == videoTrack)
            ? static_cast<size_t>(muxVideoTrack)
            : static_cast<size_t>(muxAudioTrack);
        if (AMediaMuxer_writeSampleData(muxer.ptr, dstTrack, buffer.data(), &info) != AMEDIA_OK) {
            AMediaMuxer_stop(muxer.ptr);
            std::remove(tmpPath.c_str());
            errorOut = "AMediaMuxer_writeSampleData failed";
            return Status::IoError;
        }

        if (onProgress && trackIdx == videoTrack) {
            const float frac = static_cast<float>(std::clamp(
                static_cast<double>(sampleTime - srcStartUs) / static_cast<double>(rangeUs), 0.0, 1.0));
            onProgress(frac);
        }

        if (!AMediaExtractor_advance(extractor.ptr)) break;
    }

    AMediaMuxer_stop(muxer.ptr);
    if (!atomicRenameFile(tmpPath, outputMp4Path)) {
        std::remove(tmpPath.c_str());
        errorOut = "Failed to finalize output mp4";
        return Status::IoError;
    }
    return Status::Ok;
}

}  // namespace nexo::edit
