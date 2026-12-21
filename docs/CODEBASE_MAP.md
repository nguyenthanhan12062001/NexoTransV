# NexoTransV Codebase Map

> Updated for `v2.2.0` (`versionCode = 38`) / `beta-v2.2.0-beta.1` (`versionCode = 39`) to reflect Phases A–D completion, C++17 `libnexo_edit.so` v4 upgrades (`anim_eval`, `lut_loader`, `audio_fx`, 24 transitions, 20 VFX, 3D LUT atlas), `audioOverrideMuxer` 2-stage GL+dub muxing, `ProjectSchemaMigrator`, and static CMake fixes.

---

## 1. Tech Stack, Toolchain & Versioning
- **Application / Package / Root Project:** `NexoTransV` / `com.nexo.transvideo` (from `settings.gradle.kts`, `app/build.gradle.kts`).
- **Android Toolchain (`gradle/libs.versions.toml`):**
  - AGP `9.1.1`, Gradle `9.3.1`, Kotlin `2.4.21` (built-in AGP Kotlin for Android modules), KSP `2.3.14`
  - JVM `11`, `minSdk = 24`, `compileSdk = 37`, `targetSdk = 37`
  - Compose BOM `2026.06.01`, Navigation Compose `2.8.9`, Activity Compose `1.10.1`, Lifecycle `2.8.7`
  - Coroutines `1.10.2`, `kotlinx-serialization-json` `1.8.1`, DataStore Preferences `1.1.7`
  - OkHttp `4.10.0`, Apache `commons-compress` `1.27.1` (safe `.tar.bz2` extraction with Zip-Slip checks)
  - Media3 `1.11.1` (`media3-exoplayer`, `media3-transformer`, `media3-effect`, `media3-ui`, `media3-common`)
- **UI & Architecture:** Jetpack Compose + Material 3 (`NexoTransVTheme`: `ThemeMode.SYSTEM`, `LIGHT`, `DARK`, landscape immersive fullscreen with `displayCutout`), Navigation Compose (type-safe `@Serializable` routes), MVI (`StateFlow` + sealed events/effects), manual constructor DI via `AppContainer`, pure-Kotlin `:core:model` & `:core:common`.
- **Native Offline AI (`:core:speech`, built into `libnexo_tts.so` only when `-PnexoEnableNativeBuild=true`):**
  - C++17, CMake `3.22.1`, `ANDROID_STL=c++_shared`, 16 KB page-size alignment (`-Wl,-z,max-page-size=16384`).
  - `sherpa-onnx` `v1.12.10` (`NEXO_ENABLE_DIARIZATION=ON`, `NEXO_ENABLE_SOURCE_SEPARATION=OFF` pending `sherpa-onnx` v2.0.2+).
  - `onnxruntime` `v1.17.1` static lib (`arm64-v8a` / `x86_64`) for Direct-ORT Silero VAD, PaddleOCR PP-OCRv4, and VieNeu-TTS v3 Turbo / MOSS 48kHz codec decoder.
  - `llama.cpp` (rev `19cce6919992fdffd92e0ac152caaf1e2b8f254e`) with optional `GGML_VULKAN` (requires host `glslc`, Vulkan-Headers `v1.4.363`, SPIRV-Headers `vulkan-sdk-1.4.341.0`) and `GGML_CPU_KLEIDIAI` on `arm64-v8a`.
- **App Versioning (`/version.json`):**
  - `stable`: `2.2.0` (`versionCode = 38`, tag `v2.2.0`, draft)
  - `beta`: `2.2.0-beta.1` (`versionCode = 39`, `baseStableVersionCode = 38`, tag `beta-v2.2.0-beta.1`, draft)
- **Deferred Roadmap & Release Notes (`/chuyphathanh.md`, migrated from deleted `/beta.md`):** Bundled APK asset notes, SDK ≥ 26 advanced layer note, deferred Phase 7 AI smart tools, secondary keyless fallback (`Pollinations / openai-fast`), advanced reasoning/ModelsDev metadata, SSE streaming translation, and CI/NDK verification checklist.
- **Testing (JVM-only in container):** JUnit `4.13.2`, `kotlinx-coroutines-test` `1.10.2`, Robolectric `4.16.1` (`@Config(sdk = [36])`), Compose UI Test.

---

## 2. Complete Module & File Map

### `:app`
- `app/build.gradle.kts` — Reads version from `version.json`; preserves `signingConfigs`.
- `app/src/main/AndroidManifest.xml` — `fullUser` orientation, `FileProvider`, `FOREGROUND_SERVICE_DATA_SYNC`, `WAKE_LOCK`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, `POST_NOTIFICATIONS`, `:native` worker service declaration, and **personal-only** broad media permissions (`READ_MEDIA_VIDEO`, `READ_MEDIA_IMAGES`, `READ_MEDIA_VISUAL_USER_SELECTED`, `READ_EXTERNAL_STORAGE` ≤32; see `chuyphathanh.md` §5 to remove before Play release).
- `res/values-v28/themes.xml` — Sets `windowLayoutInDisplayCutoutMode=shortEdges` for edge-to-edge landscape fullscreen.
- `NexoTransVApp.kt` — `Application` hosting `AppContainer`.
- `AppContainer.kt` — Manual DI wiring: `dispatchers`, `applicationScope`, `DataStoreSettingsRepository`, `RemoteNativeWorkerClient`, `RemoteHardwareProbeGateway`, `RemoteVadAsrEngine`, `RemoteLlmTranslationGateway`, `OfflineLlamaTranslationEngine`, `OkHttpGeminiModelCatalogGateway`, `GeminiApiTranslationEngine`, `OkHttpKiloModelCatalogGateway`, `KiloApiTranslationEngine`, `RoutingTranslationEngine` (wired as `translationEngine` supporting Offline / Kilo Free / Gemini BYOK / Auto Smart), `RemoteTtsEngine`, `RemoteVocalSeparatorGateway` (wired as `vocalSeparator`), `RoutingVideoEditGateway` (wired as `videoEdit` wrapping `RemoteVideoEditGateway` + `Media3VideoEditEngine` fallback), `PaddleOcrSubtitleGateway` (wired as `ocrGateway`), `AndroidMediaProcessor`, `DefaultModelCatalogRepository`, `JsonProjectStorage`, `AndroidPipelineLifecycleNotifier`, `DefaultDubbingRepository` *(`diarizationGateway` remains unwired/`null`)*.
- `PaddleOcrSubtitleGateway.kt` — Implements `HardcodedSubtitleOcrGateway` using `MediaMetadataRetriever` frame sampling on the bottom subtitle band + `PaddleOcrOnnxEngine`.
- `MainActivity.kt` — Immersive fullscreen (`WindowCompat.setDecorFitsSystemWindows(window, false)`, `LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES`, `WindowInsetsControllerCompat` hiding status/nav bars with `BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE`) + `NexoTransVNavHost` wiring Home / Studio / WorkflowSetup / Models / Settings (passing `modelReadiness`, `onManageModels`, `onOpenWorkflowSetup`, `kiloModelCatalogGateway`, and `geminiModelCatalogGateway`).
- `service/DubbingPipelineService.kt` — `foregroundServiceType="dataSync"` service + `PARTIAL_WAKE_LOCK` + `AndroidPipelineLifecycleNotifier` (`nexo_pipeline_result` notification channel with live sentence snippets and `@drawable/ic_stat_nexotransv` small icon).
- `res/mipmap-*/ic_launcher*.png`, `res/mipmap-anydpi-v26/ic_launcher*.xml`, `res/drawable/ic_launcher_{background,foreground,monochrome}.xml` — Adaptive + 5-density PNG32 launcher icon suite and monochrome themed silhouette.
- `ui/theme/{Color.kt, Theme.kt, Type.kt}` — Dark + Light Material 3 palettes and 9 bundled fonts in `app/src/main/res/font/` (`plus_jakarta_sans`, `jetbrains_mono`, `be_vietnam_pro`, `montserrat`, `oswald`, `merriweather`, `playfair_display`, `pacifico`, `roboto`).

### `:core:ui`
- `components/{NexoButtons.kt, NexoComponents.kt}` — Shared buttons, cards, top bar, rail item (incl. optional `showLabel` for short screens), and cyan-to-violet `NexoBrandLogoBadge`.
- `theme/{NexoColors.kt, NexoShapes.kt, SegmentVisualState.kt}` — Semantic studio color tokens (incl. `videoClipFill`), shapes, and segment status visual states.

