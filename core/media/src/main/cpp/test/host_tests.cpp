#include <algorithm>
#include <cassert>
#include <cmath>
#include <cstdio>
#include <string>
#include <vector>

#include "dsp/audio_fx.h"
#include "dsp/gain_fade.h"
#include "dsp/mixer.h"
#include "dsp/peaks.h"
#include "dsp/resampler.h"
#include "dsp/wav_io.h"
#include "dsp/wsola.h"
#include "nexo_edit/edit_plan.h"
#include "plan/anim_eval.h"
#include "plan/lut_loader.h"
#include "plan/timeline_math.h"

namespace {

void testTimelineMath() {
    nexo::edit::ClipSpec c1;
    c1.id = "c1";
    c1.sourceId = "main";
    c1.srcStartUs = 1'000'000;
    c1.srcEndUs = 5'000'000;
    c1.speed = 2.0;

    nexo::edit::ClipSpec c2;
    c2.id = "c2";
    c2.sourceId = "main";
    c2.srcStartUs = 0;
    c2.srcEndUs = 2'000'000;
    c2.speed = 0.5;

    assert(nexo::edit::clipTimelineDurationUs(c1) == 2'000'000);
    assert(nexo::edit::clipTimelineDurationUs(c2) == 4'000'000);

    std::vector<nexo::edit::ClipSpec> clips = {c1, c2};
    auto offsets = nexo::edit::clipStartOffsetsUs(clips);
    assert(offsets.size() == 2);
    assert(offsets[0] == 0);
    assert(offsets[1] == 2'000'000);
    assert(nexo::edit::totalTimelineDurationUs(clips) == 6'000'000);

    nexo::edit::ClipSpec freezeClip;
    freezeClip.id = "fz";
    freezeClip.sourceId = "main";
    freezeClip.srcStartUs = 1'000'000;
    freezeClip.srcEndUs = 5'000'000;
    freezeClip.freezeAtSrcUs = 1'000'000;
    freezeClip.freezeHoldUs = 3'000'000;
    assert(nexo::edit::clipTimelineDurationUs(freezeClip) == 3'000'000);

    nexo::edit::ClipSpec curveClip;
    curveClip.id = "sc";
    curveClip.sourceId = "main";
    curveClip.srcStartUs = 0;
    curveClip.srcEndUs = 4'000'000;
    curveClip.speedCurve.bakedSpeeds = {2.0, 2.0};
    assert(nexo::edit::clipTimelineDurationUs(curveClip) == 2'000'000);
    assert(nexo::edit::sourceOffsetUsToTimelineUs(curveClip, 2'000'000) == 1'000'000);
}

void testValidatePlan() {
    nexo::edit::EditPlanSpec plan;
    plan.canvas.width = 1280;
    plan.canvas.height = 720;

    nexo::edit::ClipSpec clip;
    clip.id = "c1";
    clip.sourceId = "main";
    clip.srcStartUs = 0;
    clip.srcEndUs = 2'000'000;
    clip.speed = 1.0;
    clip.filter.preset = "WARM";
    clip.transitionIn.kind = "CROSSFADE";
    clip.transitionIn.durationUs = 400'000;
    plan.clips.push_back(clip);
    plan.expectedDurationUs = 2'000'000;

    auto ok = nexo::edit::validatePlan(plan, 30);
    assert(ok.status == nexo::edit::Status::Ok);

    plan.canvas.width = 1279;  // odd width must fail
    auto odd = nexo::edit::validatePlan(plan, 30);
    assert(odd.status == nexo::edit::Status::InvalidPlan);

    plan.canvas.width = 1280;
    plan.expectedDurationUs = 2'500'000;  // > 1 frame mismatch
    auto mismatch = nexo::edit::validatePlan(plan, 30);
    assert(mismatch.status == nexo::edit::Status::InvalidPlan);
}

void testParseEditPlanJson() {
    const std::string json = R"({
        "schemaVersion": 1,
        "canvas": {"width": 720, "height": 1280, "fit": "CONTAIN", "bgColorArgb": 4278190080},
        "sources": [{"id": "main", "uriString": "content://x", "durationUs": 4000000}],
        "clips": [{
            "id": "c1", "sourceId": "main", "srcStartUs": 0, "srcEndUs": 4000000,
            "speed": 2.0, "volume": 1.0,
            "filter": {"preset": "CINEMA", "brightness": 0.1, "contrast": 1.1, "saturation": 0.9},
            "transitionIn": {"kind": "CROSSFADE", "durationUs": 500000}
        }],
        "overlays": [{"id": "t1", "kind": "TEXT", "content": "Xin chao", "timelineStartUs": 100000, "timelineEndUs": 1000000, "opacity": 0.9}],
        "expectedDurationUs": 2000000,
        "audio": {"sampleRate": 48000, "channels": 2},
        "video": {"fps": 30, "codec": "H264", "burnInSubtitles": true}
    })";
    nexo::edit::EditPlanSpec parsed;
    auto res = nexo::edit::parseEditPlanJson(json, parsed);
    assert(res.status == nexo::edit::Status::Ok);
    assert(parsed.canvas.width == 720 && parsed.canvas.height == 1280);
    assert(parsed.clips.size() == 1);
    assert(parsed.clips[0].filter.preset == "CINEMA");
    assert(parsed.clips[0].transitionIn.kind == "CROSSFADE");
    assert(parsed.overlays.size() == 1);
    assert(parsed.video.burnInSubtitles);

    const std::string jsonV2 = R"({
        "schemaVersion": 2,
        "canvas": {"width": 1080, "height": 1920, "fit": "COVER", "bgColorArgb": 4278190080},
        "clips": [{
            "id": "c1", "sourceId": "main", "srcStartUs": 0, "srcEndUs": 4000000,
            "speed": 1.0, "reversed": true, "blendMode": "SCREEN", "opacity": 0.9,
            "filter": {"preset": "TEAL_ORANGE", "intensity": 0.65},
            "speedCurve": {"preset": "HERO", "smoothSlowMo": true, "bakedSpeeds": [2.0, 2.0]},
            "mask": {"shape": "HEART", "feather": 0.1, "invert": false},
            "chromaKey": {"enabled": true, "strength": 0.4},
            "volumeKeyframes": [{"tUs": 0, "value": 0.2, "easing": "LINEAR"}, {"tUs": 1000000, "value": 1.0, "easing": "EASE_IN_OUT"}]
        }],
        "musicTracks": [{
            "id": "m1", "uriString": "file:///bgm.wav", "startUs": 0, "durationUs": 2000000, "volume": 0.8,
            "volumeKeyframes": [{"tUs": 0, "value": 1.0, "easing": "HOLD"}, {"tUs": 500000, "value": 0.25, "easing": "LINEAR"}]
        }],
        "effects": [{"id": "e1", "effectId": "glitch_rgb", "timelineStartUs": 0, "timelineEndUs": 1000000, "intensity": 0.8}],
        "expectedDurationUs": 2000000,
        "audio": {"sampleRate": 48000, "channels": 2},
        "video": {"fps": 24, "codec": "H264", "container": "MOV"}
    })";
    nexo::edit::EditPlanSpec v2;
    auto resV2 = nexo::edit::parseEditPlanJson(jsonV2, v2);
    assert(resV2.status == nexo::edit::Status::Ok);
    assert(v2.clips[0].reversed);
    assert(v2.clips[0].mask.shape == "HEART");
    assert(v2.clips[0].chromaKey.enabled);
    assert(v2.clips[0].volumeKeyframes.size() == 2);
    assert(v2.musicTracks.size() == 1 && v2.musicTracks[0].volumeKeyframes.size() == 2);
    assert(v2.video.fps == 24 && v2.video.container == "MOV");
    assert(v2.effects.size() == 1 && v2.effects[0].effectId == "glitch_rgb");
}

