#include "nexo_edit/edit_plan.h"

#include <algorithm>
#include <cctype>
#include <cmath>
#include <cstdlib>
#include <limits>
#include <map>
#include <memory>
#include <string>
#include <variant>
#include <vector>

#include "plan/timeline_math.h"

namespace nexo::edit {

namespace {

struct JsonValue;
using JsonObject = std::map<std::string, std::shared_ptr<JsonValue>>;
using JsonArray = std::vector<std::shared_ptr<JsonValue>>;

struct JsonValue {
    enum class Type { Null, Bool, Number, String, Array, Object };
    Type type = Type::Null;
    bool boolVal = false;
    double numVal = 0.0;
    std::string strVal;
    JsonArray arrVal;
    JsonObject objVal;

    const JsonValue* get(const std::string& key) const {
        if (type != Type::Object) return nullptr;
        auto it = objVal.find(key);
        return (it != objVal.end()) ? it->second.get() : nullptr;
    }

    std::string asString(const std::string& def = "") const {
        return (type == Type::String) ? strVal : def;
    }

    double asDouble(double def = 0.0) const {
        return (type == Type::Number) ? numVal : def;
    }

    int64_t asInt64(int64_t def = 0) const {
        return (type == Type::Number) ? static_cast<int64_t>(std::llround(numVal)) : def;
    }

    int32_t asInt32(int32_t def = 0) const {
        if (type != Type::Number || !std::isfinite(numVal)) return def;
        const long long v = std::llround(numVal);
        if (v < std::numeric_limits<int32_t>::min()) return std::numeric_limits<int32_t>::min();
        if (v > std::numeric_limits<int32_t>::max()) return std::numeric_limits<int32_t>::max();
        return static_cast<int32_t>(v);
    }

    bool asBool(bool def = false) const {
        return (type == Type::Bool) ? boolVal : def;
    }
};

class MiniJsonParser {
public:
    explicit MiniJsonParser(const std::string& src) : src_(src) {}

    bool parse(std::shared_ptr<JsonValue>& out) {
        skipWs();
        if (!parseValue(out, 0)) return false;
        skipWs();
        return pos_ == src_.size();
    }

private:
    const std::string& src_;
    size_t pos_ = 0;

    void skipWs() {
        while (pos_ < src_.size() && std::isspace(static_cast<unsigned char>(src_[pos_]))) {
            ++pos_;
        }
    }

    bool parseValue(std::shared_ptr<JsonValue>& out, int depth) {
        if (depth > 32) return false;
        skipWs();
        if (pos_ >= src_.size()) return false;
        char c = src_[pos_];
        if (c == '{') return parseObject(out, depth + 1);
        if (c == '[') return parseArray(out, depth + 1);
        if (c == '"') {
            std::string s;
            if (!parseString(s)) return false;
            out = std::make_shared<JsonValue>();
            out->type = JsonValue::Type::String;
            out->strVal = std::move(s);
            return true;
        }
        if (c == 't' && src_.compare(pos_, 4, "true") == 0) {
            pos_ += 4;
            out = std::make_shared<JsonValue>();
            out->type = JsonValue::Type::Bool;
            out->boolVal = true;
            return true;
        }
        if (c == 'f' && src_.compare(pos_, 5, "false") == 0) {
            pos_ += 5;
            out = std::make_shared<JsonValue>();
            out->type = JsonValue::Type::Bool;
            out->boolVal = false;
            return true;
        }
        if (c == 'n' && src_.compare(pos_, 4, "null") == 0) {
            pos_ += 4;
            out = std::make_shared<JsonValue>();
            out->type = JsonValue::Type::Null;
            return true;
        }
        if (c == '-' || std::isdigit(static_cast<unsigned char>(c))) {
            return parseNumber(out);
        }
        return false;
    }

