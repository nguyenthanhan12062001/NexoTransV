# NexoTransV Codebase Map

> Updated to reflect the full module tree, `:native` IPC architecture, native C++ engines, model catalog status, test suites, and recent translation/TTS/probe fixes.

---

## 1. Tech Stack, Toolchain & Versioning
- **Application / Package / Root Project:** `NexoTransV` / `com.nexo.transvideo` (from `settings.gradle.kts`, `app/build.gradle.kts`).
- **Android Toolchain (`gradle/libs.versions.toml`):**
  - AGP `9.1.1`, Gradle `9.3.1`, Kotlin `2.4.21` (built-in AGP Kotlin for Android modules), KSP `2.3.14`
  - JVM `11`, `minSdk = 24`, `compileSdk = 37`, `targetSdk = 37`
  - Compose BOM `2026.06.01`, Navigation Compose `2.8.9`, Activity Compose `1.10.1`, Lifecycle `2.8.7`
  - Coroutines `1.10.2`, `kotlinx-serialization-json` `1.8.1`, DataStore Preferences `1.1.7`
  - OkHttp `4.10.0`, Apache `commons-compress` `1.27.1` (safe `.tar.bz2` extraction with Zip-Slip checks)
  - Media3 `1.11.1` (`media3-exoplayer`, `media3-transformer`, `media3-ui`, `media3-common`)
- **UI & Architecture:** Jetpack Compose + Material 3 (`NexoTransVTheme`: `ThemeMode.SYSTEM`, `LIGHT`, `DARK`, KineMaster-inspired landscape studio), Navigation Compose (type-safe `@Serializable` routes), MVI (`StateFlow` + sealed events/effects), manual constructor DI via `AppContainer`, pure-Kotlin `:core:model` & `:core:common`.
- **Native Offline AI (`:core:speech`, built into `libnexo_tts.so` only when `-PnexoEnableNativeBuild=true`):**
  - C++17, CMake `3.22.1`, `ANDROID_STL=c++_shared`, 16 KB page-size alignment (`-Wl,-z,max-page-size=16384`).
  - `sherpa-onnx` `v1.12.10` (`NEXO_ENABLE_DIARIZATION=ON`, `NEXO_ENABLE_SOURCE_SEPARATION=OFF` pending `sherpa-onnx` v2.0.2+).
  - `onnxruntime` `v1.17.1` static lib (`arm64-v8a` / `x86_64`) for Direct-ORT Silero VAD & MOSS 48kHz codec decoder.
  - `llama.cpp` (rev `19cce6919992fdffd92e0ac152caaf1e2b8f254e`) with optional `GGML_VULKAN` (requires host `glslc`, Vulkan-Headers `v1.4.363`, SPIRV-Headers `vulkan-sdk-1.4.341.0`) and `GGML_CPU_KLEIDIAI` on `arm64-v8a`.
- **App Versioning (`/version.json`):**
  - `stable`: `2.0.3` (`versionCode = 10`, tag `v2.0.3`, draft)
  - `beta`: `2.1.0-beta.4` (`versionCode = 11`, tag `beta-v2.1.0-beta.4`, draft)
- **Testing (JVM-only in container):** JUnit `4.13.2`, `kotlinx-coroutines-test` `1.10.2`, Robolectric `4.16.1` (`@Config(sdk = [36])`), Compose UI Test.

---

## 2. Complete Module & File Map