### `:core:model` (pure Kotlin)
- `SourceLanguage.kt` — `SourceLanguage` enum (`zh`, `yue`, `en`, `ja`, `ko` MVP-ready; `th` expansion slot) with `code`, `displayNameVi`, `promptLanguageName`, `supportsSenseVoiceAsr`, `supportsBuiltInOcr`, `isCompactScript`; `TargetLanguage.VIETNAMESE`.
- `DubbingModels.kt` — `TtsEngineKind` (`PIPER`, `VIENEU_TURBO`, `VIENEU_NANO`), `VocalMixMode` (`AUTO_DUCK`, `KEEP_ACCOMPANIMENT`, `THREE_STEM_MIX`), `ClonedNanoVoiceInfo` (`id`, `name`, `gender`, `voiceKey = "clone:$id"`), `DurationFitStatus`, `SpeakerVoiceProfile` (`ttsPackId`, `voiceKey`), `DubbingGlossaryEntry`, `PronunciationDictEntry` (`id`, `source`, `replacement`, `caseSensitive`), `DubSegment` (`needsReview`, `qualityNote`, `confidence`, `speakerLabel`, `speedOverride`), `DubbingAudioConfig` (`ttsPackId`, `speakerId`, `voiceKey`, `originalVocalsVolume`, `vocalMixMode`, `wantsVocalSeparation`, `exportSrt`, `exportSrtBilingual`, `enableVocalSeparation`, `enableMultiSpeakerDiarization`, `enableHardcodedSubtitleOcr`, `autoTranslateAfterExtract`), `SubtitleLane`, `ProjectStage`, `PipelinePhase`, `ProgressLogItem`, `PipelineProgress`, `DubbingProject` (incl. defaulted `videoClips`, `mediaSources`, `canvas`, `exportConfig`, `overlays`, `musicTracks`, `editRevision`, and `resolveSourceUri(sourceId)`).
- `EditModels.kt` — Pure-Kotlin video editor models: `MAIN_SOURCE_ID`, `NormalizedRect`, `CanvasAspect`, `CanvasFit`, `CanvasSpec`, `VideoExportMode`, `ExportCodec`, `VideoExportConfig`, `FilterPreset` (17), `ClipFilter` (incl. `intensity`), `TransitionKind` (24 w/ `categoryVi`), `ClipTransition`, `AudioOverlayTrack` (incl. `audioEffect`, `trimOffsetMs`, `sourceDurationMs`), `MediaSource`, `VideoClip` (`0.1x–10x`, speed-curve-aware `timelineDurationMs`, `posX`, `posY`, `scale`, `transformRotationDeg`, `keyframesX/Y/Scale/Rotation/Opacity`), `OverlayKind`, `OverlayItem`.
- `EditLayerModels.kt` — Pure-Kotlin Phase 0 layer/animation/color models: `Track`/`TrackKind`, `EasingSpec`/`FloatKeyframe`/`AnimatedFloat`/`AnimatedColor`/`AnimatedTransform`, `SpeedCurve`/`SpeedCurvePreset`, `BlendModeKind`, `LayerMask`/`MaskShape`, `ChromaKeySpec`, `ColorAdjustments`/`LutRef`/`ColorWheels`/`ToneCurves`, `EffectInstance`/`EffectCategory` (incl. `enabled`, `clipId`, `intensityKeyframes`), `AnimSpec`/`AnimPresetKind`, `TextStyleSpec`/`TextTemplatePreset`, `TimelineAnchor`/`TimelineMarker`, `WordTiming`, `ExportPlatformPreset`, and `BuiltInEditCatalog` (25 video effects incl. `rgb_split`/`motion_blur`/`noise_static`/`light_bloom`/`fisheye_distort`, 12 text templates, 12 stickers).
- `ModelPackModels.kt` — `ModelCategory`, `ModelFileSpec` (`sha256`, `expectedMinBytes`, `expectedExactBytes`, `extractedMarkerPath`, `extractedRequiredPaths`), `ModelInstallState`, `ModelPack`, `ModelReadiness`, `HardwareCapability`.
- `TranslationModels.kt` — `TranslationProvider` (`OFFLINE_LLAMA`, `KILO_FREE`, `GEMINI_API`, `AUTO_SMART`, `FIREBASE_AI_LOGIC`), `TranslationStylePreset` (`NATURAL`, `STORYTELLING`, `HISTORICAL`, `DRAMATIC`, `FORMAL`, `CUSTOM`), `OnlineGeminiModelOption`, `OnlineKiloModelOption`, `OnlineTranslationConfig` (incl. `kiloModelId`, `kiloCatalogSource`, `kiloCatalogUpdatedAtEpochMs`, `cachedKiloModels`; no secrets).
- `WorkflowModels.kt` — `WorkflowStageId`, `WorkflowTranslationMode` (`ONLINE`, `OFFLINE`, `AUTO_SMART`), `WorkflowOnlineProvider` (`KILO_FREE`, `GEMINI_API`), `WorkflowPresetConfig`, `SavedWorkflowPreset`, `BuiltInWorkflowPresets` (4 1-tap built-in workflow presets).

### `:core:common` (pure Kotlin)
- `DispatcherProvider.kt` — Coroutine dispatcher abstraction (`DefaultDispatcherProvider`).
- `AnchorTimeAligner.kt` — Anchor-based drift-free timing evaluation, `computeAvailableSlotMs`, `computeSyllableBudget`, `computeCalibratedMsPerSyllable`, `planFinalPlacement`, `evaluateSegment`, `evaluateAll`.
- `AsrSegmentRefiner.kt` — Merges short fragmented cues and splits overly long cues at natural punctuation (language-aware split thresholds & Japanese Kana boundary join via `sourceLanguage`).
- `DictionaryJsonCodec.kt` — Pure-Kotlin JSON codec for importing/exporting TTS pronunciation dictionaries matching `nexotts_pronunciation_dict.json` (`id`, `source`, `replacement`, `caseSensitive?`) and translation glossaries (`sourceTerm`, `targetTerm`), with `decodeAuto`, `mergePronunciationDict`, and `mergeGlossary`.
- `TranslationContextCodec.kt` — Encodes/strips `__CTX_META__:` headers (`MAX_SYL`, `PREV`, `NEXT`, `GLOSS`, `PRON`) and `__CONCISE__:` target prefix; `LineContext` also carries optional `speakerLabel` (online JSON payload only, leaving native `llama.cpp` ABI unchanged).
- `TranslationQualityGuard.kt` — Rule-based post-translation verifier returning `TranslationQualityReport(issues, confidence)` (flags blank/punctuation-only, marker leaks, residual CJK/Kana/Hangul/Thai, untranslated English, repeated loops, abnormal length ratio per script, missing digits, control chars).
- `VietnameseTtsNormalizer.kt` — Applies custom `PronunciationDictEntry` rules (`applyPronunciationRulesOnly`, longest-match first, Unicode boundaries, preserving `<en>`/`<|emotion_k|>`) for VieNeu, plus full number/year/unit/currency/percentage/abbreviation expansion (`normalize`) for Piper without altering subtitle text.
- `SubtitleOcrAligner.kt` — Aligns ASR cues with OCR subtitle cues.
- `StreamingDubPipeline.kt` — Streaming dub pipeline helper primitives.
- `SrtExporter.kt` — Exports `List<DubSegment>` to UTF-8 monolingual or bilingual `.srt`.
- `TimelineMapper.kt`, `RemapSegments.kt`, `EditOps.kt` — Pure-Kotlin magnetic timeline math (speedCurve + reversed), segment projection across clip edits, and immutable edit ops (incl. `setClipTransform`, `moveFloatKeyframe`, `setFloatKeyframeEasing`, `updateEffectClip`, `toggleEffectEnabled`, `replaceEffectClip`, `toggleEffectIntensityKeyframe`, `splitAudioTrack`, `moveAudioTrack`, `trimAudioTrackEnd`, `setSpeedCurve`, `setReversed`, `setSmoothSlowMo`, `setFilterIntensity`, `setBlendMode`, `setMask`, `setChromaKey`, `setColorAdjustments`, `applyTransitionToAll`, `replaceClipSource`, keyframe/marker/track-flag/effect/splitAllOverlays/shiftLinkedOverlays ops).
- `AnimationEval.kt`, `KaraokeTimingEstimator.kt`, `LutParser.kt`, `BeatDetector.kt` — Pure-Kotlin easing/keyframe evaluation + `SpeedCurveMapper` (256-sample smoothstep integrator), SenseVoice + weighted Vietnamese karaoke word-timing estimator, `.cube`/`.3dl` LUT parser, and RMS energy-flux beat detector.