void testGainAndFades() {
    std::vector<float> buf(4800 * 2, 1.0f);  // 100 ms stereo at 48kHz
    nexo::edit::applyGainAndFades(buf, 2, 48000, 0.5f, false, 10'000, 10'000);
    assert(std::fabs(buf[0]) < 1e-4f);
    assert(std::fabs(buf[buf.size() / 2] - 0.5f) < 1e-3f);
    assert(std::fabs(buf.back()) < 1e-4f);

    std::vector<float> kfBuf(4800 * 2, 1.0f);  // 100 ms
    std::vector<nexo::edit::KeyframeNative> kfs = {
        {0, 0.2, "LINEAR"},
        {100'000, 1.0, "LINEAR"},
    };
    assert(std::fabs(nexo::edit::evalKeyframeEnvelope(1.0f, kfs, 50'000) - 0.6f) < 1e-3f);
    nexo::edit::applyGainKeyframesAndFades(kfBuf, 2, 48000, 1.0f, kfs, false, 0, 0);
    assert(std::fabs(kfBuf[0] - 0.2f) < 1e-3f);
    assert(std::fabs(kfBuf[2400 * 2] - 0.6f) < 1e-2f);

    nexo::edit::applyGainAndFades(buf, 2, 48000, 1.0f, true, 0, 0);
    assert(buf[buf.size() / 2] == 0.0f);
}

void testResamplerAndPeaks() {
    constexpr int32_t sr = 48000;
    std::vector<float> src(sr, 0.0f);  // 1 s mono
    for (int i = 0; i < sr; ++i) {
        src[static_cast<size_t>(i)] =
            std::sin(2.0f * 3.14159265f * 440.0f * static_cast<float>(i) / static_cast<float>(sr));
    }
    auto down = nexo::edit::resampleLinear(src, 1, 48000, 16000);
    assert(down.size() >= 15990 && down.size() <= 16010);

    auto peaks = nexo::edit::computePeaks(src, 1, 160);
    assert(peaks.size() == 160);
    assert(peaks[10] > 0.9f && peaks[10] <= 1.0f);
}

void testWsola() {
    constexpr int32_t sr = 16000;
    std::vector<float> src(sr, 0.0f);  // 1 s mono
    for (int i = 0; i < sr; ++i) {
        src[static_cast<size_t>(i)] =
            0.5f * std::sin(2.0f * 3.14159265f * 220.0f * static_cast<float>(i) /
                            static_cast<float>(sr));
    }
    auto fast = nexo::edit::timeStretchWsola(src, 1, sr, 2.0);
    assert(fast.size() >= 7900 && fast.size() <= 8100);

    auto slow = nexo::edit::timeStretchWsola(src, 1, sr, 0.5);
    assert(slow.size() >= 31900 && slow.size() <= 32100);
}

void testWavRoundTrip() {
    nexo::edit::WavData out;
    out.sampleRate = 16000;
    out.channels = 1;
    out.samples = {0.0f, 0.25f, -0.25f, 0.5f, -0.5f};

    const std::string path = "nexo_edit_host_test.wav";
    assert(nexo::edit::writeWav16(path, out));

    nexo::edit::WavData in;
    assert(nexo::edit::readWav16(path, in));
    assert(in.sampleRate == 16000);
    assert(in.channels == 1);
    assert(in.samples.size() == out.samples.size());
    for (size_t i = 0; i < out.samples.size(); ++i) {
        assert(std::fabs(in.samples[i] - out.samples[i]) < 1e-3f);
    }
    std::remove(path.c_str());
}

void testMixerParity() {
    constexpr int32_t sr = 16000;
    const std::string basePath = "nexo_mix_base.wav";
    const std::string dubPath = "nexo_mix_dub.wav";
    const std::string vocPath = "nexo_mix_voc.wav";
    const std::string outPath = "nexo_mix_out.wav";

    nexo::edit::WavData base{sr, 2, std::vector<float>(sr * 2, 0.4f)};  // 1s stereo DC 0.4
    nexo::edit::WavData dub{sr, 1, std::vector<float>(sr / 2, 0.2f)};   // 0.5s mono DC 0.2
    nexo::edit::WavData voc{sr, 1, std::vector<float>(sr, 0.1f)};       // 1s mono DC 0.1
    assert(nexo::edit::writeWav16(basePath, base));
    assert(nexo::edit::writeWav16(dubPath, dub));
    assert(nexo::edit::writeWav16(vocPath, voc));

    nexo::edit::MixOptions opts;
    opts.originalVolume = 0.5f;
    opts.autoDucking = true;
    opts.vocalsStemWavPath = vocPath;
    opts.vocalsStemVolume = 0.5f;
    opts.stereoOutput = true;

    std::string err;
    auto st = nexo::edit::mixDubbedTrackWav(
        basePath,
        {{dubPath, 200, 500, 1.0f}},
        opts,
        outPath,
        err);
    assert(st == nexo::edit::Status::Ok);

    nexo::edit::WavData mixed;
    assert(nexo::edit::readWav16(outPath, mixed));
    assert(mixed.channels == 2);
    assert(mixed.samples.size() == base.samples.size());
    // Outside dub (t = 50ms): 0.4*0.5 + 0.1*0.5 = 0.25
    assert(std::fabs(mixed.samples[800 * 2] - 0.25f) < 2e-3f);
    // Mid dub (t = 450ms): ducked orig 0.4*0.5*0.25 + voc 0.05 + dub 0.2 = 0.30
    assert(std::fabs(mixed.samples[7200 * 2] - 0.30f) < 2e-3f);

    std::remove(basePath.c_str());
    std::remove(dubPath.c_str());
    std::remove(vocPath.c_str());
    std::remove(outPath.c_str());
}

void testAnimEval() {
    assert(std::fabs(nexo::edit::evalEasing("LINEAR", 0.5) - 0.5) < 1e-6);
    assert(std::fabs(nexo::edit::evalEasing("EASE_IN_OUT", 0.0)) < 1e-6);
    assert(std::fabs(nexo::edit::evalEasing("EASE_IN_OUT", 1.0) - 1.0) < 1e-6);

    std::vector<nexo::edit::KeyframeNative> kfs = {
        {1'000'000, 1.0, "LINEAR"},
        {0, 0.0, "LINEAR"},
    };
    assert(std::fabs(nexo::edit::evalKeyframes(kfs, 500'000, 0.0) - 0.5) < 1e-5);
    assert(std::fabs(nexo::edit::evalKeyframes({}, 500'000, 0.75) - 0.75) < 1e-5);

    nexo::edit::AnimSpecNative animIn;
    animIn.preset = "FADE";
    animIn.durationUs = 400'000;
    nexo::edit::AnimSpecNative animOut;
    nexo::edit::AnimSpecNative animLoop;
    auto atStart = nexo::edit::evalItemAnimation(animIn, animOut, animLoop, 0, 2'000'000);
    auto atMid = nexo::edit::evalItemAnimation(animIn, animOut, animLoop, 1'000'000, 2'000'000);
    assert(atStart.alpha < 0.05f);
    assert(std::fabs(atMid.alpha - 1.0f) < 1e-4f);
}

void testLutLoader() {
    const std::string cube =
        "# Identity 2x2x2 LUT\n"
        "TITLE \"Test\"\n"
        "LUT_3D_SIZE 2\n"
        "0.0 0.0 0.0\n"
        "1.0 0.0 0.0\n"
        "0.0 1.0 0.0\n"
        "1.0 1.0 0.0\n"
        "0.0 0.0 1.0\n"
        "1.0 0.0 1.0\n"
        "0.0 1.0 1.0\n"
        "1.0 1.0 1.0\n";
    nexo::edit::Lut3DAtlas atlas;
    std::string err;
    assert(nexo::edit::parseCubeLutString(cube, atlas, err));
    assert(atlas.valid());
    assert(atlas.size == 2 && atlas.width == 4 && atlas.height == 2);
    assert(atlas.rgba[0] == 0 && atlas.rgba[1] == 0 && atlas.rgba[2] == 0);
    assert(atlas.rgba[atlas.rgba.size() - 4] == 255);
    assert(atlas.rgba[atlas.rgba.size() - 3] == 255);
    assert(atlas.rgba[atlas.rgba.size() - 2] == 255);

    nexo::edit::Lut3DAtlas bad;
    assert(!nexo::edit::parseCubeLutString("LUT_3D_SIZE 2\n0 0 0\n", bad, err));
}

void testAudioFx() {
    std::vector<float> buf = {-2.0f, -0.5f, 0.0f, 0.5f, 2.0f};
    nexo::edit::applySoftLimiter(buf, 0.98f, 0.80f);
    for (float s : buf) {
        assert(std::fabs(s) <= 0.9801f);
    }
    assert(std::fabs(buf[2]) < 1e-6f);

    std::vector<float> quiet(2000, 0.001f);
    nexo::edit::applyNoiseGate(quiet, 1, 48000.0, -40.0f, -20.0f, 1.0f, 10.0f);
    assert(std::fabs(quiet.back()) < 0.001f);

    nexo::edit::BiquadFilter lp;
    lp.configure(nexo::edit::BiquadMode::LowPass, 48000.0, 1000.0, 0.707, 0.0, 1);
    std::vector<float> tone(4800, 0.0f);
    for (size_t i = 0; i < tone.size(); ++i) {
        tone[i] = std::sin(2.0f * 3.14159265f * 10000.0f * static_cast<float>(i) / 48000.0f);
    }
    lp.processInPlace(tone, 1);
    float tailPeak = 0.0f;
    for (size_t i = 2400; i < tone.size(); ++i) {
        tailPeak = std::max(tailPeak, std::fabs(tone[i]));
    }
    assert(tailPeak < 0.1f);
}

void testUtf16SurrogateAndExpandedPlan() {
    const std::string json = R"({
        "schemaVersion": 2,
        "canvas": {"width": 1080, "height": 1920, "fit": "CONTAIN", "bgColorArgb": 4278190080},
        "clips": [{
            "id": "c1", "sourceId": "main", "srcStartUs": 0, "srcEndUs": 2000000,
            "animLoop": {"preset": "PULSE", "durationUs": 1000000, "easing": "EASE_IN_OUT"}
        }],
        "overlays": [{
            "id": "o1", "kind": "TEXT", "content": "Hi \uD83D\uDE00",
            "timelineStartUs": 0, "timelineEndUs": 1000000, "scaleY": 1.25
        }],
        "expectedDurationUs": 2000000,
        "audio": {"sampleRate": 48000, "channels": 2},
        "video": {"fps": 30, "codec": "H264"}
    })";
    nexo::edit::EditPlanSpec parsed;
    auto res = nexo::edit::parseEditPlanJson(json, parsed);
    assert(res.status == nexo::edit::Status::Ok);
    assert(parsed.clips.size() == 1 && parsed.clips[0].animLoop.preset == "PULSE");
    assert(parsed.overlays.size() == 1);
    // UTF-8 encoding of U+1F600 is F0 9F 98 80
    const std::string expected = std::string("Hi ") + "\xF0\x9F\x98\x80";
    assert(parsed.overlays[0].content == expected);
    assert(std::fabs(parsed.overlays[0].scaleY - 1.25) < 1e-4);
}

}  // namespace

int main() {
    testTimelineMath();
    testValidatePlan();
    testParseEditPlanJson();
    testGainAndFades();
    testResamplerAndPeaks();
    testWsola();
    testWavRoundTrip();
    testMixerParity();
    testAnimEval();
    testLutLoader();
    testAudioFx();
    testUtf16SurrogateAndExpandedPlan();
    std::printf("nexo_edit_host_tests: ALL PASSED\n");
    return 0;
}