### `:app`
- `app/build.gradle.kts` — Reads version from `version.json`; preserves `signingConfigs`.
- `app/src/main/AndroidManifest.xml` — `sensorLandscape`, `FileProvider`, `FOREGROUND_SERVICE_DATA_SYNC`, `WAKE_LOCK`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, `POST_NOTIFICATIONS`, and `:native` worker service declaration.
- `NexoTransVApp.kt` — `Application` hosting `AppContainer`.
- `AppContainer.kt` — Manual DI wiring: `dispatchers`, `applicationScope`, `RemoteNativeWorkerClient`, `RemoteHardwareProbeGateway`, `RemoteVadAsrEngine`, `RemoteLlmTranslationGateway`, `OfflineLlamaTranslationEngine`, `RemoteTtsEngine`, `AndroidMediaProcessor`, `DefaultModelCatalogRepository`, `DataStoreSettingsRepository`, `JsonProjectStorage`, `AndroidPipelineLifecycleNotifier`, `DefaultDubbingRepository` *(does **not** wire `vocalSeparator`, `diarizationGateway`, or `ocrGateway` — all 3 remain `null`)*.
- `MainActivity.kt` — Edge-to-edge host + `NexoTransVNavHost` wiring Home / Studio / Models / Settings.
- `service/DubbingPipelineService.kt` — `foregroundServiceType="dataSync"` service + `PARTIAL_WAKE_LOCK` + `AndroidPipelineLifecycleNotifier` (`nexo_pipeline_result` notification channel with live sentence snippets and `@drawable/ic_stat_nexotransv` small icon).
- `res/mipmap-*/ic_launcher*.png`, `res/mipmap-anydpi-v26/ic_launcher*.xml`, `res/drawable/ic_launcher_{background,foreground,monochrome}.xml` — Adaptive + 5-density PNG32 launcher icon suite (`nexotransv_brand_icon_1797663913648.jpg` on `#0F1217`) and monochrome themed silhouette.
- `ui/theme/{Color.kt, Theme.kt, Type.kt}` & `:core:ui` (`NexoBrandLogoBadge`, `NexoComponents.kt`, `NexoButtons.kt`, `NexoColors.kt`) — Dark + Light Material 3 palettes, bundled `plus_jakarta_sans.ttf` & `jetbrains_mono.ttf`, and shared cyan-to-violet NexoTransV brand mark.

### `:core:model` (pure Kotlin)
- `SourceLanguage.kt` — `SourceLanguage` enum (`zh` MVP-ready; `yue`, `en`, `ja`, `ko`, `th` expansion slots) with `code`, `displayNameVi`, `promptLanguageName`; `TargetLanguage.VIETNAMESE`.
- `DubbingModels.kt` — `TtsEngineKind` (`PIPER`, `VIENEU_TURBO`), `DurationFitStatus`, `SpeakerVoiceProfile`, `DubbingGlossaryEntry`, `DubSegment` (`needsReview`, `qualityNote`, `confidence`, `speakerLabel`), `DubbingAudioConfig` (`enableVocalSeparation = false`, `enableMultiSpeakerDiarization = false`, `enableHardcodedSubtitleOcr = false`), `ProjectStage`, `PipelinePhase`, `ProgressLogItem`, `PipelineProgress`, `DubbingProject`.
- `ModelPackModels.kt` — `ModelCategory`, `ModelFileSpec` (`sha256`, `expectedMinBytes`, `expectedExactBytes`, `extractedMarkerPath`), `ModelInstallState`, `ModelPack`, `ModelReadiness`, `HardwareCapability`.

### `:core:common` (pure Kotlin)
- `DispatcherProvider.kt` — Coroutine dispatcher abstraction (`DefaultDispatcherProvider`).
- `AnchorTimeAligner.kt` — Anchor-based drift-free timing evaluation, `computeAvailableSlotMs`, `computeSyllableBudget`, `computeCalibratedMsPerSyllable`, `planFinalPlacement`, `evaluateSegment`, `evaluateAll`.
- `AsrSegmentRefiner.kt` — Merges short fragmented cues (explicit continuation punctuation up to `mergeGapMs = 380ms`; unpunctuated cues `prevText.length >= 4` only when `gap <= 280ms`) and splits overly long cues at natural punctuation.
- `TranslationContextCodec.kt` — Encodes/strips `__CTX_META__:` headers (`MAX_SYL`, `PREV`, `NEXT`, `GLOSS`, `PRON`) and `__CONCISE__:` target prefix.
- `TranslationQualityGuard.kt` — Rule-based post-translation verifier returning `TranslationQualityReport(issues, confidence)`: flags blank/punctuation-only, context marker leaks, residual CJK (`containsCjk`), **untranslated English outputs** (`looksLikeUntranslatedEnglish`), repeated n-gram loops, abnormal length ratio, missing digits, and control chars.
- `VietnameseTtsNormalizer.kt` — Normalizes numbers, years, units, currencies, percentages, abbreviations, and spoken pauses before TTS.
- `SubtitleOcrAligner.kt` — Aligns ASR cues with optional OCR subtitle cues.
- `StreamingDubPipeline.kt` — Streaming dub pipeline helper primitives.
- `SrtExporter.kt` — Exports `List<DubSegment>` to UTF-8 `.srt`.

