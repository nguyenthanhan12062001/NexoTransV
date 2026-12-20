#ifndef NEXO_EDIT_EDIT_PLAN_H
#define NEXO_EDIT_EDIT_PLAN_H

#include <cstdint>
#include <string>
#include <vector>

#include "nexo_edit/status.h"

namespace nexo::edit {

struct NormalizedRect {
    double left = 0.0;
    double top = 0.0;
    double right = 1.0;
    double bottom = 1.0;

    bool isValid() const {
        return left >= 0.0 && top >= 0.0 && right <= 1.0 && bottom <= 1.0 &&
               right > left && bottom > top;
    }
};

struct SourceSpec {
    std::string id;
    std::string uriString;
    int32_t fd = -1;
    std::string mimeType = "video/mp4";
    int64_t durationUs = 0;
    bool isHdr = false;
};

struct FilterSpec {
    std::string preset = "NONE";
    double brightness = 0.0;
    double contrast = 1.0;
    double saturation = 1.0;

    bool isIdentity() const {
        return preset == "NONE" &&
               brightness > -0.005 && brightness < 0.005 &&
               contrast > 0.995 && contrast < 1.005 &&
               saturation > 0.995 && saturation < 1.005;
    }
};

struct TransitionSpec {
    std::string kind = "NONE";
    int64_t durationUs = 0;

    bool isEnabled() const {
        return kind != "NONE" && durationUs >= 100'000;
    }
};

struct ClipSpec {
    std::string id;
    std::string sourceId;
    int64_t srcStartUs = 0;
    int64_t srcEndUs = 0;
    double speed = 1.0;
    double volume = 1.0;
    bool muted = false;
    int64_t fadeInUs = 0;
    int64_t fadeOutUs = 0;
    int32_t rotationDeg = 0;
    bool flipH = false;
    bool flipV = false;
    bool hasCrop = false;
    NormalizedRect crop{};
    int64_t freezeAtSrcUs = -1;
    int64_t freezeHoldUs = 0;
    FilterSpec filter{};
    TransitionSpec transitionIn{};
};

struct OverlaySpec {
    std::string id;
    std::string kind = "TEXT";
    std::string content;
    std::string bitmapPath;
    int32_t bitmapWidth = 0;
    int32_t bitmapHeight = 0;
    int64_t timelineStartUs = 0;
    int64_t timelineEndUs = 0;
    double centerX = 0.5;
    double centerY = 0.85;
    double scale = 1.0;
    double rotationDeg = 0.0;
    double opacity = 1.0;
};

struct MusicTrackSpec {
    std::string id;
    std::string uriString;
    int32_t fd = -1;
    int64_t startUs = 0;
    int64_t durationUs = 0;
    double volume = 0.6;
    int64_t fadeInUs = 0;
    int64_t fadeOutUs = 0;
};

struct CanvasSpec {
    int32_t width = 1280;
    int32_t height = 720;
    std::string fit = "CONTAIN";
    uint32_t bgColorArgb = 0xFF000000u;
};

struct VideoOutputSpec {
    std::string outputMp4Path;
    int32_t fps = 30;
    int32_t bitrateBps = 6'000'000;
    std::string codec = "H264";
    std::string codecName;
    std::string mode = "AUTO";
    bool burnInSubtitles = false;
    std::string audioWavOverridePath;
};

struct EditPlanSpec {
    int32_t schemaVersion = 1;
    std::vector<SourceSpec> sources;
    CanvasSpec canvas{};
    int64_t expectedDurationUs = 0;
    std::vector<ClipSpec> clips;
    std::vector<OverlaySpec> overlays;
    std::vector<MusicTrackSpec> musicTracks;
    int32_t audioSampleRate = 48000;
    int32_t audioChannels = 2;
    std::string audioOutputWavPath;
    std::string dubWavPath;
    VideoOutputSpec video{};
};

struct ValidationResult {
    Status status = Status::Ok;
    std::string message;
};

// Validates structural and numeric invariants of an EditPlan before DSP/codec execution.
ValidationResult validatePlan(const EditPlanSpec& plan, int32_t targetFps = 30);

// Parses a serialized EditPlan JSON string into EditPlanSpec using a zero-dependency parser.
ValidationResult parseEditPlanJson(const std::string& json, EditPlanSpec& out);

// Validates a serialized EditPlan JSON string (parses and runs validatePlan).
ValidationResult validatePlanJson(const std::string& json);

}  // namespace nexo::edit

#endif  // NEXO_EDIT_EDIT_PLAN_H