### `:core:media`
- `MediaContracts.kt` — `MediaProcessor` (incl. `exportSrtToGallery`, `decodeAudioTo16kMonoSamples`, and optional `vocalsStemWavPath`/`vocalsStemVolume` on `mixDubbedTrack`), `AudioTimelinePlacement`, `HardcodedSubtitleOcrGateway` contracts.
- `MediaPcmDecoder.kt` & `AndroidMediaProcessor.kt` — Shared `MediaCodec` audio decoder (`decodeTo16kMonoSamples` / `decodeToStereoPcm` with `.wav` fast-path) for ASR & beat detection, `original_mix.wav` + waveform peaks, `Media3 Transformer` / `MediaMuxer` remux, `MediaStore` Gallery export for `.mp4` and `.srt` (`Movies/NexoTransV/`).
- `StreamingAudioEngine.kt` — WAV header read/write (`WavFileUtil`), `SonicAudioProcessor` pitch-preserving time-stretch, chunked streaming mixer with auto-ducking & optional 3-stem blending (`vocalsStemWav`/`vocalsStemVolume`), `resampleWavToPcm16kMono`, RMS clip loudness normalization, and 15ms edge fades.
- `PcmAudioResampler.kt` — Linear/boxcar PCM resampler.
- `MediaRemuxHelper.kt` — Low-level muxing helpers with fallback logic.
- `LiveDubOverlayAudioProcessor.kt` — Real-time ExoPlayer preview audio overlay processor with `fadeInMs`/`fadeOutMs`, `volumeKeyframes` (`evaluateGain`), `fromAudioUri`, and `tanh` soft limiting.
- **Video Edit Engine (`edit/` & `src/main/cpp/`):**
  - `edit/{EditContracts.kt, DynamicStudioGlEffect.kt, AudioFxUtil.kt, NativeEditBridge.kt, NativeVideoEditEngine.kt, Media3EffectFactory.kt, Media3MusicTrackMixer.kt, Media3VideoEditEngine.kt, RoutingVideoEditGateway.kt, HevcEncoderSupport.kt, OverlayBitmapRasterizer.kt}` — Typed `EditPlan` v2 (`schemaVersion = 2`, expanded `ColorAdjustments`/color wheels/tone curves/HSL, clip transform + transform keyframes, effect `enabled`/`clipId`/`intensityKeyframes`, music `audioEffect`/`trimOffsetUs`, `usesAdvancedLayerFeatures()`), unified persistent `DynamicStudioGlEffect` (25 VFX, up to 4 simultaneous stacked effects, `LayerMask` SDF, chroma key, continuous transform/opacity, atomic live preview `AtomicReference<StudioGlFrameState>` + export `forExportPlan`), `AudioFxUtil` (6 stereo PCM presets: `NONE`, `BASS_BOOST`, `TREBLE`, `WARM`, `RADIO`, `ECHO_LIGHT`), `@file:` spillover transport (`>200 KB`), `NativeVideoEditEngine` optional `audioOverrideMuxer` for 2-stage native GL video + dubbed WAV muxing, upgraded `OverlayBitmapRasterizer`, shared `Media3EffectFactory` + `Media3MusicTrackMixer` (trim offset + audio FX), `Media3VideoEditEngine` fallback, and native-first routing (`SDK >= 26`).
  - `src/main/cpp/` — Gated CMake build (`-PnexoEnableNativeBuild=true`, `c++_shared`, 16 KB alignment, explicit `PRIVATE` linkage, `arm64-v8a`/`x86_64` real target + `edit_unavailable.cpp` stub; capabilities JSON `version: 4`): `include/nexo_edit/{status,edit_plan,job,sink}.h`, host-testable `src/plan/{timeline_math,edit_plan,anim_eval,lut_loader}` (skips `enabled: false` effects, UTF-16 surrogate pair decoding, int32 clamp, easing/keyframes/anim presets, `.cube` 3D LUT → 2D RGBA8 atlas) + `src/dsp/{wav_io,gain_fade,resampler,wsola,peaks,mixer,audio_fx}` (biquad filter, noise gate, `tanh` soft limiter), `src/gl/frame_compositor` (17 filter presets, 3D LUT atlas, 24 transitions, 25 VFX matching `StudioGlFrameState.effectIdToIndex` 1:1, rotated/rounded/FILMSTRIP SDF masks, chroma shadow, 3-way color wheels/vibrance/sharpen/grain, `DARKEN`/`LIGHTEN` blend equations), `src/media/media_helpers`, `src/render/{audio_timeline_renderer,video_timeline_renderer,thumb_strip,preview_compositor_jni}`, `src/edit_jni.cpp`, and expanded `test/host_tests.cpp`.

### `:core:translate`
- `TranslationEngine.kt` — `TranslationBatchRequest` (with optional `providerOverride`, `customInstruction`, `surroundingContextBefore`, `surroundingContextAfter`), `TranslationEngine`, `OfflineLlamaTranslationEngine` (batches of `10` with cumulative progress, encoded `LineContext` + `__CONCISE__:` prefix, context leak stripping).
- `GeminiModelCatalogClient.kt` — `GeminiModelCatalogGateway` & `OkHttpGeminiModelCatalogGateway` (`GET /v1beta/models?pageSize=200` with `x-goog-api-key` header) filtering & ranking free-tier-friendly `generateContent` text models.
- `GeminiApiTranslationEngine.kt` — Online Gemini REST translation engine (`POST /v1beta/models/{modelId}:generateContent`) with compact Vietnamese dubbing `systemInstruction` (spoken TTS, anti-translationese, no leftover source script, ASR/split-line continuity, `concise_mode` soft vs strict length, Chinese/Cantonese split-line JSON example), shared `buildUserPayloadJson` (incl. `speaker` field), style presets + custom/one-off instructions, structured JSON `responseSchema`, Gemma compatibility fallback, sliding 4-line context window, missing-ID + `TranslationQualityGuard` retry/merge (`findRetryIndices`/`mergeRetryResults`), and transient backoff.
- `KiloFreeLimit.kt` — Classifies Kilo HTTP 429 and HTTP 200 in-body error envelopes (`error`, `choices[0].error`, `finish_reason == "error"`) into non-retryable quota exhaustion (`kilo_free_quota_exhausted`) vs transient rate limits (`kilo_free_rate_limited`), recursively parses nested `metadata`/`details` `retry_after_seconds` + decimal/RFC-1123 `Retry-After`, and computes progressive backoff (`2s..20s`, capped `30s`).
- `KiloModelCatalogClient.kt` — `KiloCatalogSync` (5-min TTL staleness check), `KiloModelCatalogGateway` (incl. `fetchFreeModelsIfStale`), & `OkHttpKiloModelCatalogGateway` (`GET https://api.kilo.ai/api/gateway/models`, keyless / strips auth headers, `Mutex`-deduplicated refresh, strict `isFree == true`, excludes non-text models, ranks `kilo-auto/free` first, `sanitizeKiloModelId`).
- `KiloApiTranslationEngine.kt` — Keyless OpenAI-compatible translation engine (`POST https://api.kilo.ai/api/gateway/chat/completions`), reuses `GeminiApiTranslationEngine` prompt, `buildUserPayloadJson`, and quality-guarded retry/merge helpers, sends `reasoning: { effort: "none" }` for explicit Kilo models (omitted for `kilo-auto/*`, auto-retries without on HTTP 400), handles HTTP 200 in-body errors + multipart `message.content` arrays, full 6-step transient 429 retry budget, HTTP 408 timeout retries, and HTTP 404/410 retired-model auto-sanitization fallback to `kilo-auto/free`.
- `RoutingTranslationEngine.kt` — Routes translation batches across `OFFLINE_LLAMA`, `KILO_FREE`, `GEMINI_API`, `AUTO_SMART` (Gemini if keyed → Kilo Free keyless → Offline GGUF), and rejects `FIREBASE_AI_LOGIC` (disabled Beta scaffold).

