#ifndef NEXO_EDIT_MEDIA_HELPERS_H
#define NEXO_EDIT_MEDIA_HELPERS_H

#include <cstdint>
#include <functional>
#include <string>
#include <vector>

#include "nexo_edit/status.h"

namespace nexo::edit {

struct MediaProbeResult {
    int32_t width = 0;
    int32_t height = 0;
    int64_t durationUs = 0;
    int32_t rotationDeg = 0;
    int32_t frameRate = 30;
    bool isHdr = false;
    bool hasVideo = false;
    bool hasAudio = false;
    int32_t audioSampleRate = 0;
    int32_t audioChannels = 0;
    int32_t videoTrackIndex = -1;
    int32_t audioTrackIndex = -1;
    std::string videoMime;
    std::string audioMime;
};

// Opens a local file path or returns a dup'd fd if sourceUri is "fd://<n>" or path.
// Returns fd >= 0 on success (caller owns and must close).
int openSourceFd(const std::string& pathOrUri, int32_t explicitFd, int64_t& outOffset, int64_t& outLength);

// Probes a media file descriptor using AMediaExtractor.
Status probeMediaFd(int fd, int64_t offset, int64_t length, MediaProbeResult& out, std::string& errorOut);

// Serializes MediaProbeResult to JSON matching MediaProbeInfo in Kotlin.
std::string probeResultToJson(const MediaProbeResult& info);

// Scans sync-sample (keyframe) timestamps (in microseconds) of the primary video track.
Status scanSyncSamplesFd(
    int fd,
    int64_t offset,
    int64_t length,
    std::vector<int64_t>& outTimestampsUs,
    std::string& errorOut);

// Passthrough remux of a single H.264/HEVC video range [srcStartUs, srcEndUs] with optional audio passthrough.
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
    std::string& errorOut);

// Atomically replaces dstPath with tmpPath (rename, falling back to remove+rename).
bool atomicRenameFile(const std::string& tmpPath, const std::string& dstPath);

}  // namespace nexo::edit

#endif  // NEXO_EDIT_MEDIA_HELPERS_H
