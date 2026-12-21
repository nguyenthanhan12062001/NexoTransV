#include "plan/lut_loader.h"

#include <algorithm>
#include <cctype>
#include <cmath>
#include <fstream>
#include <sstream>

namespace nexo::edit {
namespace {

uint8_t floatToByte(float v) {
    const float c = std::max(0.0f, std::min(1.0f, v));
    return static_cast<uint8_t>(std::lround(c * 255.0f));
}

std::string trimLine(const std::string& line) {
    size_t s = 0;
    while (s < line.size() && std::isspace(static_cast<unsigned char>(line[s]))) {
        ++s;
    }
    size_t e = line.size();
    while (e > s && std::isspace(static_cast<unsigned char>(line[e - 1]))) {
        --e;
    }
    return line.substr(s, e - s);
}

}  // namespace

bool parseCubeLutString(const std::string& content, Lut3DAtlas& out, std::string& errorOut) {
    out = Lut3DAtlas{};
    std::istringstream iss(content);
    std::string rawLine;
    int32_t lutSize = 0;
    std::vector<float> rgbValues;

    while (std::getline(iss, rawLine)) {
        std::string line = trimLine(rawLine);
        if (line.empty() || line[0] == '#') continue;

        if (line.rfind("TITLE", 0) == 0 || line.rfind("LUT_1D_SIZE", 0) == 0) {
            if (line.rfind("LUT_1D_SIZE", 0) == 0) {
                errorOut = "1D LUT not supported; expected LUT_3D_SIZE";
                return false;
            }
            continue;
        }
        if (line.rfind("LUT_3D_SIZE", 0) == 0) {
            std::istringstream ls(line.substr(11));
            if (!(ls >> lutSize) || lutSize < 2 || lutSize > 65) {
                errorOut = "Invalid LUT_3D_SIZE (expected 2..65)";
                return false;
            }
            rgbValues.reserve(static_cast<size_t>(lutSize) * static_cast<size_t>(lutSize) *
                              static_cast<size_t>(lutSize) * 3u);
            continue;
        }
        if (line.rfind("DOMAIN_MIN", 0) == 0) {
            std::istringstream ls(line.substr(10));
            ls >> out.domainMin[0] >> out.domainMin[1] >> out.domainMin[2];
            continue;
        }
        if (line.rfind("DOMAIN_MAX", 0) == 0) {
            std::istringstream ls(line.substr(10));
            ls >> out.domainMax[0] >> out.domainMax[1] >> out.domainMax[2];
            continue;
        }
        if (std::isdigit(static_cast<unsigned char>(line[0])) || line[0] == '-' || line[0] == '+' || line[0] == '.') {
            std::istringstream ls(line);
            float r = 0.0f;
            float g = 0.0f;
            float b = 0.0f;
            if ((ls >> r >> g >> b)) {
                rgbValues.push_back(r);
                rgbValues.push_back(g);
                rgbValues.push_back(b);
            }
        }
    }

    if (lutSize < 2) {
        errorOut = "Missing LUT_3D_SIZE in .cube file";
        return false;
    }
    const size_t expectedEntries = static_cast<size_t>(lutSize) * static_cast<size_t>(lutSize) *
                                   static_cast<size_t>(lutSize);
    if (rgbValues.size() < expectedEntries * 3u) {
        errorOut = "Truncated .cube LUT table data";
        return false;
    }

    out.size = lutSize;
    out.width = lutSize * lutSize;
    out.height = lutSize;
    out.rgba.assign(static_cast<size_t>(out.width) * static_cast<size_t>(out.height) * 4u, 255u);

    // .cube iterates R fastest, then G, then B.
    // Pack into 2D atlas: x = b * N + r, y = g (so each blue slice is an N x N tile side-by-side).
    for (int32_t b = 0; b < lutSize; ++b) {
        for (int32_t g = 0; g < lutSize; ++g) {
            for (int32_t r = 0; r < lutSize; ++r) {
                const size_t srcIdx =
                    ((static_cast<size_t>(b) * static_cast<size_t>(lutSize) + static_cast<size_t>(g)) *
                         static_cast<size_t>(lutSize) +
                     static_cast<size_t>(r)) *
                    3u;
                const int32_t x = b * lutSize + r;
                const int32_t y = g;
                const size_t dstIdx =
                    (static_cast<size_t>(y) * static_cast<size_t>(out.width) + static_cast<size_t>(x)) * 4u;
                out.rgba[dstIdx + 0] = floatToByte(rgbValues[srcIdx + 0]);
                out.rgba[dstIdx + 1] = floatToByte(rgbValues[srcIdx + 1]);
                out.rgba[dstIdx + 2] = floatToByte(rgbValues[srcIdx + 2]);
                out.rgba[dstIdx + 3] = 255u;
            }
        }
    }
    return true;
}

bool loadCubeLutFile(const std::string& path, Lut3DAtlas& out, std::string& errorOut) {
    if (path.empty()) {
        errorOut = "Empty LUT path";
        return false;
    }
    std::ifstream ifs(path, std::ios::binary);
    if (!ifs.is_open()) {
        errorOut = "Cannot open LUT file: " + path;
        return false;
    }
    std::ostringstream buffer;
    buffer << ifs.rdbuf();
    return parseCubeLutString(buffer.str(), out, errorOut);
}

bool isToneCurveChannelIdentity(const std::vector<float>& flatPoints) {
    if (flatPoints.size() < 4 || (flatPoints.size() % 2u) != 0u) return true;
    for (size_t i = 0; i + 1 < flatPoints.size(); i += 2) {
        if (std::fabs(flatPoints[i] - flatPoints[i + 1]) > 1e-3f) return false;
    }
    return true;
}

float evalToneCurveChannel(const std::vector<float>& flatPoints, float x) {
    const float cx = std::max(0.0f, std::min(1.0f, x));
    const size_t count = flatPoints.size() / 2u;
    if (count < 2u) return cx;
    std::vector<std::pair<float, float>> pts;
    pts.reserve(count);
    for (size_t i = 0; i < count; ++i) {
        const float px = std::max(0.0f, std::min(1.0f, flatPoints[i * 2u]));
        const float py = std::max(0.0f, std::min(1.0f, flatPoints[i * 2u + 1u]));
        pts.emplace_back(px, py);
    }
    std::sort(pts.begin(), pts.end(), [](const auto& a, const auto& b) {
        return a.first < b.first;
    });
    if (cx <= pts.front().first) return pts.front().second;
    if (cx >= pts.back().first) return pts.back().second;
    for (size_t i = 0; i + 1u < pts.size(); ++i) {
        if (cx <= pts[i + 1u].first) {
            const float span = pts[i + 1u].first - pts[i].first;
            if (span <= 1e-6f) return pts[i + 1u].second;
            const float t = std::max(0.0f, std::min(1.0f, (cx - pts[i].first) / span));
            return std::max(0.0f, std::min(1.0f, pts[i].second + (pts[i + 1u].second - pts[i].second) * t));
        }
    }
    return pts.back().second;
}

void buildToneCurveRgba(
    const std::vector<float>& lumaPoints,
    const std::vector<float>& redPoints,
    const std::vector<float>& greenPoints,
    const std::vector<float>& bluePoints,
    std::vector<uint8_t>& outRgba1024) {
    outRgba1024.resize(256u * 4u);
    for (int i = 0; i < 256; ++i) {
        const float x = static_cast<float>(i) / 255.0f;
        const float lumaY = evalToneCurveChannel(lumaPoints, x);
        const float r = evalToneCurveChannel(redPoints, lumaY);
        const float g = evalToneCurveChannel(greenPoints, lumaY);
        const float b = evalToneCurveChannel(bluePoints, lumaY);
        const size_t base = static_cast<size_t>(i) * 4u;
        outRgba1024[base + 0u] = floatToByte(r);
        outRgba1024[base + 1u] = floatToByte(g);
        outRgba1024[base + 2u] = floatToByte(b);
        outRgba1024[base + 3u] = 255u;
    }
}

}  // namespace nexo::edit