### `:core:speech`
- **Kotlin Contracts & Engines:**
  - `SpeechContracts.kt` — `HardwareProbeGateway`, `VadAsrEngine`, `NativeLlmTranslationGateway`, `TtsEngine` (incl. `enrollNanoClonedVoice`), `VocalSeparatorGateway`, `SpeakerDiarizationGateway`, `TtsSynthesizeRequest` (with `voiceKey`, `cloningDir`), `NanoVoiceCloneRequest`, `OcrModelPaths`, request/result DTOs.
  - `NativeHardwareProbeGateway.kt` — Parses `nativeProbeHardwareJson()`.
  - `NativeVadAsrEngine.kt` — Calls `nativeRunVadAsrJson()`.
  - `NativeLlmTranslationGatewayImpl.kt` — Calls `nativeTranslateBatch()` passing canonical `sourceLanguage.code`.
  - `NativeTtsEngine.kt` — Streams `nativeSynthesizeChunk()` float PCM chunks into a patched 16-bit mono WAV file; delegates VieNeu Turbo & VieNeu Nano (incl. `enrollNanoClonedVoice`) to pure-Kotlin ONNX synthesizers; also houses `NativeLlamaTranslationGateway`.
  - `PaddleOcrOnnxEngine.kt` — Pure-Kotlin ONNX Runtime PaddleOCR PP-OCRv4 engine (`DBNet` detection + `CRNN` CTC recognition) + `PaddleOcrHelpers` (CTC greedy decode, connected-component box extraction, frame luminance diff deduplication, cue merging).
  - `SpleeterStftProcessor.kt` — Pure-Kotlin STFT/iSTFT (`N_FFT=4096`, `HOP_LENGTH=1024`, Hann window), soft Wiener ratio masks, and linear resampling for Spleeter 2-stems.
  - `SpleeterOnnxEngine.kt` — Direct-ORT `VocalSeparatorGateway` executing `vocals.fp16.onnx` + `accompaniment.fp16.onnx` in ~11.9s chunks with RAM guard, atomic `.tmp` outputs, cancellation, and engine release.
  - `TtsVoiceCatalog.kt` — Unified Vietnamese voice catalog exposing all TTS model families: `tts-piper-vi-vais1000` (1 voice), `tts-piper-vi-vivos-x-low` (65 voices, ID 0–64), `tts-vieneu-nano-onnx` (11 named 24 kHz Flow-Matching presets + Nano-only cloned voices), and `tts-vieneu-turbo-onnx-fp32` / `tts-vieneu-turbo-48k` (25 named presets via `VieNeuVoiceStore`).
  - `nativebridge/NativeNexoBridge.kt` — Singleton loading `libnexo_tts.so` and declaring all `external fun native*` JNI methods.
- **Process-Isolated IPC (`ipc/`, `:core:speech` depends on `:core:media`):**
  - `NativeWorkerProtocol.kt` — Command/event constants & `@Serializable` payloads (incl. `voiceKey`, `cloningDir`, `MSG_ENROLL_NANO_VOICE`, `MSG_SEPARATE_STEMS`, `MSG_EDIT_RENDER_AUDIO`, `MSG_EDIT_RENDER_VIDEO`, `MSG_EDIT_MIX_DUB`, `MSG_EDIT_THUMB_STRIP`).
  - `NativeWorkerService.kt` — Bound service hosted in `android:process=":native"` executing hardware probe, VAD/ASR, translation, TTS (forwarding `voiceKey` / `cloningDir` and applying `ThermalExecutionMonitor` thread caps & cool-down), Nano voice cloning enrollment (`MSG_ENROLL_NANO_VOICE`), Direct-ORT Spleeter vocal separation (`MSG_SEPARATE_STEMS`), and `NativeVideoEditEngine` (`MSG_EDIT_*`, resolving URIs via `contentResolver.openFileDescriptor` and wiring `audioOverrideMuxer` via `AndroidMediaProcessor.remuxVideoWithAudio`).
  - `ThermalExecutionMonitor.kt` — API 29+ `PowerManager.currentThermalStatus` helper and pure-JVM adaptive thread-cap/cool-down policy for TTS synthesis.
  - `SpeechAudioPolish.kt` — Includes single-pass in-memory `applyPitchAndPolishInPlace(...)` combining pitch shift and audio polish without double WAV I/O.
  - `RemoteNativeWorkerClient.kt` — Binder/Messenger client handling auto-rebind, request tracking, cancellation, and crash recovery.
  - `RemoteNativeGateways.kt`, `RemoteVideoEditGateway.kt` — `RemoteHardwareProbeGateway`, `RemoteVadAsrEngine`, `RemoteLlmTranslationGateway`, `RemoteTtsEngine` (incl. `enrollNanoClonedVoice`), `RemoteVocalSeparatorGateway`, `RemoteVideoEditGateway` (preserves `EditStatus` prefixes across IPC).
- **Pure-Kotlin VieNeu-TTS v3 Turbo & v3 Nano ONNX Stack (`vieneu/`):**
  - `VieNeuTurboOnnxEngine.kt` (producer–consumer parallel MOSS decode via `MossCodecRunner.openStreamDecoder()`, `VoicePrefixCache`, reused feed maps), `VieNeuTurboSynthesizer.kt`, `VieNeuTurboTokenizer.kt`, `VieNeuNanoOnnxEngine.kt`, `VieNeuNanoSynthesizer.kt` (preset + `clone:<id>` synthesis & offline enrollment), `VieNeuModelFiles.kt` (`.ort` > `.int8.onnx` > `.fp16.onnx` > `.onnx` variant resolver), `VieNeuOrtSessionConfig.kt` (centralized ORT `1.22.0` `SessionOptions`: `ALL_OPT`, memory pattern, conditional spinning, optional XNNPACK/NNAPI), `VieNeuFastMath.kt` (unrolled dot product, early-exit EOS speech argmax, LRU `VoicePrefixCache`), `AudioReferenceDecoder.kt` (pure-Kotlin WAV + MediaCodec audio decoder), `VieNeuVoiceStore.kt` (preset loading + Nano clone JSON store/rename/delete), `MossCodecRunner.kt` (public `StreamDecoder` interface reusing tensor/feed maps), `OnnxDenoiserRunner.kt`, `AudioPostProcessor.kt`, `VieNeuAudioDsp.kt`, `VieNeuChunker.kt`, `VieNeuTurboUtils.kt`, `VieNeuTypes.kt`, `NpzArchive.kt`
  - Vietnamese G2P / normalization: `SeaG2pMarkdown.kt`, `SeaG2pPhonemizer.kt`, `SeaG2pPuncNorm.kt`, `SeaViDateTime.kt`, `SeaViMisc.kt`, `SeaViNormalizer.kt`, `SeaViTechnical.kt`, `SeaViUnits.kt`, `SeapPhonemeDict.kt`, `ViNormalizerResources.kt`, `ViNumberWords.kt`.
  - Unit tests: incl. `TtsOptimizationHelpersTest.kt` (model variant priority, fast math/EOS, `VoicePrefixCache`, `ThermalExecutionMonitor`, single-pass pitch+polish).
- **Native C++/CMake (`src/main/cpp/`):**
  - `CMakeLists.txt` — Configurable `NEXO_ORT_VERSION` (default `1.17.1`), `-O3` on `nexo_tts`, fetches/caches deps, pre-caches `sherpa-onnx` sub-deps (`add_subdirectory` guarded by `NOT TARGET sherpa-onnx-c-api`), `FIND_LIBRARY_USE_LIB32_PATHS FALSE`, patches `ggml-vulkan.cpp`, verifies `sherpa-onnx` `c-api.h` symbols.
  - `include/tts_engine.h`, `src/nexo_tts_jni.cpp`, `src/native_dsp_simd.cpp` (C++17 + ARM NEON dot-product, early-exit EOS argmax, `sched_setaffinity` big-core pinning), `src/hardware_probe.cpp`, `src/sherpa_asr_engine.cpp`, `src/llama_translator_engine.cpp`, `src/sherpa_engine.cpp`, `src/vieneu_engine.cpp`, `src/sherpa_diarization_engine.cpp`, `src/sherpa_source_separation_engine.cpp`, `src/tts_unavailable.cpp`.

### `:feature:models:api` & `:feature:models:impl`
- `ModelsApi.kt` — `ModelsRoute`, `ResolvedPhase1Models`, `ModelCatalogRepository` (incl. `resolvePhase1Models(sourceLanguage, requireOfflineTranslation)`, `resolveTtsModels(preferredKind, preferredPackId)`, and `resolveOcrModels()`).
- `ModelCatalogDefaults.kt` — Default catalog of 11 model packs (see Section 5).
- `DefaultModelCatalogRepository.kt` — State orchestrator (`modelPacks`, `readiness`, `hardwareCapability`) delegating to `ModelFileDownloader.kt` (OkHttp HTTP Range resume, HTML/JSON error-body rejection, size & SHA-256 verification), `ModelArchiveUtils.kt` (safe `.tar.bz2` & atomic `espeak-ng-data` extraction, pack install checks), and `ModelPathResolver.kt` (Phase 1, pack-aware TTS, Piper `tokens.txt` generation, OCR, vocal separator, and diarization resolution). Keeps companion delegating helpers for existing tests.
- `ModelsViewModel.kt`, `ModelsScreen.kt` — Adaptive model manager UI (2-column in landscape; stacked header, compact hardware bar, horizontal category strip, and full-width pack list in portrait).