    bool parseString(std::string& out) {
        if (pos_ >= src_.size() || src_[pos_] != '"') return false;
        ++pos_;
        out.clear();
        while (pos_ < src_.size()) {
            char c = src_[pos_++];
            if (c == '"') return true;
            if (c == '\\') {
                if (pos_ >= src_.size()) return false;
                char esc = src_[pos_++];
                switch (esc) {
                    case '"': out.push_back('"'); break;
                    case '\\': out.push_back('\\'); break;
                    case '/': out.push_back('/'); break;
                    case 'b': out.push_back('\b'); break;
                    case 'f': out.push_back('\f'); break;
                    case 'n': out.push_back('\n'); break;
                    case 'r': out.push_back('\r'); break;
                    case 't': out.push_back('\t'); break;
                    case 'u': {
                        if (pos_ + 4 > src_.size()) return false;
                        unsigned int cp = 0;
                        for (int i = 0; i < 4; ++i) {
                            char h = src_[pos_++];
                            cp <<= 4;
                            if (h >= '0' && h <= '9') cp |= static_cast<unsigned int>(h - '0');
                            else if (h >= 'a' && h <= 'f') cp |= static_cast<unsigned int>(10 + h - 'a');
                            else if (h >= 'A' && h <= 'F') cp |= static_cast<unsigned int>(10 + h - 'A');
                            else return false;
                        }
                        // Decode UTF-16 surrogate pairs (e.g. emojis in stickers/text).
                        if (cp >= 0xD800u && cp <= 0xDBFFu && pos_ + 6 <= src_.size() &&
                            src_[pos_] == '\\' && src_[pos_ + 1] == 'u') {
                            unsigned int low = 0;
                            bool okLow = true;
                            for (int i = 0; i < 4; ++i) {
                                char h = src_[pos_ + 2 + static_cast<size_t>(i)];
                                low <<= 4;
                                if (h >= '0' && h <= '9') low |= static_cast<unsigned int>(h - '0');
                                else if (h >= 'a' && h <= 'f') low |= static_cast<unsigned int>(10 + h - 'a');
                                else if (h >= 'A' && h <= 'F') low |= static_cast<unsigned int>(10 + h - 'A');
                                else { okLow = false; break; }
                            }
                            if (okLow && low >= 0xDC00u && low <= 0xDFFFu) {
                                pos_ += 6;
                                cp = 0x10000u + (((cp - 0xD800u) << 10) | (low - 0xDC00u));
                            }
                        }
                        if (cp <= 0x7Fu) {
                            out.push_back(static_cast<char>(cp));
                        } else if (cp <= 0x7FFu) {
                            out.push_back(static_cast<char>(0xC0u | ((cp >> 6) & 0x1Fu)));
                            out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
                        } else if (cp <= 0xFFFFu) {
                            out.push_back(static_cast<char>(0xE0u | ((cp >> 12) & 0x0Fu)));
                            out.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
                            out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
                        } else {
                            out.push_back(static_cast<char>(0xF0u | ((cp >> 18) & 0x07u)));
                            out.push_back(static_cast<char>(0x80u | ((cp >> 12) & 0x3Fu)));
                            out.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
                            out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
                        }
                        break;
                    }
                    default: return false;
                }
            } else {
                out.push_back(c);
            }
        }
        return false;
    }

    bool parseNumber(std::shared_ptr<JsonValue>& out) {
        const char* start = src_.c_str() + pos_;
        char* end = nullptr;
        double val = std::strtod(start, &end);
        if (end == start || !std::isfinite(val)) return false;
        pos_ = static_cast<size_t>(end - src_.c_str());
        out = std::make_shared<JsonValue>();
        out->type = JsonValue::Type::Number;
        out->numVal = val;
        return true;
    }

    bool parseArray(std::shared_ptr<JsonValue>& out, int depth) {
        if (src_[pos_] != '[') return false;
        ++pos_;
        out = std::make_shared<JsonValue>();
        out->type = JsonValue::Type::Array;
        skipWs();
        if (pos_ < src_.size() && src_[pos_] == ']') {
            ++pos_;
            return true;
        }
        while (pos_ < src_.size()) {
            std::shared_ptr<JsonValue> elem;
            if (!parseValue(elem, depth)) return false;
            out->arrVal.push_back(std::move(elem));
            skipWs();
            if (pos_ >= src_.size()) return false;
            if (src_[pos_] == ']') {
                ++pos_;
                return true;
            }
            if (src_[pos_] != ',') return false;
            ++pos_;
        }
        return false;
    }