### `:core:media`
- `MediaContracts.kt` — `MediaProcessor`, `AudioTimelinePlacement`, `HardcodedSubtitleOcrGateway` contracts.
- `AndroidMediaProcessor.kt` — `MediaCodec` audio decode to 16kHz mono PCM + `original_mix.wav` + waveform peaks, `Media3 Transformer` / `MediaMuxer` remux, `MediaStore` Gallery export.
- `StreamingAudioEngine.kt` — WAV header read/write (`WavFileUtil`), `SonicAudioProcessor` pitch-preserving time-stretch, chunked streaming mixer with auto-ducking, RMS clip loudness normalization, and 15ms edge fades.
- `PcmAudioResampler.kt` — Linear/boxcar PCM resampler.
- `MediaRemuxHelper.kt` — Low-level muxing helpers with fallback logic.
- `LiveDubOverlayAudioProcessor.kt` — Live preview audio overlay processor.

### `:core:translate`
- `TranslationEngine.kt` — `TranslationBatchRequest`, `TranslationEngine`, `OfflineLlamaTranslationEngine` (chunks into batches of `10` with cumulative progress, attaches encoded `LineContext` + `__CONCISE__:` prefix, strips leaked context prefixes).

### `:core:speech`
- **Kotlin Contracts & Local Gateways:**
  - `SpeechContracts.kt` — `HardwareProbeGateway`, `VadAsrEngine`, `NativeLlmTranslationGateway`, `TtsEngine`, `VocalSeparatorGateway`, `SpeakerDiarizationGateway`, request/result DTOs.
  - `NativeHardwareProbeGateway.kt` — Parses `nativeProbeHardwareJson()`.
  - `NativeVadAsrEngine.kt` — Calls `nativeRunVadAsrJson()`.
  - `NativeLlmTranslationGatewayImpl.kt` — Calls `nativeTranslateBatch()` passing canonical `sourceLanguage.code`.
  - `NativeTtsEngine.kt` — Streams `nativeSynthesizeChunk()` float PCM chunks into a patched 16-bit mono WAV file; also houses `NativeLlamaTranslationGateway` (passing `sourceLanguage.code`).
  - `nativebridge/NativeNexoBridge.kt` — Singleton loading `libnexo_tts.so` and declaring all `external fun native*` JNI methods.
- **Process-Isolated IPC (`ipc/`):**
  - `NativeWorkerProtocol.kt` — Command/event constants & `@Serializable` payloads (`WorkerVadAsrPayload`, `WorkerTranslatePayload`, `WorkerTtsPayload`, etc.).
  - `NativeWorkerService.kt` — Bound service hosted in `android:process=":native"` executing hardware probe, VAD/ASR, translation, and TTS safely isolated from the UI process.
  - `RemoteNativeWorkerClient.kt` — Binder/Messenger client handling auto-rebind, request tracking, cancellation, and crash recovery.
  - `RemoteNativeGateways.kt` — `RemoteHardwareProbeGateway`, `RemoteVadAsrEngine`, `RemoteLlmTranslationGateway`, `RemoteTtsEngine`.
