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
    double intensity = 1.0;
    double brightness = 0.0;
    double contrast = 1.0;
    double saturation = 1.0;

    bool isIdentity() const {
        return (preset == "NONE" || intensity <= 0.005) &&
               brightness > -0.005 && brightness < 0.005 &&
               contrast > 0.995 && contrast < 1.005 &&
               saturation > 0.995 && saturation < 1.005;
    }
};

struct MaskSpec {
    std::string shape = "NONE";
    double centerX = 0.5;
    double centerY = 0.5;
    double width = 0.6;
    double height = 0.6;
    double cornerRadius = 0.08;
    double rotationDeg = 0.0;
    double feather = 0.05;
    bool invert = false;

    bool isActive() const { return shape != "NONE"; }
};

struct ChromaKeySpecNative {
    bool enabled = false;
    uint32_t keyColorArgb = 0xFF00FF00u;
    double strength = 0.35;
    double shadow = 0.15;
    double edgeSpill = 0.2;
};

struct AnimSpecNative {
    std::string kind = "NONE";
    int64_t durationUs = 0;

    bool isEnabled() const { return !kind.empty() && kind != "NONE" && durationUs > 0; }
};

struct HslBandNative {
    double hueShift = 0.0;
    double saturation = 0.0;
    double lightness = 0.0;
};

struct ColorWheelNative {
    double r = 0.0;
    double g = 0.0;
    double b = 0.0;
    double luminance = 0.0;
};

struct ColorWheelsNative {
    ColorWheelNative shadows{};
    ColorWheelNative midtones{};
    ColorWheelNative highlights{};
};

struct ToneCurvesNative {
    std::vector<double> lumaPoints{0.0, 0.0, 0.5, 0.5, 1.0, 1.0};
    std::vector<double> redPoints{0.0, 0.0, 1.0, 1.0};
    std::vector<double> greenPoints{0.0, 0.0, 1.0, 1.0};
    std::vector<double> bluePoints{0.0, 0.0, 1.0, 1.0};
};

struct ColorAdjustmentsNative {
    double exposure = 0.0;
    double brightness = 0.0;
    double contrast = 0.0;
    double saturation = 0.0;
    double vibrance = 0.0;
    double highlights = 0.0;
    double shadows = 0.0;
    double whites = 0.0;
    double blacks = 0.0;
    double temperature = 0.0;
    double tint = 0.0;
    double vignette = 0.0;
    double fade = 0.0;
    double sharpen = 0.0;
    double grain = 0.0;
    std::vector<HslBandNative> hslBands;
    ColorWheelsNative wheels{};
    ToneCurvesNative curves{};
    std::string lutPath;
    int32_t lutSize = 0;
    double lutIntensity = 1.0;

    bool isIdentity() const {
        auto isNear = [](double a, double b) { return a > b - 0.005 && a < b + 0.005; };
        if (!isNear(exposure, 0.0) || !isNear(brightness, 0.0) || !isNear(contrast, 0.0) ||
            !isNear(saturation, 0.0) || !isNear(vibrance, 0.0) || !isNear(highlights, 0.0) ||
            !isNear(shadows, 0.0) || !isNear(whites, 0.0) || !isNear(blacks, 0.0) ||
            !isNear(temperature, 0.0) || !isNear(tint, 0.0) || !isNear(vignette, 0.0) ||
            !isNear(fade, 0.0) || !isNear(sharpen, 0.0) || !isNear(grain, 0.0)) {
            return false;
        }
        if (!lutPath.empty() && lutSize > 0 && lutIntensity > 0.005) return false;
        for (const auto& b : hslBands) {
            if (!isNear(b.hueShift, 0.0) || !isNear(b.saturation, 0.0) || !isNear(b.lightness, 0.0)) {
                return false;
            }
        }
        auto wheelZero = [&](const ColorWheelNative& w) {
            return isNear(w.r, 0.0) && isNear(w.g, 0.0) && isNear(w.b, 0.0) && isNear(w.luminance, 0.0);
        };
        if (!wheelZero(wheels.shadows) || !wheelZero(wheels.midtones) || !wheelZero(wheels.highlights)) {
            return false;
        }
        auto curveIdentity = [&](const std::vector<double>& pts) {
            for (size_t i = 0; i + 1 < pts.size(); i += 2) {
                if (!isNear(pts[i], pts[i + 1])) return false;
            }
            return true;
        };
        if (!curveIdentity(curves.lumaPoints) || !curveIdentity(curves.redPoints) ||
            !curveIdentity(curves.greenPoints) || !curveIdentity(curves.bluePoints)) {
            return false;
        }
        return true;
    }
};

