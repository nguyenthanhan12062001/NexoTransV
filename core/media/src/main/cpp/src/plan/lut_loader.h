#ifndef NEXO_EDIT_PLAN_LUT_LOADER_H
#define NEXO_EDIT_PLAN_LUT_LOADER_H

#include <cstdint>
#include <string>
#include <vector>

namespace nexo::edit {

// Packed 3D LUT stored as a 2D RGBA8 atlas of dimensions (size * size) x size
// for guaranteed compatibility across all OpenGL ES 3.0 devices.
struct Lut3DAtlas {
    int32_t size = 0;          // Cube edge length N (e.g. 17, 33, 64)
    int32_t width = 0;         // N * N
    int32_t height = 0;        // N
    float domainMin[3] = {0.0f, 0.0f, 0.0f};
    float domainMax[3] = {1.0f, 1.0f, 1.0f};
    std::vector<uint8_t> rgba; // Row-major size: width * height * 4

    bool valid() const {
        return size >= 2 && size <= 65 && width == size * size && height == size &&
               rgba.size() == static_cast<size_t>(width) * static_cast<size_t>(height) * 4u;
    }
};

// Parses an Adobe .cube 3D LUT from text content into a 2D RGBA8 atlas.
bool parseCubeLutString(const std::string& content, Lut3DAtlas& out, std::string& errorOut);

// Loads and parses an Adobe .cube 3D LUT from a local filesystem path.
bool loadCubeLutFile(const std::string& path, Lut3DAtlas& out, std::string& errorOut);

// Returns true when all 4 tone-curve channels represent identity (x -> x).
bool isToneCurveChannelIdentity(const std::vector<float>& flatPoints);

// Evaluates a piecewise-linear tone curve channel (flat [x0, y0, x1, y1, ...] in 0..1).
float evalToneCurveChannel(const std::vector<float>& flatPoints, float x);

// Bakes luma/R/G/B tone curves into a 256x1 RGBA8 lookup table (1024 bytes).
// Matches Kotlin `ToneCurveLut.buildRgbaBytes`.
void buildToneCurveRgba(
    const std::vector<float>& lumaPoints,
    const std::vector<float>& redPoints,
    const std::vector<float>& greenPoints,
    const std::vector<float>& bluePoints,
    std::vector<uint8_t>& outRgba1024);

}  // namespace nexo::edit

#endif  // NEXO_EDIT_PLAN_LUT_LOADER_H