    bool parseObject(std::shared_ptr<JsonValue>& out, int depth) {
        if (src_[pos_] != '{') return false;
        ++pos_;
        out = std::make_shared<JsonValue>();
        out->type = JsonValue::Type::Object;
        skipWs();
        if (pos_ < src_.size() && src_[pos_] == '}') {
            ++pos_;
            return true;
        }
        while (pos_ < src_.size()) {
            skipWs();
            std::string key;
            if (!parseString(key)) return false;
            skipWs();
            if (pos_ >= src_.size() || src_[pos_] != ':') return false;
            ++pos_;
            std::shared_ptr<JsonValue> val;
            if (!parseValue(val, depth)) return false;
            out->objVal[std::move(key)] = std::move(val);
            skipWs();
            if (pos_ >= src_.size()) return false;
            if (src_[pos_] == '}') {
                ++pos_;
                return true;
            }
            if (src_[pos_] != ',') return false;
            ++pos_;
        }
        return false;
    }
};

void parseKeyframeArray(const JsonValue* arrVal, std::vector<KeyframeNative>& out) {
    if (!arrVal || arrVal->type != JsonValue::Type::Array) return;
    for (const auto& item : arrVal->arrVal) {
        if (!item || item->type != JsonValue::Type::Object) continue;
        KeyframeNative kf;
        if (auto* v = item->get("tUs")) kf.tUs = std::max<int64_t>(0, v->asInt64(0));
        if (auto* v = item->get("value")) kf.value = v->asDouble(1.0);
        if (auto* v = item->get("easing")) kf.easing = v->asString("LINEAR");
        out.push_back(std::move(kf));
    }
    std::sort(out.begin(), out.end(), [](const KeyframeNative& a, const KeyframeNative& b) {
        return a.tUs < b.tUs;
    });
}

void parseAnimSpec(const JsonValue* obj, AnimSpecNative& out) {
    if (!obj || obj->type != JsonValue::Type::Object) return;
    if (auto* v = obj->get("kind")) out.kind = v->asString("NONE");
    if (auto* v = obj->get("durationUs")) out.durationUs = std::max<int64_t>(0, v->asInt64(0));
}

void parseMaskSpec(const JsonValue* m, MaskSpec& out) {
    if (!m || m->type != JsonValue::Type::Object) return;
    if (auto* v = m->get("shape")) out.shape = v->asString("NONE");
    if (auto* v = m->get("centerX")) out.centerX = v->asDouble(0.5);
    if (auto* v = m->get("centerY")) out.centerY = v->asDouble(0.5);
    if (auto* v = m->get("width")) out.width = v->asDouble(0.6);
    if (auto* v = m->get("height")) out.height = v->asDouble(0.6);
    if (auto* v = m->get("cornerRadius")) out.cornerRadius = v->asDouble(0.08);
    if (auto* v = m->get("rotationDeg")) out.rotationDeg = v->asDouble(0.0);
    if (auto* v = m->get("feather")) out.feather = v->asDouble(0.05);
    if (auto* v = m->get("invert")) out.invert = v->asBool(false);
}

void parseChromaKeySpec(const JsonValue* ck, ChromaKeySpecNative& out) {
    if (!ck || ck->type != JsonValue::Type::Object) return;
    if (auto* v = ck->get("enabled")) out.enabled = v->asBool(false);
    if (auto* v = ck->get("keyColorArgb")) {
        out.keyColorArgb = static_cast<uint32_t>(v->asInt64(0xFF00FF00LL) & 0xFFFFFFFFLL);
    }
    if (auto* v = ck->get("strength")) out.strength = v->asDouble(0.35);
    if (auto* v = ck->get("shadow")) out.shadow = v->asDouble(0.15);
    if (auto* v = ck->get("edgeSpill")) out.edgeSpill = v->asDouble(0.2);
}

void parseColorWheel(const JsonValue* w, ColorWheelNative& out) {
    if (!w || w->type != JsonValue::Type::Object) return;
    if (auto* v = w->get("r")) out.r = v->asDouble(0.0);
    if (auto* v = w->get("g")) out.g = v->asDouble(0.0);
    if (auto* v = w->get("b")) out.b = v->asDouble(0.0);
    if (auto* v = w->get("luminance")) out.luminance = v->asDouble(0.0);
}

void parseDoubleArray(const JsonValue* arr, std::vector<double>& out) {
    if (!arr || arr->type != JsonValue::Type::Array) return;
    out.clear();
    for (const auto& elem : arr->arrVal) {
        if (elem && elem->type == JsonValue::Type::Number) {
            out.push_back(elem->asDouble(0.0));
        }
    }
}

void parseAdjustmentsSpec(const JsonValue* adj, ColorAdjustmentsNative& out) {
    if (!adj || adj->type != JsonValue::Type::Object) return;
    if (auto* v = adj->get("exposure")) out.exposure = v->asDouble(0.0);
    if (auto* v = adj->get("brightness")) out.brightness = v->asDouble(0.0);
    if (auto* v = adj->get("contrast")) out.contrast = v->asDouble(0.0);
    if (auto* v = adj->get("saturation")) out.saturation = v->asDouble(0.0);
    if (auto* v = adj->get("vibrance")) out.vibrance = v->asDouble(0.0);
    if (auto* v = adj->get("highlights")) out.highlights = v->asDouble(0.0);
    if (auto* v = adj->get("shadows")) out.shadows = v->asDouble(0.0);
    if (auto* v = adj->get("whites")) out.whites = v->asDouble(0.0);
    if (auto* v = adj->get("blacks")) out.blacks = v->asDouble(0.0);
    if (auto* v = adj->get("temperature")) out.temperature = v->asDouble(0.0);
    if (auto* v = adj->get("tint")) out.tint = v->asDouble(0.0);
    if (auto* v = adj->get("vignette")) out.vignette = v->asDouble(0.0);
    if (auto* v = adj->get("fade")) out.fade = v->asDouble(0.0);
    if (auto* v = adj->get("sharpen")) out.sharpen = v->asDouble(0.0);
    if (auto* v = adj->get("grain")) out.grain = v->asDouble(0.0);
    if (auto* bands = adj->get("hslBands"); bands && bands->type == JsonValue::Type::Array) {
        out.hslBands.clear();
        for (const auto& item : bands->arrVal) {
            if (!item || item->type != JsonValue::Type::Object) continue;
            HslBandNative band;
            if (auto* v = item->get("hueShift")) band.hueShift = v->asDouble(0.0);
            if (auto* v = item->get("saturation")) band.saturation = v->asDouble(0.0);
            if (auto* v = item->get("lightness")) band.lightness = v->asDouble(0.0);
            out.hslBands.push_back(band);
        }
    }
    if (auto* wh = adj->get("wheels"); wh && wh->type == JsonValue::Type::Object) {
        parseColorWheel(wh->get("shadows"), out.wheels.shadows);
        parseColorWheel(wh->get("midtones"), out.wheels.midtones);
        parseColorWheel(wh->get("highlights"), out.wheels.highlights);
    }
    if (auto* cv = adj->get("curves"); cv && cv->type == JsonValue::Type::Object) {
        parseDoubleArray(cv->get("lumaPoints"), out.curves.lumaPoints);
        parseDoubleArray(cv->get("redPoints"), out.curves.redPoints);
        parseDoubleArray(cv->get("greenPoints"), out.curves.greenPoints);
        parseDoubleArray(cv->get("bluePoints"), out.curves.bluePoints);
    }
    if (auto* v = adj->get("lutPath")) out.lutPath = v->asString();
    if (auto* v = adj->get("lutSize")) out.lutSize = v->asInt32(0);
    if (auto* v = adj->get("lutIntensity")) out.lutIntensity = v->asDouble(1.0);
}

}  // namespace

ValidationResult validatePlan(const EditPlanSpec& plan, int32_t targetFps) {
    if (plan.schemaVersion < 1) {
        return {Status::InvalidPlan, "Unsupported schemaVersion"};
    }
    if (plan.canvas.width <= 0 || plan.canvas.height <= 0) {
        return {Status::InvalidPlan, "Canvas dimensions must be positive"};
    }
    if ((plan.canvas.width % 2) != 0 || (plan.canvas.height % 2) != 0) {
        return {Status::InvalidPlan, "Canvas dimensions must be even for YUV encoders"};
    }
    if (plan.clips.empty()) {
        return {Status::InvalidPlan, "EditPlan must contain at least one clip"};
    }
    if (plan.audioSampleRate <= 0 || (plan.audioChannels != 1 && plan.audioChannels != 2)) {
        return {Status::InvalidPlan, "Unsupported audio format"};
    }

    for (const auto& clip : plan.clips) {
        if (clip.sourceId.empty()) {
            return {Status::InvalidPlan, "Clip sourceId must not be empty"};
        }
        if (clip.srcStartUs < 0 || clip.srcEndUs <= clip.srcStartUs) {
            return {Status::InvalidPlan, "Clip requires srcEndUs > srcStartUs >= 0"};
        }
        if (!std::isfinite(clip.speed) || clip.speed < kMinSpeed || clip.speed > kMaxSpeed) {
            return {Status::InvalidPlan, "Clip speed outside [0.1, 10.0]"};
        }
        if (clip.volume < 0.0 || !std::isfinite(clip.volume)) {
            return {Status::InvalidPlan, "Clip volume must be non-negative and finite"};
        }
        if (clip.fadeInUs < 0 || clip.fadeOutUs < 0) {
            return {Status::InvalidPlan, "Clip fades must be non-negative"};
        }
        if (clip.hasCrop && !clip.crop.isValid()) {
            return {Status::InvalidPlan, "Clip crop rect is invalid"};
        }
        if (clip.freezeHoldUs < 0) {
            return {Status::InvalidPlan, "Clip freezeHoldUs must be non-negative"};
        }
        if (clip.transitionIn.durationUs < 0) {
            return {Status::InvalidPlan, "Clip transition duration must be non-negative"};
        }
        for (const auto& kf : clip.volumeKeyframes) {
            if (kf.value < 0.0 || !std::isfinite(kf.value)) {
                return {Status::InvalidPlan, "Clip volumeKeyframe value must be non-negative and finite"};
            }
        }
    }

    for (const auto& ov : plan.overlays) {
        if (ov.timelineEndUs < ov.timelineStartUs) {
            return {Status::InvalidPlan, "Overlay end must be >= start"};
        }
        if (ov.opacity < 0.0 || ov.opacity > 1.0) {
            return {Status::InvalidPlan, "Overlay opacity outside [0, 1]"};
        }
    }

    for (const auto& mt : plan.musicTracks) {
        if (mt.startUs < 0 || mt.trimOffsetUs < 0) {
            return {Status::InvalidPlan, "MusicTrack startUs and trimOffsetUs must be non-negative"};
        }
    }

    const int64_t computedTotalUs = totalTimelineDurationUs(plan.clips);
    if (computedTotalUs <= 0) {
        return {Status::InvalidPlan, "Timeline duration must be positive"};
    }

    if (plan.expectedDurationUs > 0) {
        const int32_t fps = std::max(1, targetFps);
        const int64_t oneFrameUs = 1'000'000LL / fps;
        if (std::llabs(computedTotalUs - plan.expectedDurationUs) > oneFrameUs) {
            return {Status::InvalidPlan, "expectedDurationUs mismatch exceeds one frame"};
        }
    }

    return {Status::Ok, ""};
}

ValidationResult parseEditPlanJson(const std::string& json, EditPlanSpec& out) {
    out = EditPlanSpec{};
    if (json.empty()) {
        return {Status::InvalidPlan, "Empty plan JSON"};
    }
    MiniJsonParser parser(json);
    std::shared_ptr<JsonValue> root;
    if (!parser.parse(root) || !root || root->type != JsonValue::Type::Object) {
        return {Status::InvalidPlan, "Malformed plan JSON object"};
    }

    if (auto* v = root->get("schemaVersion")) out.schemaVersion = v->asInt32(1);
    if (auto* v = root->get("expectedDurationUs")) out.expectedDurationUs = v->asInt64(0);

    if (auto* canvas = root->get("canvas"); canvas && canvas->type == JsonValue::Type::Object) {
        if (auto* v = canvas->get("width")) out.canvas.width = v->asInt32(1280);
        if (auto* v = canvas->get("height")) out.canvas.height = v->asInt32(720);
        if (auto* v = canvas->get("fit")) out.canvas.fit = v->asString("CONTAIN");
        if (auto* v = canvas->get("bgColorArgb")) {
            out.canvas.bgColorArgb = static_cast<uint32_t>(v->asInt64(0xFF000000LL) & 0xFFFFFFFFLL);
        }
    }

    if (auto* sources = root->get("sources"); sources && sources->type == JsonValue::Type::Array) {
        for (const auto& s : sources->arrVal) {
            if (!s || s->type != JsonValue::Type::Object) continue;
            SourceSpec spec;
            if (auto* v = s->get("id")) spec.id = v->asString();
            if (auto* v = s->get("uriString")) spec.uriString = v->asString();
            if (auto* v = s->get("fd")) spec.fd = v->asInt32(-1);
            if (auto* v = s->get("mimeType")) spec.mimeType = v->asString("video/mp4");
            if (auto* v = s->get("durationUs")) spec.durationUs = v->asInt64(0);
            if (auto* v = s->get("isHdr")) spec.isHdr = v->asBool(false);
            out.sources.push_back(std::move(spec));
        }
    }

    if (auto* clips = root->get("clips"); clips && clips->type == JsonValue::Type::Array) {
        for (const auto& c : clips->arrVal) {
            if (!c || c->type != JsonValue::Type::Object) continue;
            ClipSpec spec;
            if (auto* v = c->get("id")) spec.id = v->asString();
            if (auto* v = c->get("sourceId")) spec.sourceId = v->asString();
            if (auto* v = c->get("srcStartUs")) spec.srcStartUs = v->asInt64(0);
            if (auto* v = c->get("srcEndUs")) spec.srcEndUs = v->asInt64(0);
            if (auto* v = c->get("speed")) spec.speed = v->asDouble(1.0);
            if (auto* v = c->get("volume")) spec.volume = v->asDouble(1.0);
            if (auto* v = c->get("muted")) spec.muted = v->asBool(false);
            if (auto* v = c->get("fadeInUs")) spec.fadeInUs = v->asInt64(0);
            if (auto* v = c->get("fadeOutUs")) spec.fadeOutUs = v->asInt64(0);
            if (auto* v = c->get("rotationDeg")) spec.rotationDeg = v->asInt32(0);
            if (auto* v = c->get("flipH")) spec.flipH = v->asBool(false);
            if (auto* v = c->get("flipV")) spec.flipV = v->asBool(false);
            if (auto* v = c->get("freezeAtSrcUs"); v && v->type == JsonValue::Type::Number) {
                spec.freezeAtSrcUs = v->asInt64(-1);
            }
            if (auto* v = c->get("freezeHoldUs")) spec.freezeHoldUs = v->asInt64(0);
            if (auto* crop = c->get("crop"); crop && crop->type == JsonValue::Type::Object) {
                spec.hasCrop = true;
                if (auto* v = crop->get("left")) spec.crop.left = v->asDouble(0.0);
                if (auto* v = crop->get("top")) spec.crop.top = v->asDouble(0.0);
                if (auto* v = crop->get("right")) spec.crop.right = v->asDouble(1.0);
                if (auto* v = crop->get("bottom")) spec.crop.bottom = v->asDouble(1.0);
            }
            if (auto* flt = c->get("filter"); flt && flt->type == JsonValue::Type::Object) {
                if (auto* v = flt->get("preset")) spec.filter.preset = v->asString("NONE");
                if (auto* v = flt->get("intensity")) spec.filter.intensity = v->asDouble(1.0);
                if (auto* v = flt->get("brightness")) spec.filter.brightness = v->asDouble(0.0);
                if (auto* v = flt->get("contrast")) spec.filter.contrast = v->asDouble(1.0);
                if (auto* v = flt->get("saturation")) spec.filter.saturation = v->asDouble(1.0);
            }
            if (auto* tr = c->get("transitionIn"); tr && tr->type == JsonValue::Type::Object) {
                if (auto* v = tr->get("kind")) spec.transitionIn.kind = v->asString("NONE");
                if (auto* v = tr->get("durationUs")) spec.transitionIn.durationUs = v->asInt64(0);
            }
            if (auto* v = c->get("reversed")) spec.reversed = v->asBool(false);
            if (auto* v = c->get("smoothSlowMo")) spec.smoothSlowMo = v->asBool(false);
            if (auto* v = c->get("blendMode")) spec.blendMode = v->asString("NORMAL");
            if (auto* v = c->get("opacity")) spec.opacity = v->asDouble(1.0);
            if (auto* sc = c->get("speedCurve"); sc && sc->type == JsonValue::Type::Object) {
                if (auto* v = sc->get("preset")) spec.speedCurve.preset = v->asString("CUSTOM");
                if (auto* v = sc->get("smoothSlowMo")) spec.speedCurve.smoothSlowMo = v->asBool(false);
                if (auto* arr = sc->get("bakedSpeeds"); arr && arr->type == JsonValue::Type::Array) {
                    for (const auto& s : arr->arrVal) {
                        if (s && s->type == JsonValue::Type::Number) {
                            spec.speedCurve.bakedSpeeds.push_back(std::clamp(s->asDouble(1.0), 0.1, 10.0));
                        }
                    }
                }
            }
            parseMaskSpec(c->get("mask"), spec.mask);
            parseChromaKeySpec(c->get("chromaKey"), spec.chromaKey);
            parseAdjustmentsSpec(c->get("adjustments"), spec.adjustments);
            parseAnimSpec(c->get("animIn"), spec.animIn);
            parseAnimSpec(c->get("animOut"), spec.animOut);
            parseAnimSpec(c->get("animLoop"), spec.animLoop);
            parseKeyframeArray(c->get("volumeKeyframes"), spec.volumeKeyframes);
            if (auto* v = c->get("posX")) spec.posX = v->asDouble(0.5);
            if (auto* v = c->get("posY")) spec.posY = v->asDouble(0.5);
            if (auto* v = c->get("scale")) spec.scale = v->asDouble(1.0);
            if (auto* v = c->get("transformRotationDeg")) spec.transformRotationDeg = v->asDouble(0.0);
            parseKeyframeArray(c->get("keyframesX"), spec.keyframesX);
            parseKeyframeArray(c->get("keyframesY"), spec.keyframesY);
            parseKeyframeArray(c->get("keyframesScale"), spec.keyframesScale);
            parseKeyframeArray(c->get("keyframesRotation"), spec.keyframesRotation);
            parseKeyframeArray(c->get("keyframesOpacity"), spec.keyframesOpacity);
            out.clips.push_back(std::move(spec));
        }
    } else {
        return {Status::InvalidPlan, "Plan JSON missing clips array"};
    }

    if (auto* overlays = root->get("overlays"); overlays && overlays->type == JsonValue::Type::Array) {
        for (const auto& ov : overlays->arrVal) {
            if (!ov || ov->type != JsonValue::Type::Object) continue;
            OverlaySpec spec;
            if (auto* v = ov->get("id")) spec.id = v->asString();
            if (auto* v = ov->get("kind")) spec.kind = v->asString("TEXT");
            if (auto* v = ov->get("content")) spec.content = v->asString();
            if (auto* v = ov->get("bitmapPath")) spec.bitmapPath = v->asString();
            if (auto* v = ov->get("bitmapWidth")) spec.bitmapWidth = v->asInt32(0);
            if (auto* v = ov->get("bitmapHeight")) spec.bitmapHeight = v->asInt32(0);
            if (auto* v = ov->get("sourceId")) spec.sourceId = v->asString();
            if (auto* v = ov->get("srcStartUs")) spec.srcStartUs = v->asInt64(0);
            if (auto* v = ov->get("srcEndUs")) spec.srcEndUs = v->asInt64(0);
            if (auto* v = ov->get("speed")) spec.speed = std::clamp(v->asDouble(1.0), 0.1, 10.0);
            if (auto* v = ov->get("volume")) spec.volume = std::clamp(v->asDouble(1.0), 0.0, 2.0);
            if (auto* v = ov->get("muted")) spec.muted = v->asBool(false);
            if (auto* v = ov->get("zIndex")) spec.zIndex = v->asInt32(0);
            if (auto* v = ov->get("timelineStartUs")) spec.timelineStartUs = v->asInt64(0);
            if (auto* v = ov->get("timelineEndUs")) spec.timelineEndUs = v->asInt64(0);
            if (auto* v = ov->get("centerX")) spec.centerX = v->asDouble(0.5);
            if (auto* v = ov->get("centerY")) spec.centerY = v->asDouble(0.85);
            if (auto* v = ov->get("scale")) spec.scale = v->asDouble(1.0);
            if (auto* v = ov->get("scaleY")) spec.scaleY = v->asDouble(spec.scale);
            else spec.scaleY = spec.scale;
            if (auto* v = ov->get("rotationDeg")) spec.rotationDeg = v->asDouble(0.0);
            if (auto* v = ov->get("opacity")) spec.opacity = v->asDouble(1.0);
            if (auto* v = ov->get("blendMode")) spec.blendMode = v->asString("NORMAL");
            parseMaskSpec(ov->get("mask"), spec.mask);
            parseChromaKeySpec(ov->get("chromaKey"), spec.chromaKey);
            parseAdjustmentsSpec(ov->get("adjustments"), spec.adjustments);
            parseAnimSpec(ov->get("animIn"), spec.animIn);
            parseAnimSpec(ov->get("animOut"), spec.animOut);
            parseAnimSpec(ov->get("animLoop"), spec.animLoop);
            parseKeyframeArray(ov->get("keyframesX"), spec.keyframesX);
            parseKeyframeArray(ov->get("keyframesY"), spec.keyframesY);
            parseKeyframeArray(ov->get("keyframesScale"), spec.keyframesScale);
            parseKeyframeArray(ov->get("keyframesRotation"), spec.keyframesRotation);
            parseKeyframeArray(ov->get("keyframesOpacity"), spec.keyframesOpacity);
            out.overlays.push_back(std::move(spec));
        }
    }

    if (auto* effects = root->get("effects"); effects && effects->type == JsonValue::Type::Array) {
        for (const auto& ef : effects->arrVal) {
            if (!ef || ef->type != JsonValue::Type::Object) continue;
            EffectSpec spec;
            if (auto* v = ef->get("id")) spec.id = v->asString();
            if (auto* v = ef->get("effectId")) spec.effectId = v->asString();
            if (auto* v = ef->get("clipId"); v && v->type == JsonValue::Type::String) {
                spec.clipId = v->asString();
            }
            if (auto* v = ef->get("timelineStartUs")) spec.timelineStartUs = v->asInt64(0);
            if (auto* v = ef->get("timelineEndUs")) spec.timelineEndUs = v->asInt64(0);
            if (auto* v = ef->get("intensity")) spec.intensity = v->asDouble(0.7);
            if (auto* v = ef->get("speed")) spec.speed = v->asDouble(1.0);
            if (auto* v = ef->get("enabled")) spec.enabled = v->asBool(true);
            parseKeyframeArray(ef->get("intensityKeyframes"), spec.intensityKeyframes);
            out.effects.push_back(std::move(spec));
        }
    }

    if (auto* music = root->get("musicTracks"); music && music->type == JsonValue::Type::Array) {
        for (const auto& m : music->arrVal) {
            if (!m || m->type != JsonValue::Type::Object) continue;
            MusicTrackSpec spec;
            if (auto* v = m->get("id")) spec.id = v->asString();
            if (auto* v = m->get("uriString")) spec.uriString = v->asString();
            if (auto* v = m->get("fd")) spec.fd = v->asInt32(-1);
            if (auto* v = m->get("startUs")) spec.startUs = v->asInt64(0);
            if (auto* v = m->get("durationUs")) spec.durationUs = v->asInt64(0);
            if (auto* v = m->get("volume")) spec.volume = v->asDouble(0.6);
            if (auto* v = m->get("fadeInUs")) spec.fadeInUs = v->asInt64(0);
            if (auto* v = m->get("fadeOutUs")) spec.fadeOutUs = v->asInt64(0);
            if (auto* v = m->get("audioEffect")) spec.audioEffect = v->asString("NONE");
            if (auto* v = m->get("trimOffsetUs")) spec.trimOffsetUs = std::max<int64_t>(0, v->asInt64(0));
            parseKeyframeArray(m->get("volumeKeyframes"), spec.volumeKeyframes);
            out.musicTracks.push_back(std::move(spec));
        }
    }

    if (auto* audio = root->get("audio"); audio && audio->type == JsonValue::Type::Object) {
        if (auto* v = audio->get("sampleRate")) out.audioSampleRate = v->asInt32(48000);
        if (auto* v = audio->get("channels")) out.audioChannels = v->asInt32(2);
        if (auto* v = audio->get("outputWavPath")) out.audioOutputWavPath = v->asString();
        if (auto* v = audio->get("dubWavPath")) out.dubWavPath = v->asString();
    }

    if (auto* video = root->get("video"); video && video->type == JsonValue::Type::Object) {
        if (auto* v = video->get("outputMp4Path")) out.video.outputMp4Path = v->asString();
        if (auto* v = video->get("fps")) out.video.fps = v->asInt32(30);
        if (auto* v = video->get("bitrateBps")) out.video.bitrateBps = v->asInt32(6'000'000);
        if (auto* v = video->get("codec")) out.video.codec = v->asString("H264");
        if (auto* v = video->get("codecName")) out.video.codecName = v->asString();
        if (auto* v = video->get("container")) out.video.container = v->asString("MP4");
        if (auto* v = video->get("maxHeight")) out.video.maxHeight = v->asInt32(0);
        if (auto* v = video->get("mode")) out.video.mode = v->asString("AUTO");
        if (auto* v = video->get("burnInSubtitles")) out.video.burnInSubtitles = v->asBool(false);
        if (auto* v = video->get("audioWavOverridePath")) out.video.audioWavOverridePath = v->asString();
    }

    return validatePlan(out, out.video.fps);
}

ValidationResult validatePlanJson(const std::string& json) {
    EditPlanSpec parsed;
    return parseEditPlanJson(json, parsed);
}

}  // namespace nexo::edit