- **Native C++/CMake (`src/main/cpp/`):**
  - `CMakeLists.txt` — Fetches/caches deps (`nexo_download_with_retry`, `NEXO_DEPS_CACHE_DIR`), pre-caches `sherpa-onnx` sub-deps, patches `ggml-vulkan.cpp` dispatcher call, verifies `sherpa-onnx` `c-api.h` symbols.
  - `include/tts_engine.h` — Shared structs & engine factory declarations (incl. `releaseTranslatorCache()`).
  - `src/nexo_tts_jni.cpp` — All JNI entry points; UTF-16 <-> UTF-8 safe helpers; splits `clearTtsEngineLocked()` (keeps GGUF translator cached across consecutive translation batches) from `clearEngineLocked()` (frees both TTS & translator cache on ASR/TTS/diarization/separation/release).
  - `src/hardware_probe.cpp` — CPU big/little topology probe + Vulkan check verifying an actual GGML `GPU`/`IGPU` device via `ggml_backend_dev_count()`.
  - `src/sherpa_asr_engine.cpp` — Direct-ORT Silero VAD (v4/v5/v6) with adaptive energy VAD fallback + `sherpa-onnx` SenseVoice/Paraformer offline recognizer (`pcmStat.st_size < sampleRate` = 0.5s PCM16 check).
  - `src/llama_translator_engine.cpp` — Persistent cached GGUF session (`g_translator_cache` + `releaseTranslatorCache()`); detects `HY-MT1.5` / Hunyuan-MT models and applies **official concise HY-MT1.5 templates** (no English system prompt pollution); formats via `llama_chat_apply_template()`; normalizes language codes; context try order `{2048, 1024, 512}`; hybrid-first Vulkan offload plan; stop-marker & quote stripping; detects **CJK and English-only leaks** triggering a clean retry with no context header.
  - `src/sherpa_engine.cpp` — `sherpa-onnx` Piper VITS & Kokoro CPU TTS wrapper (requires valid `espeak-ng-data` with `phontab/phonindex/phondata/intonations` **or** non-empty `lexicon_file`).
  - `src/vieneu_engine.cpp` — `VieNeu-TTS Turbo 48kHz` (`llama.cpp` + ORT `MossCodecDecoder`); **falls back to CPU when Vulkan GPU is absent**; hybrid-first offload plan; UTF-8 codepoint-accurate `effectivePhonemeChars`; deterministic per-text FNV-1a RNG seed.
  - `src/sherpa_diarization_engine.cpp` — Pyannote segmentation + 3D-Speaker embedding diarization (compiled if `NEXO_ENABLE_DIARIZATION=ON`, not yet exposed over IPC).
  - `src/sherpa_source_separation_engine.cpp` — Spleeter 2-stems separation stub/impl (compiled off by default: `NEXO_ENABLE_SOURCE_SEPARATION=OFF`).
  - `src/tts_unavailable.cpp` — Fallback stub library for unsupported ABIs.

### `:feature:models:api` & `:feature:models:impl`
- `ModelsApi.kt` — `ModelsRoute`, `ResolvedPhase1Models`, `ModelCatalogRepository`.
- `ModelCatalogDefaults.kt` — Default catalog of 9 model packs (see Section 5).
- `DefaultModelCatalogRepository.kt` — OkHttp downloader with HTTP Range resume, HTML/JSON error-body rejection, size & SHA-256 verification, safe `.tar.bz2` extraction (`extractTarBz2Archive`), readiness tracking, and strict Piper `espeak-ng-data`/lexicon validation inside `resolveTtsModels()`.
- `ModelsViewModel.kt`, `ModelsScreen.kt` — 2-column landscape model manager UI.

### `:feature:dubbing:api` & `:feature:dubbing:impl`
- `DubbingApi.kt` — `DubbingHomeRoute`, `DubbingStudioRoute`, `DubbingRepository`, `PipelineLifecycleNotifier`, `NoOpPipelineLifecycleNotifier`.
- `JsonProjectStorage.kt` — Persists project JSON, waveform peaks, `AsrCheckpointData` (schema v2 + PCM byte count), `TranslationCheckpointData`, and `cache_translations.json` (content-hashed cache) using per-project locks (`lockFor(projectId)`) and UUID-suffixed atomic temp writes (`writeAtomic`).
- `DefaultDubbingRepository.kt` — Detached `applicationScope` 2-phase orchestrator + per-project `Mutex`-serialized mutators (`mutateProjectLocked` returning `Result<T>` safely without uncaught I/O crashes):
  - Phase 1: Audio extraction (with PCM plausibility check `isCachedAsrPcmPlausible`), optional stem/OCR/diarization hooks (skipped while gateways are `null`), VAD+ASR + `AsrSegmentRefiner`, context-aware batched translation with quality-gated cache/checkpoint loading & saving and clean-only `PREV=` chaining (prevents domino drift).
  - Phase 2: Context- & quality-guarded concise LLM rewrite for `OVERFLOW` lines, per-voice rate calibration, TTS caching, `AnchorTimeAligner.planFinalPlacement`, time-stretch, streaming mix/auto-ducking, MP4 remux, `.srt` export.
  - `previewSegmentTts`: honors per-speaker `SpeakerVoiceProfile` (`ttsEngineKind`, `speakerId`, `referenceAudioPath`) and Piper speed calculation.
  - Edit feedback loop: concise user edits auto-populate project glossary.