### `:feature:dubbing:api` & `:feature:dubbing:impl`
- `DubbingApi.kt` — `DubbingHomeRoute`, `DubbingStudioRoute`, `VideoEditorRoute`, `WorkflowSetupRoute(projectId)`, `ProjectEditSnapshot` (incl. `musicTracks`, `exportConfig`, `markers`, `effectClips`, `mainTrackMagnet`), `DubbingRepository` (incl. `retranslateSegments`, `pronunciationDict`, `nanoClonedVoices`, `enrollNanoClonedVoice`, `renameNanoClonedVoice`, `deleteNanoClonedVoice`, `updatePronunciationDict`, `exportSrtToDevice`, `thumbnailAtSource`, `saveProjectEdit`, `restoreEditSnapshot`, `addMediaSourceAndClip`, `exportEditedVideoOnly`, `detectMusicBeatMarkers`), `PipelineLifecycleNotifier`, `NoOpPipelineLifecycleNotifier`.
- `JsonProjectStorage.kt` — Persists project JSON, waveform peaks, ASR/translation checkpoints, and `cache_translations.json` using per-project locks and atomic temp writes.
- `DefaultDubbingRepository.kt` — Thin `DubbingRepository` facade (preserves constructor signature with optional trailing `videoEditGateway`, `storage` field, and `companion` PCM/schema helpers) delegating to 11 focused internal components + `EditPlanBuilder` under `repository/`:
  - `repository/DubbingStateCoordinator.kt` — `projects`/`progress`/`waveform` flows, `projectWriteMutexes`, `activeJobs` (`PipelineJobPhase`), cancellation/deletion, progress/lifecycle notifications, and `promoteImportedToPrimary`.
  - `repository/DubbingProjectManager.kt` — project creation, `thumbnailAt`/`thumbnailAtSource` (`Semaphore(2)`), segment/speed/speaker/profile/glossary/merge/audioConfig CRUD (incl. glossary edit feedback), plus E1–E3 `saveProjectEdit`/`restoreEditSnapshot` (preserving `markers`/`effectClips`/`mainTrackMagnet`)/`addMediaSourceAndClip`/`exportEditedVideoOnly`/`detectMusicBeatMarkers` (extracting BGM beat pins via `MediaProcessor.decodeAudioTo16kMonoSamples` + `BeatDetector`).
  - `repository/EditPlanBuilder.kt` — Converts `DubbingProject` clips/sources/canvas/overlays/musicTracks/exportConfig (incl. `freezeAtSrcUs`/`freezeHoldUs`, `filter`, `transitionIn`, synthesized `SUBTITLE` burn-in overlays, and `HevcEncoderSupport`) into a typed `EditPlan`, plus `hasAnyEdits(project)`.
  - `repository/DubbingSubtitleExportManager.kt` — SRT import/clear/commit lane operations and `.mp4`/`.srt` device exports.
  - `repository/DubbingVoiceDictManager.kt` — global `nexo_pronunciation_dict.json` and VieNeu Nano-only cloned voices (`vieneu_nano_clones/`).
  - `repository/DubbingTranslationSupport.kt` & `repository/DubbingTtsPreviewManager.kt` — shared online/offline provider resolution, cache keys, concise-line check, TTS text prep, and cached audio preview synthesis.
  - `repository/Phase1ExtractTranscribeRunner.kt` & `repository/Phase1AnalyzeTranslateRunner.kt` — Phase 1 audio extract, optional Direct-ORT Spleeter stem separation + cached `stems/vocals_16k_mono.pcm` ASR input (graceful Auto-Ducking fallback), optional OCR/diarization, VAD/ASR + language-aware `AsrSegmentRefiner` + pause gate, and checkpointed duration-budgeted batched translation (online batch size `20` with 4-line `surroundingContextBefore`, 2-line `surroundingContextAfter`, and `speakerLabel`).
  - `repository/Phase2OverflowRewriter.kt` & `repository/Phase2DubRemuxRunner.kt` — Phase 2 emits `TTS_SYNTHESIS` step-0 prep progress (`fraction` `0f..0.045f` + `setWaveform`) instead of Phase 1 `EXTRACT_AUDIO` when `original_mix.wav` is absent (e.g. imported SRT skipping Phase 1), checkpoints `DubbingProject.segments` after `OVERFLOW` rewrite, during/after pack-grouped TTS synthesis (`(engineKind, packId)` order, `WavFileUtil.readHeader` cache reuse, immediate per-segment live logs), and after `TIME_ALIGN` (reusing existing `*_aligned.wav` clips) so cancelling during export never loses voice work, caches `dubbed_mix.wav` via `dubbed_mix.sig` across 3-mode mixing (`AUTO_DUCK`, `KEEP_ACCOMPANIMENT`, `THREE_STEM_MIX`), runs Fast Remux / `VideoEditGateway` render + `OverlayBitmapRasterizer` when `EditPlanBuilder.hasAnyEdits(current)` holds, and writes companion `.srt`.
  - `repository/SelectiveRetranslateRunner.kt` — selective segment re-translation preserving surrounding context.
