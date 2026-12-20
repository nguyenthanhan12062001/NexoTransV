#include "render/thumb_strip.h"

#include <media/NdkMediaCodec.h>
#include <media/NdkMediaExtractor.h>
#include <media/NdkMediaFormat.h>
#include <sys/stat.h>

#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <string>
#include <vector>

namespace nexo::edit {
namespace {

bool writeBmp24(const std::string& path, int32_t width, int32_t height, const std::vector<uint8_t>& rgb) {
    if (width <= 0 || height <= 0 || rgb.size() < static_cast<size_t>(width) * height * 3) return false;
    const int32_t rowStride = ((width * 3) + 3) & ~3;
    const uint32_t pixelBytes = static_cast<uint32_t>(rowStride) * static_cast<uint32_t>(height);
    const uint32_t fileSize = 54u + pixelBytes;

    uint8_t header[54] = {};
    header[0] = 'B'; header[1] = 'M';
    std::memcpy(header + 2, &fileSize, 4);
    const uint32_t offset = 54u;
    std::memcpy(header + 10, &offset, 4);
    const uint32_t dibSize = 40u;
    std::memcpy(header + 14, &dibSize, 4);
    std::memcpy(header + 18, &width, 4);
    std::memcpy(header + 22, &height, 4);
    const uint16_t planes = 1u;
    std::memcpy(header + 26, &planes, 2);
    const uint16_t bpp = 24u;
    std::memcpy(header + 28, &bpp, 2);
    std::memcpy(header + 34, &pixelBytes, 4);

    std::ofstream ofs(path, std::ios::binary | std::ios::trunc);
    if (!ofs) return false;
    ofs.write(reinterpret_cast<const char*>(header), sizeof(header));

    std::vector<uint8_t> row(static_cast<size_t>(rowStride), 0);
    // BMP rows are stored bottom-up in BGR order.
    for (int32_t y = height - 1; y >= 0; --y) {
        const size_t srcOff = static_cast<size_t>(y) * static_cast<size_t>(width) * 3;
        for (int32_t x = 0; x < width; ++x) {
            row[x * 3 + 0] = rgb[srcOff + x * 3 + 2];
            row[x * 3 + 1] = rgb[srcOff + x * 3 + 1];
            row[x * 3 + 2] = rgb[srcOff + x * 3 + 0];
        }
        ofs.write(reinterpret_cast<const char*>(row.data()), rowStride);
    }
    return ofs.good();
}

void yuv420ToScaledRgb(
    const uint8_t* data,
    size_t dataSize,
    int32_t srcW,
    int32_t srcH,
    int32_t stride,
    int32_t sliceH,
    int32_t colorFormat,
    int32_t dstW,
    int32_t dstH,
    std::vector<uint8_t>& outRgb) {
    outRgb.assign(static_cast<size_t>(dstW) * static_cast<size_t>(dstH) * 3, 0);
    if (stride < srcW) stride = srcW;
    if (sliceH < srcH) sliceH = srcH;
    const size_t yPlaneSize = static_cast<size_t>(stride) * static_cast<size_t>(sliceH);
    const bool semiPlanar = (colorFormat == 21 || colorFormat == 0x7FA30C04 || colorFormat == 0x7FA30C06);
    const size_t uvOffset = yPlaneSize;
    if (uvOffset >= dataSize) return;

    const int32_t uvStride = semiPlanar ? stride : (stride / 2);
    const size_t vPlaneOffset = yPlaneSize + static_cast<size_t>(uvStride) * static_cast<size_t>(sliceH / 2);

    for (int32_t dy = 0; dy < dstH; ++dy) {
        const int32_t sy = std::clamp((dy * srcH) / std::max(1, dstH), 0, srcH - 1);
        for (int32_t dx = 0; dx < dstW; ++dx) {
            const int32_t sx = std::clamp((dx * srcW) / std::max(1, dstW), 0, srcW - 1);
            const size_t yIdx = static_cast<size_t>(sy) * stride + sx;
            if (yIdx >= dataSize) continue;
            const int y = static_cast<int>(data[yIdx]);
            int u = 128, v = 128;
            if (semiPlanar) {
                const size_t uvIdx = uvOffset + static_cast<size_t>(sy / 2) * uvStride + (sx & ~1);
                if (uvIdx + 1 < dataSize) {
                    u = static_cast<int>(data[uvIdx]);
                    v = static_cast<int>(data[uvIdx + 1]);
                }
            } else {
                const size_t uIdx = uvOffset + static_cast<size_t>(sy / 2) * uvStride + (sx / 2);
                const size_t vIdx = vPlaneOffset + static_cast<size_t>(sy / 2) * uvStride + (sx / 2);
                if (uIdx < dataSize && vIdx < dataSize) {
                    u = static_cast<int>(data[uIdx]);
                    v = static_cast<int>(data[vIdx]);
                }
            }
            const int c = y - 16;
            const int d = u - 128;
            const int e = v - 128;
            const int r = std::clamp((298 * c + 409 * e + 128) >> 8, 0, 255);
            const int g = std::clamp((298 * c - 100 * d - 208 * e + 128) >> 8, 0, 255);
            const int b = std::clamp((298 * c + 516 * d + 128) >> 8, 0, 255);
            const size_t outIdx = (static_cast<size_t>(dy) * dstW + dx) * 3;
            outRgb[outIdx + 0] = static_cast<uint8_t>(r);
            outRgb[outIdx + 1] = static_cast<uint8_t>(g);
            outRgb[outIdx + 2] = static_cast<uint8_t>(b);
        }
    }
}

}  // namespace

Status extractThumbStripFd(
    int fd,
    int64_t offset,
    int64_t length,
    const std::string& sourceId,
    const std::vector<int64_t>& timesUs,
    int32_t maxWidthPx,
    const std::string& outDir,
    const std::function<bool()>& isCancelled,
    const std::function<void(float, const std::string&)>& onProgress,
    std::vector<std::string>& outPaths,
    std::string& errorOut) {
    outPaths.clear();
    if (fd < 0 || timesUs.empty() || outDir.empty()) {
        errorOut = "Invalid thumbnail strip arguments";
        return Status::InvalidPlan;
    }

    mkdir(outDir.c_str(), 0755);

    AMediaExtractor* extractor = AMediaExtractor_new();
    if (!extractor) {
        errorOut = "AMediaExtractor_new failed";
        return Status::CodecError;
    }
    if (AMediaExtractor_setDataSourceFd(extractor, fd, offset, length) != AMEDIA_OK) {
        AMediaExtractor_delete(extractor);
        errorOut = "AMediaExtractor_setDataSourceFd failed";
        return Status::IoError;
    }

    int32_t videoTrack = -1;
    AMediaFormat* vFmt = nullptr;
    const char* mime = nullptr;
    const size_t trackCount = AMediaExtractor_getTrackCount(extractor);
    for (size_t i = 0; i < trackCount; ++i) {
        AMediaFormat* tf = AMediaExtractor_getTrackFormat(extractor, i);
        if (!tf) continue;
        const char* m = nullptr;
        if (AMediaFormat_getString(tf, AMEDIAFORMAT_KEY_MIME, &m) && m && std::strncmp(m, "video/", 6) == 0) {
            videoTrack = static_cast<int32_t>(i);
            vFmt = tf;
            mime = m;
            break;
        }
        AMediaFormat_delete(tf);
    }
    if (videoTrack < 0 || !vFmt || !mime) {
        if (vFmt) AMediaFormat_delete(vFmt);
        AMediaExtractor_delete(extractor);
        errorOut = "No video track for thumbnail strip";
        return Status::Unsupported;
    }

    AMediaCodec* decoder = AMediaCodec_createDecoderByType(mime);
    if (!decoder ||
        AMediaCodec_configure(decoder, vFmt, nullptr, nullptr, 0) != AMEDIA_OK ||
        AMediaCodec_start(decoder) != AMEDIA_OK) {
        if (decoder) AMediaCodec_delete(decoder);
        AMediaFormat_delete(vFmt);
        AMediaExtractor_delete(extractor);
        errorOut = "Thumbnail decoder failed to start";
        return Status::CodecError;
    }

    AMediaExtractor_selectTrack(extractor, static_cast<size_t>(videoTrack));
    const int32_t clampW = std::clamp(maxWidthPx, 48, 320);

    int32_t srcW = 320, srcH = 180, stride = 320, sliceH = 180, colorFmt = 21;
    std::vector<uint8_t> rgb;

    for (size_t ti = 0; ti < timesUs.size(); ++ti) {
        if (isCancelled && isCancelled()) {
            AMediaCodec_stop(decoder);
            AMediaCodec_delete(decoder);
            AMediaFormat_delete(vFmt);
            AMediaExtractor_delete(extractor);
            errorOut = "Cancelled";
            return Status::Cancelled;
        }

        const int64_t targetUs = std::max<int64_t>(0, timesUs[ti]);
        AMediaExtractor_seekTo(extractor, targetUs, AMEDIAEXTRACTOR_SEEK_CLOSEST_SYNC);
        AMediaCodec_flush(decoder);

        bool gotFrame = false;
        bool inEos = false;
        for (int tries = 0; tries < 60 && !gotFrame; ++tries) {
            if (!inEos) {
                const ssize_t inIdx = AMediaCodec_dequeueInputBuffer(decoder, 10000);
                if (inIdx >= 0) {
                    size_t sz = 0;
                    uint8_t* buf = AMediaCodec_getInputBuffer(decoder, static_cast<size_t>(inIdx), &sz);
                    const ssize_t n = buf ? AMediaExtractor_readSampleData(extractor, buf, sz) : -1;
                    const int64_t pts = AMediaExtractor_getSampleTime(extractor);
                    if (n < 0) {
                        AMediaCodec_queueInputBuffer(decoder, static_cast<size_t>(inIdx), 0, 0, 0, AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM);
                        inEos = true;
                    } else {
                        AMediaCodec_queueInputBuffer(decoder, static_cast<size_t>(inIdx), 0, static_cast<size_t>(n), static_cast<uint64_t>(std::max<int64_t>(0, pts)), 0);
                        AMediaExtractor_advance(extractor);
                    }
                }
            }

            AMediaCodecBufferInfo info{};
            const ssize_t outIdx = AMediaCodec_dequeueOutputBuffer(decoder, &info, 10000);
            if (outIdx == AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED) {
                AMediaFormat* outFmt = AMediaCodec_getOutputFormat(decoder);
                if (outFmt) {
                    AMediaFormat_getInt32(outFmt, AMEDIAFORMAT_KEY_WIDTH, &srcW);
                    AMediaFormat_getInt32(outFmt, AMEDIAFORMAT_KEY_HEIGHT, &srcH);
                    AMediaFormat_getInt32(outFmt, AMEDIAFORMAT_KEY_STRIDE, &stride);
                    AMediaFormat_getInt32(outFmt, "slice-height", &sliceH);
                    AMediaFormat_getInt32(outFmt, AMEDIAFORMAT_KEY_COLOR_FORMAT, &colorFmt);
                    AMediaFormat_delete(outFmt);
                }
            } else if (outIdx >= 0) {
                size_t outSize = 0;
                uint8_t* outBuf = AMediaCodec_getOutputBuffer(decoder, static_cast<size_t>(outIdx), &outSize);
                if (outBuf && info.size > 0 && srcW > 0 && srcH > 0) {
                    const int32_t dstW = std::min(clampW, srcW);
                    const int32_t dstH = std::max(1, (dstW * srcH) / srcW);
                    yuv420ToScaledRgb(outBuf + info.offset, static_cast<size_t>(info.size), srcW, srcH, stride, sliceH, colorFmt, dstW, dstH, rgb);
                    const std::string outPath = outDir + "/" + sourceId + "_" + std::to_string(ti) + ".bmp";
                    if (writeBmp24(outPath, dstW, dstH, rgb)) {
                        outPaths.push_back(outPath);
                    }
                    gotFrame = true;
                }
                AMediaCodec_releaseOutputBuffer(decoder, static_cast<size_t>(outIdx), false);
            }
        }

        if (onProgress) {
            onProgress(static_cast<float>(ti + 1) / static_cast<float>(timesUs.size()), "thumbs");
        }
    }

    AMediaCodec_stop(decoder);
    AMediaCodec_delete(decoder);
    AMediaFormat_delete(vFmt);
    AMediaExtractor_delete(extractor);

    if (outPaths.empty()) {
        errorOut = "No thumbnails decoded";
        return Status::Unsupported;
    }
    return Status::Ok;
}

}  // namespace nexo::edit