struct SpeedCurveNative {
    std::string preset = "CUSTOM";
    bool smoothSlowMo = false;
    std::vector<double> bakedSpeeds;

    bool isActive() const { return bakedSpeeds.size() >= 2; }
};

struct KeyframeNative {
    int64_t tUs = 0;
    double value = 1.0;
    std::string easing = "LINEAR";
};

struct EffectSpec {
    std::string id;
    std::string effectId;
    std::string clipId;
    int64_t timelineStartUs = 0;
    int64_t timelineEndUs = 0;
    double intensity = 0.7;
    double speed = 1.0;
    bool enabled = true;
    std::vector<KeyframeNative> intensityKeyframes;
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
    SpeedCurveNative speedCurve{};
    bool reversed = false;
    bool smoothSlowMo = false;
    std::string blendMode = "NORMAL";
    double opacity = 1.0;
    MaskSpec mask{};
    ChromaKeySpecNative chromaKey{};
    ColorAdjustmentsNative adjustments{};
    std::vector<KeyframeNative> volumeKeyframes;
    AnimSpecNative animIn{};
    AnimSpecNative animOut{};
    AnimSpecNative animLoop{};
    double posX = 0.5;
    double posY = 0.5;
    double scale = 1.0;
    double transformRotationDeg = 0.0;
    std::vector<KeyframeNative> keyframesX;
    std::vector<KeyframeNative> keyframesY;
    std::vector<KeyframeNative> keyframesScale;
    std::vector<KeyframeNative> keyframesRotation;
    std::vector<KeyframeNative> keyframesOpacity;
};

struct OverlaySpec {
    std::string id;
    std::string kind = "TEXT";
    std::string content;
    std::string bitmapPath;
    int32_t bitmapWidth = 0;
    int32_t bitmapHeight = 0;
    std::string sourceId;
    int64_t srcStartUs = 0;
    int64_t srcEndUs = 0;
    double speed = 1.0;
    double volume = 1.0;
    bool muted = false;
    int32_t zIndex = 0;
    int64_t timelineStartUs = 0;
    int64_t timelineEndUs = 0;
    double centerX = 0.5;
    double centerY = 0.85;
    double scale = 1.0;
    double scaleY = 1.0;
    double rotationDeg = 0.0;
    double opacity = 1.0;
    std::string blendMode = "NORMAL";
    MaskSpec mask{};
    ChromaKeySpecNative chromaKey{};
    ColorAdjustmentsNative adjustments{};
    AnimSpecNative animIn{};
    AnimSpecNative animOut{};
    AnimSpecNative animLoop{};
    std::vector<KeyframeNative> keyframesX;
    std::vector<KeyframeNative> keyframesY;
    std::vector<KeyframeNative> keyframesScale;
    std::vector<KeyframeNative> keyframesRotation;
    std::vector<KeyframeNative> keyframesOpacity;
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
    std::vector<KeyframeNative> volumeKeyframes;
    std::string audioEffect = "NONE";
    int64_t trimOffsetUs = 0;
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
    std::string container = "MP4";
    int32_t maxHeight = 0;
    std::string mode = "AUTO";
    bool burnInSubtitles = false;
    std::string audioWavOverridePath;
};

struct EditPlanSpec {
    int32_t schemaVersion = 2;
    std::vector<SourceSpec> sources;
    CanvasSpec canvas{};
    int64_t expectedDurationUs = 0;
    std::vector<ClipSpec> clips;
    std::vector<OverlaySpec> overlays;
    std::vector<EffectSpec> effects;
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
