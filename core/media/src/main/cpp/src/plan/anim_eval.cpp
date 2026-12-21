#include "plan/anim_eval.h"

#include <algorithm>
#include <cmath>

namespace nexo::edit {
namespace {

constexpr double kPi = 3.14159265358979323846;

double clamp01(double v) {
    if (v < 0.0) return 0.0;
    if (v > 1.0) return 1.0;
    return v;
}

float clampf(float v, float lo, float hi) {
    return std::max(lo, std::min(hi, v));
}

double smoothstep(double t) {
    const double u = clamp01(t);
    return u * u * (3.0 - 2.0 * u);
}

void applySinglePreset(const std::string& kind, double p, bool isOut, AnimTransform& out) {
    if (kind.empty() || kind == "NONE") return;
    const double e = evalEasing("EASE_OUT", p);
    const double t = isOut ? (1.0 - e) : e;  // 0->1 on in, 1->0 on out
    const double inv = 1.0 - t;

    if (kind == "FADE") {
        out.alpha *= static_cast<float>(clamp01(t));
    } else if (kind == "SLIDE_LEFT") {
        out.offsetX += static_cast<float>(inv * 0.35);
        out.alpha *= static_cast<float>(clamp01(t));
    } else if (kind == "SLIDE_RIGHT") {
        out.offsetX -= static_cast<float>(inv * 0.35);
        out.alpha *= static_cast<float>(clamp01(t));
    } else if (kind == "SLIDE_UP") {
        out.offsetY += static_cast<float>(inv * 0.25);
        out.alpha *= static_cast<float>(clamp01(t));
    } else if (kind == "SLIDE_DOWN") {
        out.offsetY -= static_cast<float>(inv * 0.25);
        out.alpha *= static_cast<float>(clamp01(t));
    } else if (kind == "ZOOM_IN") {
        const float s = static_cast<float>(0.65 + 0.35 * t);
        out.scaleX *= s;
        out.scaleY *= s;
        out.alpha *= static_cast<float>(clamp01(t));
    } else if (kind == "ZOOM_OUT") {
        const float s = static_cast<float>(1.35 - 0.35 * t);
        out.scaleX *= s;
        out.scaleY *= s;
        out.alpha *= static_cast<float>(clamp01(t));
    } else if (kind == "POP") {
        const double overshoot = (t < 1.0)
            ? (1.0 + 2.2 * std::pow(t - 1.0, 3.0) + 1.2 * std::pow(t - 1.0, 2.0))
            : 1.0;
        const float s = clampf(static_cast<float>(overshoot), 0.1f, 1.35f);
        out.scaleX *= s;
        out.scaleY *= s;
        out.alpha *= static_cast<float>(clamp01(t * 1.4));
    } else if (kind == "BOUNCE") {
        const double wave = std::sin(p * kPi * 3.0) * (1.0 - p) * 0.25;
        const float s = clampf(static_cast<float>(0.6 + 0.4 * t + (isOut ? -wave : wave)), 0.15f, 1.4f);
        out.scaleX *= s;
        out.scaleY *= s;
        out.alpha *= static_cast<float>(clamp01(t));
    } else if (kind == "TYPEWRITER") {
        out.visibleCharsFraction = static_cast<float>(clamp01(t));
    } else if (kind == "BLUR_IN") {
        const float s = static_cast<float>(1.08 - 0.08 * t);
        out.scaleX *= s;
        out.scaleY *= s;
        out.alpha *= static_cast<float>(clamp01(t));
    }
}

void applyLoopPreset(const std::string& kind, int64_t localUs, int64_t periodUs, AnimTransform& out) {
    if (kind.empty() || kind == "NONE" || periodUs <= 0) return;
    const double phase = std::fmod(static_cast<double>(localUs) / static_cast<double>(periodUs), 1.0);
    const double angle = phase * 2.0 * kPi;
    if (kind == "PULSE") {
        const float s = static_cast<float>(1.0 + 0.08 * std::sin(angle));
        out.scaleX *= s;
        out.scaleY *= s;
    } else if (kind == "SHAKE") {
        out.offsetX += static_cast<float>(0.015 * std::sin(angle * 4.0));
        out.rotationDeg += static_cast<float>(2.5 * std::sin(angle * 3.0));
    } else if (kind == "FLOAT") {
        out.offsetY += static_cast<float>(0.025 * std::sin(angle));
    } else if (kind == "POP") {
        const float s = static_cast<float>(1.0 + 0.06 * std::abs(std::sin(angle)));
        out.scaleX *= s;
        out.scaleY *= s;
    }
}

}  // namespace

double evalEasing(const std::string& kind, double t) {
    const double u = clamp01(t);
    if (kind == "EASE_IN") return u * u;
    if (kind == "EASE_OUT") return 1.0 - (1.0 - u) * (1.0 - u);
    if (kind == "EASE_IN_OUT") return smoothstep(u);
    if (kind == "HOLD") return (u >= 1.0) ? 1.0 : 0.0;
    if (kind == "BEZIER") return u * u * (3.0 - 2.0 * u);
    return u;
}

double evalKeyframes(const std::vector<KeyframeNative>& keyframes, int64_t tUs, double fallback) {
    if (keyframes.empty()) return fallback;
    if (keyframes.size() == 1) return keyframes.front().value;

    std::vector<const KeyframeNative*> sorted;
    sorted.reserve(keyframes.size());
    for (const auto& kf : keyframes) {
        sorted.push_back(&kf);
    }
    std::sort(sorted.begin(), sorted.end(), [](const KeyframeNative* a, const KeyframeNative* b) {
        return a->tUs < b->tUs;
    });

    if (tUs <= sorted.front()->tUs) return sorted.front()->value;
    if (tUs >= sorted.back()->tUs) return sorted.back()->value;

    for (size_t i = 0; i + 1 < sorted.size(); ++i) {
        const auto* a = sorted[i];
        const auto* b = sorted[i + 1];
        if (tUs >= a->tUs && tUs <= b->tUs) {
            const int64_t span = b->tUs - a->tUs;
            if (span <= 0) return b->value;
            const double rawT = static_cast<double>(tUs - a->tUs) / static_cast<double>(span);
            const double eased = evalEasing(a->easing, rawT);
            return a->value + (b->value - a->value) * eased;
        }
    }
    return sorted.back()->value;
}

AnimTransform evalItemAnimation(
    const AnimSpecNative& animIn,
    const AnimSpecNative& animOut,
    const AnimSpecNative& animLoop,
    int64_t localUs,
    int64_t durationUs
) {
    AnimTransform out;
    if (durationUs <= 0) return out;
    const int64_t clampedLocal = std::max<int64_t>(0, std::min(localUs, durationUs));

    if (animIn.isEnabled() && clampedLocal < animIn.durationUs) {
        const double p = clamp01(static_cast<double>(clampedLocal) / static_cast<double>(animIn.durationUs));
        applySinglePreset(animIn.kind, p, false, out);
    }
    if (animOut.isEnabled()) {
        const int64_t outStart = durationUs - animOut.durationUs;
        if (clampedLocal > outStart) {
            const double p = clamp01(static_cast<double>(clampedLocal - outStart) / static_cast<double>(animOut.durationUs));
            applySinglePreset(animOut.kind, p, true, out);
        }
    }
    if (animLoop.isEnabled()) {
        applyLoopPreset(animLoop.kind, clampedLocal, animLoop.durationUs, out);
    }
    return out;
}

ClipVisualTransform evalClipVisualTransform(
    const ClipSpec& clip,
    int64_t localUs,
    int64_t clipDurationUs
) {
    const int64_t safeDurUs = std::max<int64_t>(1, clipDurationUs);
    const int64_t clampedLocalUs = std::max<int64_t>(0, std::min(localUs, safeDurUs));
    const AnimTransform anim = evalItemAnimation(
        clip.animIn, clip.animOut, clip.animLoop, clampedLocalUs, safeDurUs);

    const double kfX = clampf(static_cast<float>(evalKeyframes(clip.keyframesX, clampedLocalUs, clip.posX)), -0.5f, 1.5f);
    const double kfY = clampf(static_cast<float>(evalKeyframes(clip.keyframesY, clampedLocalUs, clip.posY)), -0.5f, 1.5f);
    const double kfScale = clampf(static_cast<float>(evalKeyframes(clip.keyframesScale, clampedLocalUs, clip.scale)), 0.25f, 5.0f);
    const double kfRot = evalKeyframes(clip.keyframesRotation, clampedLocalUs, clip.transformRotationDeg);
    const double kfOpacity = clamp01(evalKeyframes(clip.keyframesOpacity, clampedLocalUs, clip.opacity));

    ClipVisualTransform out;
    out.posX = static_cast<float>(kfX) + anim.offsetX;
    out.posY = static_cast<float>(kfY) + anim.offsetY;
    out.scaleX = static_cast<float>(kfScale) * anim.scaleX;
    out.scaleY = static_cast<float>(kfScale) * anim.scaleY;
    out.rotationDeg = static_cast<float>(kfRot) + anim.rotationDeg;
    out.opacity = clampf(static_cast<float>(kfOpacity) * anim.alpha, 0.0f, 1.0f);
    return out;
}

std::vector<ActiveEffectSlot> collectActiveEffects(
    const EditPlanSpec& plan,
    const std::string& activeClipId,
    int64_t timelineUs
) {
    std::vector<ActiveEffectSlot> out;
    out.reserve(kMaxStackedEffects);
    for (const auto& eff : plan.effects) {
        if (!eff.enabled) continue;
        if (!eff.clipId.empty() && eff.clipId != activeClipId) continue;
        if (eff.effectId.empty()) continue;
        if (timelineUs < eff.timelineStartUs || timelineUs > eff.timelineEndUs) continue;
        const int64_t localUs = std::max<int64_t>(0, timelineUs - eff.timelineStartUs);
        const double rawIntensity = eff.intensityKeyframes.empty()
            ? eff.intensity
            : evalKeyframes(eff.intensityKeyframes, localUs, eff.intensity);
        const float evaluatedIntensity = clampf(static_cast<float>(rawIntensity), 0.0f, 1.0f);
        if (evaluatedIntensity <= 0.005f) continue;
        const float speed = clampf(static_cast<float>(eff.speed), 0.1f, 4.0f);
        ActiveEffectSlot slot;
        slot.effectId = eff.effectId;
        slot.intensity = evaluatedIntensity;
        slot.timeSec = static_cast<float>(static_cast<double>(localUs) / 1'000'000.0) * speed;
        out.push_back(std::move(slot));
        if (out.size() >= kMaxStackedEffects) break;
    }
    return out;
}

}  // namespace nexo::edit