- `DubbingHomeViewModel.kt`, `DubbingHomeScreen.kt`, `home/{ProjectCard.kt, PermissionCard.kt}`, `BackgroundPermissionUtils.kt` — Adaptive Home (stacked portrait actions + full-width grid or 2-column landscape; brand mark, New Project, Import from Files/SAF, Workflow Setup entry, Recent Projects grid with `Chỉnh sửa video` quick-open menu item routing to `VideoEditorRoute`, Settings icon, optional permission card; `safeDrawing` insets).
- `ProjectSchemaMigrator.kt` — Pure schema migrator upgrading `editSchemaVersion < 2`, clamping clip/overlay/music/effect bounds, and seeding default tracks when missing (invoked by `JsonProjectStorage.loadAllProjects()`).
- `EditUndoStack.kt` — Bounded Undo/Redo snapshot stack (max depth 50) for Edit Mode with `discardLastUndo()` so async failure rollbacks do not pollute redo history.
- `DubbingStudioContract.kt`, `DubbingStudioViewModel.kt`, `DubbingStudioDubbingHandler.kt`, `DubbingStudioEditHandler.kt` — MVI contract (`StudioMode`, `ClipTool`, `StudioSheetTab`, `DubbingStudioUiState` incl. `dismissedReexportRevision` & `isDetectingBeats`, `DubbingStudioUiEvent` incl. `DismissReexportBanner` & `DetectMusicBeats`, `DubbingStudioEffect`, internal `LocalStudioState`), slim ViewModel (optional `initialMode`, state combination, UI chrome routing, thumbnail loading), dubbing handler, and edit handler (incl. X/Y/Scale/Rotation keyframe toggling).
- `DubbingStudioScreen.kt`, `studio/StudioPickers.kt`, `studio/MediaStoreScanner.kt` (personal-only full-device `MediaStore` scanner for Video/Photo/Album buckets + `loadThumbnail`, see `chuyphathanh.md` §5), `studio/MediaPickerPreviewDialog.kt` (fullscreen `ExoPlayer` video loop + pinch-zoom photo preview lightbox), `studio/StudioMediaPickerSheet.kt` (CapCut-style in-app Media Picker with runtime permission flow, Android 14+ partial access banner, Album 2-col grid, lazy cached thumbnails, numbered multi-select batch add, plus SAF/Photo Picker extras), `studio/StudioPlayerSync.kt` (persistent single `DynamicStudioGlEffect` per `ExoPlayer` lifecycle, structural `playlistKey` + trim-preview guard, atomic `liveGlStateRef` uniform updates eliminating black flashes), `studio/StudioOverlaysHost.kt` — Fullscreen studio router (`fullUser` orientation + `TransportBar` rotate toggle, `BackHandler` priority, `statusBars` + `displayCutout` insets so `CapCutBottomToolbar` retains sole `navigationBars` bottom inset) dispatching between: (1) `studio/VideoEditorScreenLayout.kt` (dedicated CapCut-style Video Editor for Portrait & Landscape), (2) `studio/DubbingPortraitLayout.kt` (Portrait Dubbing workflow), and (3) original Landscape Dubbing workflow.
- `studio/CapCutBottomToolbar.kt` — CapCut-style horizontal scrollable bottom toolbar (`62.dp` + `navigationBars` insets, readable `11.sp` labels, `48.dp+` touch targets): Video Editor Level 0 exposes editing tools + integrated Dubbing shortcuts (`Lồng tiếng`, `Phụ đề`, `Âm & AI`, `Giọng & Từ`), Level 1 exposes contextual clip tools, and Portrait Dubbing exposes dubbing tabs + quick Editor button.
- `workflow/WorkflowSetupViewModel.kt`, `workflow/WorkflowSetupScreen.kt`, `workflow/WorkflowStage1And4Content.kt`, `workflow/WorkflowStage2TranslationContent.kt`, `workflow/WorkflowStage3VoiceContent.kt` — Adaptive 4-stage Workflow Setup screen (`Thiết lập Quy trình`: stacked header actions, horizontal stage stepper, full-width detail pane, and multi-row preflight footer in portrait; 2-column in landscape) with silent 5-min TTL Kilo catalog auto-refresh & model sanitization, Built-in + Custom Saved Workflow Presets (`StudioRightSheet` save/manage/rename/delete), Stage 2 3-option expandable accordion (`Online` / `Offline` / `Tự động thông minh` + Smart Auto switch), Stage 3 per-model expandable accordion (Piper / VieNeu Nano + cloned voices / VieNeu Turbo + per-model tuning), `safeDrawing` insets, and live Preflight check footer.
- `studio/StudioTopBar.kt` — Minimal bar with **compact dismissible header re-export notice** (`edit_changed_banner`, `edit_changed_banner_cta`, `edit_changed_banner_dismiss` — inline pill in Landscape, slim strip under bar in Portrait), quick `studio_open_editor_button` in Dubbing mode, Workflow Setup button, compact `MoreVert` menu, and **separate dedicated Export CTAs** (`Xuất video` always in `EDIT` mode preserving `dubbed_mix.wav`; `Phân tích`/`Tiếp tục`/`Lồng tiếng & Xuất`/`Lồng lại` in `DUB` mode).
- `studio/StudioModeSwitch.kt` — Compact 2-half `Lồng tiếng | Dựng` mode switch (`edit_mode_toggle`, `10.5.sp` label) inside Landscape `StudioToolRail`.
- `studio/AddClipPicker.kt` — Zero-permission Android Photo Picker (`PickVisualMedia.VideoOnly`) launcher for adding clips.
- `studio/StudioDockedPanel.kt`, `studio/ClipToolPanel.kt`, `studio/E3OverlayToolsPanel.kt` (incl. `text_toggle_keyframe_button`, `music_fade_in_slider`, `music_fade_out_slider`, `music_detect_beats_button`), `studio/panels/{TextStyleTemplatesPanel,EffectsAndMarkersPanel,LayerBlendMaskPanel,ColorGradingPanel}.kt` — Non-modal parameter panel supporting CapCut-style full-width bottom drawer mode (`isBottomSheet = true`, drag handle, check/done header, live unobstructed preview above) hosting `SPEED`, `VOLUME`, `CROP`, `CANVAS`, `BACKGROUND`, `TEXT`, `MUSIC`, `FILTER`, `TRANSITION`, `EFFECTS`, `LAYER_MASK`, and `COLOR_GRADE`.
- `studio/StudioToolRail.kt` — Collapsible left rail (`studio_rail_toggle_button`) used in Landscape Dubbing mode (with `StudioModeSwitch` and 4 DUB tabs).
- `studio/VoicePickerSection.kt` — Multi-model voice picker (installed pack tabs, fallback engine chips, search box, gender/region filters for VieNeu, 0–64 grid for VIVOS, VieNeu Nano-only voice cloning card, Clone badge + Rename/Delete actions on cloned Nano voices, missing-pack Models Hub banner).
- `studio/sheets/StudioRightSheet.kt` — Adaptive shared sheet container (full-width bottom sheet with `safeDrawing` + `ime` insets in portrait; right side sheet with `displayCutout` + `ime` insets in landscape).
- `studio/sheets/VoicesAndDictSheet.kt` — Unified 3-tab sheet (`Mặc định`, `Nhân vật`, `Phát âm`) with model-aware `VoiceTuningCard`, SAF `OpenDocument("audio/*")` Nano voice cloning flow + Name/Rename/Delete dialogs, cached speaker preview icons, and SAF JSON import/export (`Merge`/`Replace`).
- `studio/sheets/SubtitlesExportSheet.kt` — Subtitle lane toggle, companion `.SRT` & bilingual switches, Vietnamese/bilingual subtitle **burn-in** switches (`burn_in_subtitles_switch`, `burn_in_bilingual_switch`), video export config chips (`Auto`/`Fast`/`Re-encode`, `Gốc`/`720p`/`1080p`, `Gốc`/`30`/`60fps`, `H.264`, hardware-gated `HEVC · Beta`), Save Video, Export `.SRT` Only, Share Video, Share `.SRT`.
- `studio/SegmentInspector.kt` — Keyed inline segment editor, `TtsVoiceCatalog` voice label resolution, inline expandable speed slider, review filter chips & `combinedClickable` long-press multi-select with `MultiSelectActionBar` in `AllSegmentsList`, and compact `48.dp` icon action bar (Audition / Merge / Mute).
- `studio/RetranslateSelectedDialog.kt` — Confirmation dialog for selective re-translation with provider override chips (`Default` / `Kilo Free` / `Gemini Online` / `Offline GGUF`) and optional one-off instruction input.
- `studio/timeline/VideoClipLane.kt` — Extracted Video track with filmstrip tiles (per-source thumbnails), `videoClipFill` accent, `onSurface` 2dp selection border, `40.dp` trim handles (`rememberUpdatedState` fresh closures, kept mounted during active drag), `~8dp` snap (incl. timeline/beat markers when `mainTrackMagnet == true`) with haptic + `palette.playhead` snap line, speed (`2x`) & freeze (`Băng`) badges, long-press horizontal reorder strip, and pinned `＋` add-clip button (`48.dp`).
- `studio/timeline/KeyframeStripRow.kt` — Draggable CapCut-style `ClipKeyframeStrip` diamond bar beneath Video lane (gold smooth / cyan `HOLD` stepped diamonds, tap-to-seek, horizontal drag-to-retime, easing chips, delete).
- `studio/timeline/E3OverlayLanes.kt` — Canvas lanes for Text overlays (`timeline_lane_text` w/ gold keyframe diamonds) and Music tracks (`timeline_lane_music` w/ fade-in/out ramp shading).
- `studio/timeline/MultiTrackTimeline.kt` — CapCut-style vertically scrollable multi-track timeline hosting Text lane (`E3OverlayLanes`), Track 1 (`VideoClipLane`), Track 1b (`ClipKeyframeStrip`), Original audio waveform, Dubbing clips, Music lane (`E3OverlayLanes`), Original/Imported Subtitle lanes, and beat/manual markers along `timeline_ruler`.
- `studio/{TransportBar.kt, VideoPreviewPane.kt, VideoPreviewOverlayLayer.kt}`, `StudioFormatUtils.kt` — Playback controls (with `edit_undo`/`edit_redo` shown only in Edit Mode) and video preview (`keepContentOnPlayerReset = true`, transparent shutter background, direct 1-finger pan / 2-finger pinch-scale / 2-finger twist-rotate gestures committing on release, cyan center-snap guides, double-tap reset, live transform HUD with `◇ KF` + `Đặt lại`) with live subtitle, interactive center-anchored overlays, filter tint & indicator badge, A/B audio switch, canvas aspect/fit/background framing, and interactive 4-corner draggable crop overlay.
- `DubbingDialogs.kt` — `SegmentEditDialog` and focused `AudioSettingsDialog` (3-mode vocal separation selector, dub/BGM/original-vocals sliders, GPU Vulkan + PaddleOCR v4 toggle with installed status & download link).
- `SpeakerGlossaryDialog.kt` — *(Legacy; superseded by `studio/sheets/VoicesAndDictSheet.kt`.)*
- `PipelineProgressComponents.kt` — `ProcessingOverlay` (4-step stepper, adaptive `OverlayHeaderRow`, equalizer Canvas, elapsed/ETA, live feed auto-scrolling to index `0` newest item), `DockedProcessingBanner`, and adaptive `CompletionSummaryBanner` / `QuotaExhaustedBanner` (stack actions on narrow portrait widths).
- `DubbingUiText.kt` — Localized string mappings for errors/phases/languages.

### `:feature:settings:api` & `:feature:settings:impl`
- `SettingsApi.kt` — `SettingsRoute`, `ThemeMode`, `AppLanguageMode`, `AppSettings` (incl. `onlineTranslation`, `hasGeminiApiKey`, `savedWorkflowPresets`, `activeWorkflowPresetId`), `AppAboutInfo` (incl. `isNativeCppActive`), `SettingsRepository` (incl. encrypted Gemini API key, Kilo Free model/catalog, online style methods, full `DubbingAudioConfig` save, and custom workflow preset CRUD/apply).
- `AndroidKeystoreSecretCipher.kt` — AES-256-GCM encryption via `AndroidKeyStore` (with app-private fallback in JVM/Robolectric tests) for protecting user Gemini API keys at rest.
- `DataStoreSettingsRepository.kt` — DataStore Preferences persistence (incl. encrypted `gemini_api_key_enc_v1`, cached Gemini & Kilo Free models JSON, style presets & custom instruction, full `VoiceTuningParams` & audio config incl. `vocalMixMode`/`originalVocalsVolume`, and custom `savedWorkflowPresets` JSON) + cache size/cleanup.
- `OnlineTranslationSettingsCard.kt` — Online Models sub-section UI: 4-provider selector (`Offline`, `Kilo Free`, `Gemini API`, `Tự động`), Kilo Free keyless model refresh & dropdown, Gemini BYOK key input + Save & Load Free Models + dynamic dropdown, style preset `FilterChip`s & custom style note, offline fallback switch, and disabled greyed-out Firebase AI Logic `Beta` card.
- `SettingsViewModel.kt`, `SettingsScreen.kt` — Adaptive Settings UI (single scroll column in portrait, 2-column in landscape) with Workflow Setup entry card, theme, app language, **grouped Offline & Online Models card**, default source language/TTS/speed/GPU/ducking/SRT/bilingual-SRT, permissions, cache cleanup, about info (`Nguyen Thanh An`, C++ native status dot backed by `NativeEditBridge.isLoaded()`), `safeDrawing` insets.