- `DubbingHomeViewModel.kt`, `DubbingHomeScreen.kt`, `BackgroundPermissionUtils.kt` — Source language selector, readiness check, Photo Picker / SAF import, recent projects, battery/notification permission card.
- `DubbingStudioViewModel.kt`, `DubbingStudioScreen.kt` — MVI studio state (`isSavingSegmentEdit`, `SaveSegmentEdit(..., closeEditSheet)`), `StudioCompletionSummary`, minimize-progress dock, non-blocking async snackbar collection, haptic triggers, ExoPlayer preview & A/B audio switch.
- `studio/SegmentInspector.kt` — Keyed inline segment editor (`key(active.id)`) with single-commit guard (`InlineCommitTracker`), Enter/IME Done/newline/focus-loss & `DisposableEffect` save triggers, speed/mute/audition/merge controls.
- `DubbingTimelineCanvas.kt` — Custom Compose Canvas waveform + segment blocks + scrub/zoom.
- `DubbingDialogs.kt` — `SegmentEditDialog` (`isSaving` double-tap guard, IME Done & hardware `Key.Enter` save while keeping Shift+Enter newline, speaker chip, mute, audition, merge) and `AudioSettingsDialog` (TTS engine, Auto-Ducking, GPU Vulkan, SRT export, volume & speed sliders; **dead-end toggles removed**).
- `SpeakerGlossaryDialog.kt` — Speaker voice profiles, pronoun pairs, and forced glossary editor.
- `PipelineProgressComponents.kt` — `ProcessingOverlay` (4-step stepper, equalizer Canvas, elapsed/ETA, live feed), `DockedProcessingBanner`, `CompletionSummaryBanner`.
- `DubbingUiText.kt` — Localized string mappings for errors/phases/languages.

### `:feature:settings:api` & `:feature:settings:impl`
- `SettingsApi.kt` — `SettingsRoute`, `ThemeMode`, `AppSettings`, `AppAboutInfo`, `SettingsRepository`.
- `DataStoreSettingsRepository.kt` — DataStore Preferences persistence + cache size/cleanup.
- `SettingsViewModel.kt`, `SettingsScreen.kt` — Theme, default language/TTS, GPU/ducking/SRT/speed defaults, cache cleanup, about info (`Nguyen Thanh An`).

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
| `MSG_TTS_SYNTHESIZE` | `4` | Client → `:native` | Synthesize single segment to WAV |
| `MSG_TTS_RELEASE` | `5` | Client → `:native` | Release cached TTS & translator engines |
| `MSG_CANCEL` | `6` | Client → `:native` | Cancel active request / native abort flag |
| `MSG_PROGRESS` | `101` | `:native` → Client | Progress fraction & message |
| `MSG_RESULT` | `102` | `:native` → Client | JSON-serialized result payload |
| `MSG_ERROR` | `103` | `:native` → Client | Error message + `isCancelled` flag |

*Note:* `nativeRunDiarizationJson` and `nativeSeparateStemsJson` exist in JNI (`NativeNexoBridge` / `nexo_tts_jni.cpp`) but are **not** yet mapped in `NativeWorkerProtocol` or `NativeWorkerService`.

---

## 4. JNI Surface (`NativeNexoBridge` ↔ `nexo_tts_jni.cpp`)
- `nativeProbeHardwareJson(): String` → JSON `HardwareInfo`
- `nativeBeginSession()` → clears `g_cancel_requested`
- `nativeInitModel(...)` → calls `clearEngineLocked()`, caches active TTS engine by file inode/size/mtime & config
- `nativeSynthesizeChunk(..., sink: NativeAudioSink): Int` → streams PCM float chunks (`0` ok, `1` cancelled, `-1` error)
- `nativeRunVadAsrJson(...)` → calls `clearEngineLocked()`, returns JSON segment array
- `nativeTranslateBatch(...)` → calls `clearTtsEngineLocked()` (**preserves translator GGUF cache across batches**), returns `String[]`
- `nativeRunDiarizationJson(...)` → calls `clearEngineLocked()`, returns speaker turns JSON *(unwired)*
- `nativeSeparateStemsJson(...)` → calls `clearEngineLocked()`, returns vocals/accompaniment JSON *(unwired; CMake off)*
- `nativeCancel()` / `nativeReleaseModel()` / `nativeActiveBackendName()` / `nativeLastError()`

---

## 5. Model Catalog (`ModelCatalogDefaults.kt`)

| Pack ID | Category | Files | Integrity | Status |
|---|---|---|---|---|
| `vad-silero-v5` | `VAD` | `silero_vad_v5.onnx` | exact bytes + SHA-256 | Active |
| `asr-sensevoice-multi` | `ASR` | `model.int8.onnx`, `tokens.txt` | SHA-256 (`tokens.txt` exact bytes) | Active |
| `mt-hymt-1.5-1.8b-q4` | `TRANSLATION` | `HY-MT1.5-1.8B-Q4_K_M.gguf` | SHA-256 | Active (primary) |
| `mt-qwen2.5-0.5b-q4` | `TRANSLATION` | `qwen2.5-0.5b-instruct-q4_k_m.gguf` | SHA-256 | Active (low-RAM) |
| `tts-piper-vi-vais1000` | `TTS` | `vi_VN-vais1000-medium.onnx`, `tokens.txt`, `espeak-ng-data.tar.bz2` | SHA-256 on onnx/tokens; marker `espeak-ng-data/phontab` | Active (fixed) |
| `tts-vieneu-turbo-48k` | `TTS` | `vieneu_turbo.gguf`, `moss_audio_tokenizer_nano_48k.onnx`, `voices_turbo.json` | min bytes only (**URLs unconfirmed**) | Active (CPU fallback fixed) |
| `sep-spleeter-2stems-fp16` | `VOCAL_SEPARATION` | `sherpa-onnx-spleeter-2stems-fp16.tar.bz2` | marker `vocals.onnx` | **Unwired** (`NEXO_ENABLE_SOURCE_SEPARATION=OFF`) |
| `diar-pyannote-3dspeaker` | `DIARIZATION` | `sherpa-onnx-pyannote-segmentation-3-0.tar.bz2`, `3dspeaker_...onnx` | marker `model.onnx` | **Unwired** (no IPC gateway) |
| `ocr-paddle-v4-zh` | `OCR` | `ch_PP-OCRv4_det_infer.onnx`, `ch_PP-OCRv4_rec_infer.onnx`, `ppocr_keys_v1.txt` | min bytes only | **Unwired** (no OCR engine) |

---

## 6. On-Disk Storage Layout
- `filesDir/offline_models/<packId>/...` — Downloaded & extracted offline model packs.
- `filesDir/nexo_projects/<projectId>/`
  - `project.json`, `waveform.json`
  - `audio/asr_16k_mono.pcm`, `audio/original_mix.wav`
  - `cache_translations.json` (content-hashed, quality-verified entries only)
  - ASR & translation checkpoint files (cleared on Phase 1 completion or invalid PCM)
  - `tts/seg_cache_<hash>.wav`, `tts/seg_<idx>_<hash>_aligned.wav`, `tts_audition_<segId>.wav`
  - `dubbed_mix.wav`, `NexoTransV_<projectId>.mp4`, `NexoTransV_<projectId>.srt`

---