### `/buildSrc` & `/.github/`
- `buildSrc/src/main/kotlin/com/nexo/transvideo/buildsrc/{VersionManifest.kt, GitVersionValidator.kt, ChangelogGenerator.kt, SimpleJson.kt}` — Gradle versioning & changelog tasks (`validateVersionManifest`, `generateChangelog`).
- `.github/workflow-version.json` — Independent workflow versioning (`wf-v*` tags).
- `.github/scripts/{validate_workflows.py, rollback_workflow.sh, generate_provenance.py}` — Workflow pinning validation, rollback, provenance JSON generation.
- `.github/workflows/{_reusable-android-build.yml, ci.yml, workflow-governance.yml, build-apk.yml, release-beta.yml, release-stable.yml}` — CI & release pipelines.

---

## 3. Process Isolation & IPC Protocol (`:native`)
`NativeWorkerService` runs in `android:process=":native"` so native OOM/SIGSEGV/abort never kills the UI process.

| Message Constant | ID | Direction | Purpose |
|---|---:|---|---|
| `MSG_PROBE_HARDWARE` | `1` | Client → `:native` | CPU topology + GGML Vulkan GPU check |
| `MSG_RUN_VAD_ASR` | `2` | Client → `:native` | Silero VAD + SenseVoice/Paraformer ASR |
| `MSG_TRANSLATE_BATCH` | `3` | Client → `:native` | Batched GGUF translation (model stays cached across batches) |
| `MSG_TTS_SYNTHESIZE` | `4` | Client → `:native` | Synthesize single segment to WAV (with `speakerId` / `voiceKey` / `cloningDir`) |
| `MSG_TTS_RELEASE` | `5` | Client → `:native` | Release cached TTS & translator engines |
| `MSG_CANCEL` | `6` | Client → `:native` | Cancel active request / native abort flag |
| `MSG_ENROLL_NANO_VOICE` | `7` | Client → `:native` | Offline VieNeu-TTS v3 Nano voice cloning enrollment |
| `MSG_SEPARATE_STEMS` | `8` | Client → `:native` | Direct-ORT Spleeter 2-stems separation (`vocals.wav`, `accompaniment.wav`) |
| `MSG_EDIT_RENDER_AUDIO` | `9` | Client → `:native` | Render edited timeline audio (`libnexo_edit.so`: NdkMediaExtractor/Codec + WSOLA + music/dub mixer) |
| `MSG_EDIT_RENDER_VIDEO` | `10` | Client → `:native` | Render edited timeline video (`libnexo_edit.so`: EGL/GLES3 frame compositor, filters, transitions, overlays, H264/HEVC) |
| `MSG_EDIT_MIX_DUB` | `11` | Client → `:native` | Mix dub track onto edited timeline (`libnexo_edit.so`: auto-ducking & multi-track PCM mixer) |
| `MSG_EDIT_THUMB_STRIP` | `12` | Client → `:native` | Extract timeline thumbnail strip (`libnexo_edit.so`: NdkMediaCodec keyframe BMP extractor) |
| `MSG_PROGRESS` | `101` | `:native` → Client | Progress fraction & message |
| `MSG_RESULT` | `102` | `:native` → Client | JSON-serialized result payload |
| `MSG_ERROR` | `103` | `:native` → Client | Error message + `isCancelled` flag |

*Note:* `nativeRunDiarizationJson` exists in JNI (`NativeNexoBridge` / `nexo_tts_jni.cpp`) but is **not** yet mapped in `NativeWorkerProtocol` or `NativeWorkerService`. Vocal separation now runs via Direct-ORT Kotlin (`SpleeterOnnxEngine` + `MSG_SEPARATE_STEMS`) without requiring `sherpa-onnx` v2.0.2+.

---

## 4. JNI Surface (`NativeNexoBridge` ↔ `nexo_tts_jni.cpp` / `native_dsp_simd.cpp`)
- `NativeNexoBridge.isLoaded(): Boolean` → checks whether `libnexo_tts.so` loaded cleanly
- `nativeProbeHardwareJson(): String` → JSON `HardwareInfo`
- `nativeBeginSession()` → clears `g_cancel_requested`
- `nativeInitModel(...)` → calls `clearTtsEngineLocked()` (**preserves cached GGUF translator model**), caches active TTS engine by file inode/size/mtime & config (ignores `noiseScale`/`noiseScaleW` in `cacheHit` for `VIENEU_TURBO`/`VIENEU_NANO`; retained for `PIPER`/`KOKORO`)
- `nativeSynthesizeChunk(..., sink: NativeAudioSink): Int` → streams PCM float chunks (`0` ok, `1` cancelled, `-1` error)
- `nativeSynthesizeToWav(...): Long` → writes mono PCM16 WAV directly in C++ without per-chunk JNI float-array callbacks (packs `(sampleRate << 32) | durationMs`; `-1L` error, `-2L` cancelled)
- `nativeMatVecFloat(...)` / `nativeIsEosSpeech(...)` / `nativePinBigCores(...)` → C++17 ARM NEON SIMD dot-product, early-exit EOS argmax, and `sched_setaffinity` big-core pinning (`src/native_dsp_simd.cpp`)
- `nativeRunVadAsrJson(...)` → calls `clearEngineLocked()`, returns JSON segment array
- `nativeTranslateBatch(...)` → calls `clearTtsEngineLocked()` (**preserves translator GGUF cache across batches**), returns `String[]`
- `nativeRunDiarizationJson(...)` → calls `clearEngineLocked()`, returns speaker turns JSON *(unwired)*
- `nativeSeparateStemsJson(...)` → calls `clearEngineLocked()`, returns vocals/accompaniment JSON *(unwired; CMake off)*
- `nativeCancel()` / `nativeReleaseModel()` / `nativeActiveBackendName()` / `nativeLastError()`

---

## 5. Model Catalog (`ModelCatalogDefaults.kt` — 11 packs)

| Pack ID | Category | Files | Integrity | Status |
|---|---|---|---|---|
| `vad-silero-v5` | `VAD` | `silero_vad_v5.onnx` | exact bytes + SHA-256 | Active |
| `asr-sensevoice-multi` | `ASR` | `model.int8.onnx`, `tokens.txt` | SHA-256 (`tokens.txt` exact bytes) | Active |
| `mt-hymt-1.5-1.8b-q4` | `TRANSLATION` | `HY-MT1.5-1.8B-Q4_K_M.gguf` | SHA-256 | Active (primary) |
| `mt-qwen2.5-0.5b-q4` | `TRANSLATION` | `qwen2.5-0.5b-instruct-q4_k_m.gguf` | SHA-256 | Active (low-RAM) |
| `tts-piper-vi-vais1000` | `TTS` | `vi_VN-vais1000-medium.onnx`, `tokens.txt`, `espeak-ng-data.tar.bz2` | SHA-256 on onnx/tokens; marker `espeak-ng-data/phontab` | Active (1 voice) |
| `tts-piper-vi-vivos-x-low` | `TTS` | `vi_VN-vivos-x_low.onnx`, `tokens.txt`, `espeak-ng-data.tar.bz2` | min bytes; marker `espeak-ng-data/phontab` | Active (65 voices) |
| `tts-vieneu-turbo-onnx-fp32` | `TTS` | VieNeu v3 Turbo ONNX + MOSS 48kHz + `voices_v3_turbo.json` | min bytes (**`sha256 = null` intentionally**) | Active (25 voices) |
| `tts-vieneu-turbo-48k` | `TTS` | `vieneu_turbo.gguf`, `moss_audio_tokenizer_nano_48k.onnx`, `voices_turbo.json` | local import / min bytes (**`sha256 = null` intentionally**) | Active (25 voices) |
| `sep-spleeter-2stems-fp16` | `VOCAL_SEPARATION` | `sherpa-onnx-spleeter-2stems-fp16.tar.bz2` | markers `vocals.fp16.onnx`, `accompaniment.fp16.onnx` | **Active** (`SpleeterOnnxEngine` Direct-ORT + `MSG_SEPARATE_STEMS`) |
| `diar-pyannote-3dspeaker` | `DIARIZATION` | `sherpa-onnx-pyannote-segmentation-3-0.tar.bz2`, `3dspeaker_...onnx` | marker `model.onnx` | **Unwired** (no IPC gateway) |
| `ocr-paddle-v4-zh` | `OCR` | `ch_PP-OCRv4_det_infer.onnx`, `ch_PP-OCRv4_rec_infer.onnx`, `ppocr_keys_v1.txt` | min bytes only | **Active** (`PaddleOcrOnnxEngine` + `PaddleOcrSubtitleGateway`) |

---

## 6. On-Disk Storage Layout
- `filesDir/offline_models/<packId>/...` — Downloaded & extracted offline model packs.
- `filesDir/nexo_pronunciation_dict.json` — Global TTS pronunciation dictionary (`DictionaryJsonCodec` schema).
- `filesDir/nexo_projects/<projectId>/`
  - `project.json`, `waveform.json`
  - `audio/asr_16k_mono.pcm`, `audio/original_mix.wav`
  - `cache_translations.json` (content-hashed, quality-verified entries only)
  - ASR & translation checkpoint files
  - `tts/seg_cache_<hash>.wav` (key includes `ttsPackId` & `voiceKey`), `tts/seg_<idx>_<hash>_aligned.wav`, `tts_audition_<segId>.wav`
  - `dubbed_mix.wav`, `NexoTransV_<projectId>.mp4`, `NexoTransV_<projectId>.srt`
- `Movies/NexoTransV/` (via `MediaStore`) — Exported `.mp4` and companion/standalone `.srt` files.

---

## 7. End-to-End Runtime Flows
1. **Home Hub (`DubbingHomeScreen`):** Import video of any duration via Photo Picker / SAF → manage recent projects → open `DubbingStudioScreen` or `SettingsScreen` (where Source Language & Models Hub live).
2. **Phase 1 (`runPhase1AnalyzeAndTranslate`):** `extractAudio` → optional `PaddleOcrSubtitleGateway` (when `enableHardcodedSubtitleOcr` is enabled) → `VadAsrEngine.transcribe` → `AsrSegmentRefiner.refine` → batched `OfflineLlamaTranslationEngine.translateBatch` → `TranslationQualityGuard.evaluate` → `AnchorTimeAligner.evaluateAll` → `ProjectStage.REVIEW_READY`.
3. **Review & Edit (`DubbingStudioScreen`):** Collapsible `StudioToolRail` (`Lời thoại`, `Giọng & Từ`, `Âm & AI`, `Phụ đề`), timeline scrub/zoom, inline editor with expandable speed slider & compact Audition/Merge/Mute icon actions, `VoicesAndDictSheet` (3-model voice picker, per-speaker profiles, glossary, pronunciation dict with JSON import/export), `AudioSettingsDialog` (mixing, GPU, OCR), `SubtitlesExportSheet` (lane toggle, `.SRT` mono/bilingual, export/share video or `.SRT`).
4. **Phase 2 (`runPhase2DubAndRemux`):** Optional `OVERFLOW` concise rewrite → per-voice rate calibration → `VietnameseTtsNormalizer` (`normalize` for Piper; `applyPronunciationRulesOnly` for VieNeu so `SeaViNormalizer` handles raw numbers/units/quotes cleanly) → `TtsEngine.synthesizeToWave` (honoring `ttsPackId` & `voiceKey`) → `AnchorTimeAligner.planFinalPlacement` → `timeStretchWav` → `mixDubbedTrack` → `remuxVideoWithAudio` + optional companion `.srt` (mono/bilingual) → `ProjectStage.COMPLETED`.

---

## 8. Test Suite Map (37 Kotlin test files + C++ host tests)
- `:app` — `DubbingPipelineServiceRobolectricTest.kt`, `NexoTransVAppRobolectricTest.kt`
- `:buildSrc` — `GitVersionValidatorTest.kt`
- `:core:model` — `EditModelsSerializationTest.kt`
- `:core:common` — `AnchorTimeAlignerTest.kt`, `AsrSegmentRefinerTest.kt`, `DictionaryJsonCodecTest.kt`, `MajorUpgradesTest.kt`, `Phase1TimelineSyncAndBatchTest.kt`, `TimelineMapperAndEditOpsTest.kt`, `TranslationQualityEvalTest.kt`, `VietnameseTtsNormalizerTest.kt`
- `:core:media` — `edit/Media3EffectFactoryTest.kt`, `MediaRemuxHelperTest.kt`, `PcmAudioResamplerTest.kt`, `RoutingVideoEditGatewayTest.kt`, `StreamingAudioEngineTest.kt`, `src/main/cpp/test/host_tests.cpp` *(host C++ tests via CMake/CTest; not executed in container lacking `cmake`/`g++`)*
- `:core:speech` — `PaddleOcrAndVoiceCatalogTest.kt`, `RemoteNativeGatewaysTest.kt` (incl. IPC `9–12`), `SpleeterStftProcessorTest.kt`, `vieneu/VieNeuTurboComponentsTest.kt`
- `:core:translate` — `OfflineLlamaTranslationEngineTest.kt`, `GeminiTranslationEngineTest.kt`, `KiloTranslationEngineTest.kt`
- `:core:ui` — `theme/SegmentVisualStateTest.kt`
- `:feature:models:impl` — `DefaultModelCatalogRepositoryTest.kt`, `DefaultModelCatalogTtsAndOcrTest.kt`, `ModelsScreenRobolectricTest.kt`
- `:feature:dubbing:impl` — `AsrPcmSanityTest.kt`, `CapCutUpgradesTest.kt`, `ClipToolEditRobolectricTest.kt`, `DefaultDubbingRepositoryBackgroundTest.kt`, `DubbingHomeRobolectricTest.kt`, `DubbingSpeedAndCoverTest.kt`, `DubbingStudioRobolectricTest.kt`, `E3OverlayEffectsRobolectricTest.kt`, `EditModeViewModelTest.kt`, `MultiTrackTimelineSubtitleTest.kt`, `NanoVoiceCloningFeatureTest.kt`, `Phase1EditorUpgradesTest.kt`, `SelectiveRetranslateTest.kt`, `StudioUiEditModeRobolectricTest.kt`, `SubtitleWorkflowRepositoryTest.kt`, `VoiceFavoritesTest.kt`, `WorkflowSetupTest.kt`
- `:feature:settings:impl` — `DataStoreSettingsRepositoryTest.kt`, `OnlineTranslationSettingsTest.kt`, `SettingsScreenRobolectricTest.kt`

---

## 9. Current State, Conventions & Gotchas
- **Verification Scope:** In this environment **do not build APKs** — run JVM unit tests and Robolectric tests only (`./gradlew :core:model:test :core:common:test :core:media:testDebugUnitTest :core:speech:testDebugUnitTest :core:translate:testDebugUnitTest :core:ui:testDebugUnitTest :feature:models:impl:testDebugUnitTest :feature:dubbing:impl:testDebugUnitTest :feature:settings:impl:testDebugUnitTest :app:testDebugUnitTest`).
- **VieNeu Integrity Rule:** Do **not** add or enforce SHA-256 checksums for VieNeu packs (`tts-vieneu-turbo-onnx-fp32`, `tts-vieneu-turbo-48k`).
- **Native Build Gate:** `:core:speech/build.gradle.kts` (`libnexo_tts.so`) and `:core:media/build.gradle.kts` (`libnexo_edit.so`) enable CMake/NDK only with `-PnexoEnableNativeBuild=true` (GitHub Actions `_reusable-android-build.yml`).
- **E0–E3 Video Edit & Native C++ Status:** Full native C++ edit engine (`libnexo_edit.so`: GLES3 compositor, LUT presets, transitions, multi-track audio mixer, thumb strip) and E1–E3 Studio features (cutting/assembly, speed/volume/crop/rotate/flip/freeze, text overlays, background music tracks, color filters & transitions, subtitle burn-in, and export mode/resolution/fps/hardware-gated `HEVC · Beta` with H.264 auto-fallback) are implemented and wired through `EditPlanBuilder` and `DubbingStudioScreen`.
- **Unwired Features:** Diarization remains unwired (`false` default, gateway `null`) until native IPC implementation is completed. Vocal separation is wired via Direct-ORT `SpleeterOnnxEngine` + `RemoteVocalSeparatorGateway`.
- **Signing & Namespaces:** Never modify `signingConfigs` / `buildTypes.*.signingConfig` in `app/build.gradle.kts`; never reintroduce `com.example`.
- **Robolectric SDK:** Keep `@Config(sdk = [36])` and `isIncludeAndroidResources = true` on Robolectric test modules.
- **Workflow Tag Isolation:** App release tags (`v*`, `beta-v*`) and CI workflow tags (`wf-v*`) are versioned separately.