## 7. End-to-End Runtime Flows
1. **Home Hub (`DubbingHomeScreen`):** Select `SourceLanguage` → check `ModelReadiness` (or download in `ModelsScreen`) → import `< 30 min` video via Photo Picker / SAF → open `DubbingStudioScreen`.
2. **Phase 1 (`runPhase1AnalyzeAndTranslate`):** `extractAudio` (with PCM plausibility guard) → `VadAsrEngine.transcribe` → `AsrSegmentRefiner.refine` → batched `OfflineLlamaTranslationEngine.translateBatch` (passing `sourceLanguage.code`, clean-only `PREV=`, glossary/pronouns, quality-gated cache/checkpoint) → `TranslationQualityGuard.evaluate` → `AnchorTimeAligner.evaluateAll` → `ProjectStage.REVIEW_READY`.
3. **Review & Edit (`DubbingStudioScreen`):** Timeline scrub/zoom, edit Vietnamese text (`SegmentEditDialog`, auto-learns short terms into glossary), select speaker/pronoun/glossary (`SpeakerGlossaryDialog`), single-line TTS audition (speaker-profile aware), merge/mute, audio settings (`AudioSettingsDialog`).
4. **Phase 2 (`runPhase2DubAndRemux`):** Optional context- & quality-guarded concise LLM pass for `OVERFLOW` lines → per-voice rate calibration → `TtsEngine.synthesizeToWave` (cached WAV) → `AnchorTimeAligner.planFinalPlacement` → `timeStretchWav` → `mixDubbedTrack` (streaming auto-ducking + RMS normalization + 15ms fades) → `remuxVideoWithAudio` + optional `.srt` → `ProjectStage.COMPLETED` → A/B preview, Gallery export, or Share.

---

## 8. Test Suite Map
- `:app` — `DubbingPipelineServiceRobolectricTest.kt`, `NexoTransVAppRobolectricTest.kt`
- `:buildSrc` — `GitVersionValidatorTest.kt`
- `:core:common` — `AnchorTimeAlignerTest.kt`, `AsrSegmentRefinerTest.kt`, `MajorUpgradesTest.kt`, `TranslationQualityEvalTest.kt`, `VietnameseTtsNormalizerTest.kt`
- `:core:media` — `MediaRemuxHelperTest.kt`, `PcmAudioResamplerTest.kt`, `StreamingAudioEngineTest.kt`
- `:core:speech` — `RemoteNativeGatewaysTest.kt`
- `:core:translate` — `OfflineLlamaTranslationEngineTest.kt`
- `:feature:models:impl` — `DefaultModelCatalogRepositoryTest.kt`, `ModelsScreenRobolectricTest.kt`
- `:feature:dubbing:impl` — `AsrPcmSanityTest.kt`, `DefaultDubbingRepositoryBackgroundTest.kt`, `DubbingHomeRobolectricTest.kt`, `DubbingStudioRobolectricTest.kt`
- `:feature:settings:impl` — `DataStoreSettingsRepositoryTest.kt`, `SettingsScreenRobolectricTest.kt`

---

## 9. Current State, Conventions & Gotchas
- **Verification Scope:** In this environment **do not build APKs** — run JVM unit tests and Robolectric tests only (`./gradlew :core:common:test :core:translate:test :core:speech:testDebugUnitTest :feature:models:impl:testDebugUnitTest :feature:dubbing:impl:testDebugUnitTest :app:testDebugUnitTest`).
- **Native Build Gate:** `:core:speech/build.gradle.kts` enables CMake/NDK only with `-PnexoEnableNativeBuild=true` (GitHub Actions `_reusable-android-build.yml`). C++ fixes (`llama_translator_engine.cpp`, `vieneu_engine.cpp`, `hardware_probe.cpp`, `nexo_tts_jni.cpp`, `sherpa_asr_engine.cpp`) must be compiled on CI or local NDK.
- **Model URL Verification:** `VieNeu-TTS Turbo` HuggingFace URLs lack SHA-256 checksums and exact byte counts — verify before shipping.
- **Unwired Features:** Vocal Separation, Diarization, and OCR remain disabled (`false` defaults, gateways `null`, UI toggles removed) until native IPC/OCR implementations are completed.
- **Signing & Namespaces:** Never modify `signingConfigs` / `buildTypes.*.signingConfig` in `app/build.gradle.kts`; never reintroduce `com.example`.
- **Robolectric SDK:** Keep `@Config(sdk = [36])` and `isIncludeAndroidResources = true` on Robolectric test modules.
- **Workflow Tag Isolation:** App release tags (`v*`, `beta-v*`) and CI workflow tags (`wf-v*`) are versioned separately.
