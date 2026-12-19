# NexoTransV Codebase Map

> Updated for `v2.0.8` (`versionCode = 20`) / `beta-v2.1.0-beta.9` (`versionCode = 21`) to reflect the full module tree, `:native` IPC architecture, VieNeu v3 Turbo & v3 Nano ONNX runtimes (incl. Nano-only voice cloning), Kilo Free keyless online provider + Gemini BYOK + Auto Smart routing + disabled Firebase AI Logic Beta scaffold, 4-stage Workflow Setup screen (`Thiết lập Quy trình`) with Built-in & Custom Saved Presets, long-press selective segment re-translation, Favorite Voices, PaddleOCR v4 integration, CapCut-style vertical timeline with subtitle pause & SRT export/import, JSON pronunciation dictionary, model catalog status, and test suites.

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
- **UI & Architecture:** Jetpack Compose + Material 3 (`NexoTransVTheme`: `ThemeMode.SYSTEM`, `LIGHT`, `DARK`, landscape immersive fullscreen with `displayCutout`), Navigation Compose (type-safe `@Serializable` routes), MVI (`StateFlow` + sealed events/effects), manual constructor DI via `AppContainer`, pure-Kotlin `:core:model` & `:core:common`.
- **Native Offline AI (`:core:speech`, built into `libnexo_tts.so` only when `-PnexoEnableNativeBuild=true`):**
  - C++17, CMake `3.22.1`, `ANDROID_STL=c++_shared`, 16 KB page-size alignment (`-Wl,-z,max-page-size=16384`).
  - `sherpa-onnx` `v1.12.10` (`NEXO_ENABLE_DIARIZATION=ON`, `NEXO_ENABLE_SOURCE_SEPARATION=OFF` pending `sherpa-onnx` v2.0.2+).
  - `onnxruntime` `v1.17.1` static lib (`arm64-v8a` / `x86_64`) for Direct-ORT Silero VAD, PaddleOCR PP-OCRv4, and VieNeu-TTS v3 Turbo / MOSS 48kHz codec decoder.
  - `llama.cpp` (rev `19cce6919992fdffd92e0ac152caaf1e2b8f254e`) with optional `GGML_VULKAN` (requires host `glslc`, Vulkan-Headers `v1.4.363`, SPIRV-Headers `vulkan-sdk-1.4.341.0`) and `GGML_CPU_KLEIDIAI` on `arm64-v8a`.
- **App Versioning (`/version.json`):**
  - `stable`: `2.0.8` (`versionCode = 20`, tag `v2.0.8`, draft)
  - `beta`: `2.1.0-beta.9` (`versionCode = 21`, `baseStableVersionCode = 20`, tag `beta-v2.1.0-beta.9`, draft)
- **Deferred Roadmap (`/beta.md`):** Hardcoded Vietnamese subtitle **burn-in** (`OverlayEffect` re-encode), secondary keyless fallback (`Pollinations / openai-fast`), advanced reasoning/ModelsDev metadata, and SSE streaming translation.
- **Testing (JVM-only in container):** JUnit `4.13.2`, `kotlinx-coroutines-test` `1.10.2`, Robolectric `4.16.1` (`@Config(sdk = [36])`), Compose UI Test.

---

## 2. Complete Module & File Map

### `:app`
- `app/build.gradle.kts` — Reads version from `version.json`; preserves `signingConfigs`.
- `app/src/main/AndroidManifest.xml` — `sensorLandscape`, `FileProvider`, `FOREGROUND_SERVICE_DATA_SYNC`, `WAKE_LOCK`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, `POST_NOTIFICATIONS`, and `:native` worker service declaration.
- `res/values-v28/themes.xml` — Sets `windowLayoutInDisplayCutoutMode=shortEdges` for edge-to-edge landscape fullscreen.
- `NexoTransVApp.kt` — `Application` hosting `AppContainer`.
- `AppContainer.kt` — Manual DI wiring: `dispatchers`, `applicationScope`, `DataStoreSettingsRepository`, `RemoteNativeWorkerClient`, `RemoteHardwareProbeGateway`, `RemoteVadAsrEngine`, `RemoteLlmTranslationGateway`, `OfflineLlamaTranslationEngine`, `OkHttpGeminiModelCatalogGateway`, `GeminiApiTranslationEngine`, `OkHttpKiloModelCatalogGateway`, `KiloApiTranslationEngine`, `RoutingTranslationEngine` (wired as `translationEngine` supporting Offline / Kilo Free / Gemini BYOK / Auto Smart), `RemoteTtsEngine`, `PaddleOcrSubtitleGateway` (wired as `ocrGateway`), `AndroidMediaProcessor`, `DefaultModelCatalogRepository`, `JsonProjectStorage`, `AndroidPipelineLifecycleNotifier`, `DefaultDubbingRepository` *(`vocalSeparator` and `diarizationGateway` remain unwired/`null`)*.
- `PaddleOcrSubtitleGateway.kt` — Implements `HardcodedSubtitleOcrGateway` using `MediaMetadataRetriever` frame sampling on the bottom subtitle band + `PaddleOcrOnnxEngine`.
- `MainActivity.kt` — Immersive fullscreen (`WindowCompat.setDecorFitsSystemWindows(window, false)`, `LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES`, `WindowInsetsControllerCompat` hiding status/nav bars with `BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE`) + `NexoTransVNavHost` wiring Home / Studio / WorkflowSetup / Models / Settings (passing `modelReadiness`, `onManageModels`, `onOpenWorkflowSetup`, `kiloModelCatalogGateway`, and `geminiModelCatalogGateway`).
- `service/DubbingPipelineService.kt` — `foregroundServiceType="dataSync"` service + `PARTIAL_WAKE_LOCK` + `AndroidPipelineLifecycleNotifier` (`nexo_pipeline_result` notification channel with live sentence snippets and `@drawable/ic_stat_nexotransv` small icon).
- `res/mipmap-*/ic_launcher*.png`, `res/mipmap-anydpi-v26/ic_launcher*.xml`, `res/drawable/ic_launcher_{background,foreground,monochrome}.xml` — Adaptive + 5-density PNG32 launcher icon suite and monochrome themed silhouette.
- `ui/theme/{Color.kt, Theme.kt, Type.kt}` — Dark + Light Material 3 palettes and bundled `plus_jakarta_sans.ttf` & `jetbrains_mono.ttf`.

### `:core:ui`
- `components/{NexoButtons.kt, NexoComponents.kt}` — Shared buttons, cards, top bar, rail item, and cyan-to-violet `NexoBrandLogoBadge`.
- `theme/{NexoColors.kt, NexoShapes.kt, SegmentVisualState.kt}` — Semantic studio color tokens, shapes, and segment status visual states.

### `:core:model` (pure Kotlin)
- `SourceLanguage.kt` — `SourceLanguage` enum (`zh` MVP-ready; `yue`, `en`, `ja`, `ko`, `th` expansion slots) with `code`, `displayNameVi`, `promptLanguageName`; `TargetLanguage.VIETNAMESE`.
- `DubbingModels.kt` — `TtsEngineKind` (`PIPER`, `VIENEU_TURBO`, `VIENEU_NANO`), `ClonedNanoVoiceInfo` (`id`, `name`, `gender`, `voiceKey = "clone:$id"`), `DurationFitStatus`, `SpeakerVoiceProfile` (`ttsPackId`, `voiceKey`), `DubbingGlossaryEntry`, `PronunciationDictEntry` (`id`, `source`, `replacement`, `caseSensitive`), `DubSegment` (`needsReview`, `qualityNote`, `confidence`, `speakerLabel`, `speedOverride`), `DubbingAudioConfig` (`ttsPackId`, `speakerId`, `voiceKey`, `exportSrt`, `exportSrtBilingual`, `enableVocalSeparation`, `enableMultiSpeakerDiarization`, `enableHardcodedSubtitleOcr`, `autoTranslateAfterExtract`), `SubtitleLane`, `ProjectStage`, `PipelinePhase`, `ProgressLogItem`, `PipelineProgress`, `DubbingProject`.
- `ModelPackModels.kt` — `ModelCategory`, `ModelFileSpec` (`sha256`, `expectedMinBytes`, `expectedExactBytes`, `extractedMarkerPath`, `extractedRequiredPaths`), `ModelInstallState`, `ModelPack`, `ModelReadiness`, `HardwareCapability`.
- `TranslationModels.kt` — `TranslationProvider` (`OFFLINE_LLAMA`, `KILO_FREE`, `GEMINI_API`, `AUTO_SMART`, `FIREBASE_AI_LOGIC`), `TranslationStylePreset` (`NATURAL`, `STORYTELLING`, `HISTORICAL`, `DRAMATIC`, `FORMAL`, `CUSTOM`), `OnlineGeminiModelOption`, `OnlineKiloModelOption`, `OnlineTranslationConfig` (incl. `kiloModelId`, `kiloCatalogSource`, `kiloCatalogUpdatedAtEpochMs`, `cachedKiloModels`; no secrets).
- `WorkflowModels.kt` — `WorkflowStageId`, `WorkflowTranslationMode` (`ONLINE`, `OFFLINE`, `AUTO_SMART`), `WorkflowOnlineProvider` (`KILO_FREE`, `GEMINI_API`), `WorkflowPresetConfig`, `SavedWorkflowPreset`, `BuiltInWorkflowPresets` (4 1-tap built-in workflow presets).

### `:core:common` (pure Kotlin)
- `DispatcherProvider.kt` — Coroutine dispatcher abstraction (`DefaultDispatcherProvider`).
- `AnchorTimeAligner.kt` — Anchor-based drift-free timing evaluation, `computeAvailableSlotMs`, `computeSyllableBudget`, `computeCalibratedMsPerSyllable`, `planFinalPlacement`, `evaluateSegment`, `evaluateAll`.
- `AsrSegmentRefiner.kt` — Merges short fragmented cues and splits overly long cues at natural punctuation.
- `DictionaryJsonCodec.kt` — Pure-Kotlin JSON codec for importing/exporting TTS pronunciation dictionaries matching `nexotts_pronunciation_dict.json` (`id`, `source`, `replacement`, `caseSensitive?`) and translation glossaries (`sourceTerm`, `targetTerm`), with `decodeAuto`, `mergePronunciationDict`, and `mergeGlossary`.
- `TranslationContextCodec.kt` — Encodes/strips `__CTX_META__:` headers (`MAX_SYL`, `PREV`, `NEXT`, `GLOSS`, `PRON`) and `__CONCISE__:` target prefix.
- `TranslationQualityGuard.kt` — Rule-based post-translation verifier returning `TranslationQualityReport(issues, confidence)` (flags blank/punctuation-only, marker leaks, residual CJK, untranslated English, repeated loops, abnormal length ratio, missing digits, control chars).
- `VietnameseTtsNormalizer.kt` — Applies custom `PronunciationDictEntry` rules (`applyPronunciationRulesOnly`, longest-match first, Unicode boundaries, preserving `<en>`/`<|emotion_k|>`) for VieNeu, plus full number/year/unit/currency/percentage/abbreviation expansion (`normalize`) for Piper without altering subtitle text.
- `SubtitleOcrAligner.kt` — Aligns ASR cues with OCR subtitle cues.
- `StreamingDubPipeline.kt` — Streaming dub pipeline helper primitives.
- `SrtExporter.kt` — Exports `List<DubSegment>` to UTF-8 monolingual or bilingual `.srt`.

### `:core:media`
- `MediaContracts.kt` — `MediaProcessor` (incl. `exportSrtToGallery`), `AudioTimelinePlacement`, `HardcodedSubtitleOcrGateway` contracts.
- `AndroidMediaProcessor.kt` — `MediaCodec` audio decode to 16kHz mono PCM + `original_mix.wav` + waveform peaks, `Media3 Transformer` / `MediaMuxer` remux, `MediaStore` Gallery export for `.mp4` and `.srt` (`Movies/NexoTransV/`).
- `StreamingAudioEngine.kt` — WAV header read/write (`WavFileUtil`), `SonicAudioProcessor` pitch-preserving time-stretch, chunked streaming mixer with auto-ducking, RMS clip loudness normalization, and 15ms edge fades.
- `PcmAudioResampler.kt` — Linear/boxcar PCM resampler.
- `MediaRemuxHelper.kt` — Low-level muxing helpers with fallback logic.
- `LiveDubOverlayAudioProcessor.kt` — Real-time ExoPlayer preview audio overlay processor.

### `:core:translate`
- `TranslationEngine.kt` — `TranslationBatchRequest` (with optional `providerOverride`, `customInstruction`, `surroundingContextBefore`, `surroundingContextAfter`), `TranslationEngine`, `OfflineLlamaTranslationEngine` (batches of `10` with cumulative progress, encoded `LineContext` + `__CONCISE__:` prefix, context leak stripping).
- `GeminiModelCatalogClient.kt` — `GeminiModelCatalogGateway` & `OkHttpGeminiModelCatalogGateway` (`GET /v1beta/models?pageSize=200` with `x-goog-api-key` header) filtering & ranking free-tier-friendly `generateContent` text models.
- `GeminiApiTranslationEngine.kt` — Online Gemini REST translation engine (`POST /v1beta/models/{modelId}:generateContent`) with Vietnamese dubbing `systemInstruction`, style presets + custom/one-off instructions, structured JSON `responseSchema`, Gemma compatibility fallback, sliding 4-line context window, missing-ID single retry, and transient backoff.
- `KiloFreeLimit.kt` — Classifies Kilo HTTP 429 and HTTP 200 in-body error envelopes (`error`, `choices[0].error`, `finish_reason == "error"`) into non-retryable quota exhaustion (`kilo_free_quota_exhausted`) vs transient rate limits (`kilo_free_rate_limited`), recursively parses nested `metadata`/`details` `retry_after_seconds` + decimal/RFC-1123 `Retry-After`, and computes progressive backoff (`2s..20s`, capped `30s`).
- `KiloModelCatalogClient.kt` — `KiloCatalogSync` (5-min TTL staleness check), `KiloModelCatalogGateway` (incl. `fetchFreeModelsIfStale`), & `OkHttpKiloModelCatalogGateway` (`GET https://api.kilo.ai/api/gateway/models`, keyless / strips auth headers, `Mutex`-deduplicated refresh, strict `isFree == true`, excludes non-text models, ranks `kilo-auto/free` first, `sanitizeKiloModelId`).
- `KiloApiTranslationEngine.kt` — Keyless OpenAI-compatible translation engine (`POST https://api.kilo.ai/api/gateway/chat/completions`), reuses `GeminiApiTranslationEngine.buildDubbingSystemPrompt`, sends `reasoning: { effort: "none" }` for explicit Kilo models (omitted for `kilo-auto/*`, auto-retries without on HTTP 400), handles HTTP 200 in-body errors + multipart `message.content` arrays, full 6-step transient 429 retry budget, HTTP 408 timeout retries, and HTTP 404/410 retired-model auto-sanitization fallback to `kilo-auto/free`.
- `RoutingTranslationEngine.kt` — Routes translation batches across `OFFLINE_LLAMA`, `KILO_FREE`, `GEMINI_API`, `AUTO_SMART` (Gemini if keyed → Kilo Free keyless → Offline GGUF), and rejects `FIREBASE_AI_LOGIC` (disabled Beta scaffold).

### `:core:speech`
- **Kotlin Contracts & Engines:**
  - `SpeechContracts.kt` — `HardwareProbeGateway`, `VadAsrEngine`, `NativeLlmTranslationGateway`, `TtsEngine` (incl. `enrollNanoClonedVoice`), `VocalSeparatorGateway`, `SpeakerDiarizationGateway`, `TtsSynthesizeRequest` (with `voiceKey`, `cloningDir`), `NanoVoiceCloneRequest`, `OcrModelPaths`, request/result DTOs.
  - `NativeHardwareProbeGateway.kt` — Parses `nativeProbeHardwareJson()`.
  - `NativeVadAsrEngine.kt` — Calls `nativeRunVadAsrJson()`.
  - `NativeLlmTranslationGatewayImpl.kt` — Calls `nativeTranslateBatch()` passing canonical `sourceLanguage.code`.
  - `NativeTtsEngine.kt` — Streams `nativeSynthesizeChunk()` float PCM chunks into a patched 16-bit mono WAV file; delegates VieNeu Turbo & VieNeu Nano (incl. `enrollNanoClonedVoice`) to pure-Kotlin ONNX synthesizers; also houses `NativeLlamaTranslationGateway`.
  - `PaddleOcrOnnxEngine.kt` — Pure-Kotlin ONNX Runtime PaddleOCR PP-OCRv4 engine (`DBNet` detection + `CRNN` CTC recognition) + `PaddleOcrHelpers` (CTC greedy decode, connected-component box extraction, frame luminance diff deduplication, cue merging).
  - `TtsVoiceCatalog.kt` — Unified Vietnamese voice catalog exposing all TTS model families: `tts-piper-vi-vais1000` (1 voice), `tts-piper-vi-vivos-x-low` (65 voices, ID 0–64), `tts-vieneu-nano-onnx` (11 named 24 kHz Flow-Matching presets + Nano-only cloned voices), and `tts-vieneu-turbo-onnx-fp32` / `tts-vieneu-turbo-48k` (25 named presets via `VieNeuVoiceStore`).
  - `nativebridge/NativeNexoBridge.kt` — Singleton loading `libnexo_tts.so` and declaring all `external fun native*` JNI methods.
- **Process-Isolated IPC (`ipc/`):**
  - `NativeWorkerProtocol.kt` — Command/event constants & `@Serializable` payloads (incl. `voiceKey`, `cloningDir`, `MSG_ENROLL_NANO_VOICE`).
  - `NativeWorkerService.kt` — Bound service hosted in `android:process=":native"` executing hardware probe, VAD/ASR, translation, TTS (forwarding `voiceKey` / `cloningDir`), and Nano voice cloning enrollment (`MSG_ENROLL_NANO_VOICE`).
  - `RemoteNativeWorkerClient.kt` — Binder/Messenger client handling auto-rebind, request tracking, cancellation, and crash recovery.
  - `RemoteNativeGateways.kt` — `RemoteHardwareProbeGateway`, `RemoteVadAsrEngine`, `RemoteLlmTranslationGateway`, `RemoteTtsEngine` (incl. `enrollNanoClonedVoice`).
- **Pure-Kotlin VieNeu-TTS v3 Turbo & v3 Nano ONNX Stack (`vieneu/`):**
  - `VieNeuTurboOnnxEngine.kt`, `VieNeuTurboSynthesizer.kt`, `VieNeuTurboTokenizer.kt`, `VieNeuNanoOnnxEngine.kt`, `VieNeuNanoSynthesizer.kt` (preset + `clone:<id>` synthesis & offline enrollment), `AudioReferenceDecoder.kt` (pure-Kotlin WAV + MediaCodec audio decoder), `VieNeuVoiceStore.kt` (preset loading + Nano clone JSON store/rename/delete), `MossCodecRunner.kt`, `OnnxDenoiserRunner.kt`, `AudioPostProcessor.kt`, `VieNeuAudioDsp.kt`, `VieNeuChunker.kt`, `VieNeuTurboUtils.kt`, `VieNeuTypes.kt`, `NpzArchive.kt`
  - Vietnamese G2P / normalization: `SeaG2pMarkdown.kt`, `SeaG2pPhonemizer.kt`, `SeaG2pPuncNorm.kt`, `SeaViDateTime.kt`, `SeaViMisc.kt`, `SeaViNormalizer.kt`, `SeaViTechnical.kt`, `SeaViUnits.kt`, `SeapPhonemeDict.kt`, `ViNormalizerResources.kt`, `ViNumberWords.kt`.
- **Native C++/CMake (`src/main/cpp/`):**
  - `CMakeLists.txt` — Fetches/caches deps, pre-caches `sherpa-onnx` sub-deps, patches `ggml-vulkan.cpp`, verifies `sherpa-onnx` `c-api.h` symbols.
  - `include/tts_engine.h`, `src/nexo_tts_jni.cpp`, `src/hardware_probe.cpp`, `src/sherpa_asr_engine.cpp`, `src/llama_translator_engine.cpp`, `src/sherpa_engine.cpp`, `src/vieneu_engine.cpp`, `src/sherpa_diarization_engine.cpp`, `src/sherpa_source_separation_engine.cpp`, `src/tts_unavailable.cpp`.

### `:feature:models:api` & `:feature:models:impl`
- `ModelsApi.kt` — `ModelsRoute`, `ResolvedPhase1Models`, `ModelCatalogRepository` (incl. `resolvePhase1Models(sourceLanguage, requireOfflineTranslation)`, `resolveTtsModels(preferredKind, preferredPackId)`, and `resolveOcrModels()`).
- `ModelCatalogDefaults.kt` — Default catalog of 11 model packs (see Section 5).
- `DefaultModelCatalogRepository.kt` — OkHttp downloader with HTTP Range resume, HTML/JSON error-body rejection, size & optional SHA-256 verification (skipped for VieNeu packs), safe `.tar.bz2` extraction, optional offline translator resolution when Gemini Online is active, pack-aware TTS resolution, and OCR model resolution.
- `ModelsViewModel.kt`, `ModelsScreen.kt` — 2-column landscape model manager UI.

### `:feature:dubbing:api` & `:feature:dubbing:impl`
- `DubbingApi.kt` — `DubbingHomeRoute`, `DubbingStudioRoute`, `WorkflowSetupRoute(projectId)`, `DubbingRepository` (incl. `retranslateSegments`, `pronunciationDict`, `nanoClonedVoices`, `enrollNanoClonedVoice`, `renameNanoClonedVoice`, `deleteNanoClonedVoice`, `updatePronunciationDict`, `exportSrtToDevice`), `PipelineLifecycleNotifier`, `NoOpPipelineLifecycleNotifier`.
- `JsonProjectStorage.kt` — Persists project JSON, waveform peaks, ASR/translation checkpoints, and `cache_translations.json` using per-project locks and atomic temp writes.
- `DefaultDubbingRepository.kt` — Detached `applicationScope` 2-phase orchestrator:
  - Persists global `nexo_pronunciation_dict.json` and Nano-only cloned voices in `filesDir/vieneu_nano_clones/` (`enrollNanoClonedVoice` / `renameNanoClonedVoice` / `deleteNanoClonedVoice`); forwards `cloningDir` in preview & Phase 2 TTS calls.
  - Resolves per-speaker & default `ttsPackId` / `voiceKey` (included in TTS cache key).
  - Phase 1 supports Kilo Free keyless, Gemini BYOK, and Auto Smart online translation without requiring an offline GGUF translator pack, plus optional `PaddleOcrSubtitleGateway` when `enableHardcodedSubtitleOcr` is enabled; saves companion `.srt` (mono/bilingual) and supports standalone `exportSrtToDevice`.
  - Supports `retranslateSegments(projectId, segmentIds, providerOverride, customInstruction)` to selectively re-translate only chosen subtitle segments while preserving surrounding segments as read-only context.
  - Phase 2 handles `OVERFLOW` concise rewrite, per-voice rate calibration, TTS caching, `AnchorTimeAligner`, time-stretch, streaming auto-ducking mix, MP4 remux, and `.srt` export.
- `DubbingHomeViewModel.kt`, `DubbingHomeScreen.kt`, `home/{ProjectCard.kt, PermissionCard.kt}`, `BackgroundPermissionUtils.kt` — Simplified clean Home (brand mark, New Project, Import from Files/SAF, Workflow Setup entry, Recent Projects grid, Settings icon, optional permission card; `displayCutout` insets).
- `DubbingStudioViewModel.kt`, `DubbingStudioScreen.kt` — MVI studio state (`StudioSheetTab`: `VOICES_DICT`, `AUDIO_AI`, `SUBTITLES_EXPORT`; `selectedSegmentIdsForRetranslate`, `isMultiSelectMode`, `activeTranslationProvider`, `hasGeminiApiKey`, `quotaNotice: TranslationQuotaNotice?`, `isRailCollapsed`, `installedTtsPackIds`, `nanoClonedVoices`, `isCloningNanoVoice`, `ocrModelInstalled`, `pronunciationDict`, `ShareGeneratedSrt` effect), `BackHandler` exiting multi-select before closing Studio, floating `QuotaExhaustedBanner` with quick Workflow Setup switch & retry on Kilo quota/429 errors, floating rail expand button when collapsed, ExoPlayer live dub overlay preview, `displayCutout` fullscreen insets.
- `workflow/WorkflowSetupViewModel.kt`, `workflow/WorkflowSetupScreen.kt`, `workflow/WorkflowStage1And4Content.kt`, `workflow/WorkflowStage2TranslationContent.kt`, `workflow/WorkflowStage3VoiceContent.kt` — 4-stage landscape Workflow Setup screen (`Thiết lập Quy trình`) with silent 5-min TTL Kilo catalog auto-refresh & model sanitization, Built-in + Custom Saved Workflow Presets (`StudioRightSheet` save/manage/rename/delete), Stage 2 3-option expandable accordion (`Online` / `Offline` / `Tự động thông minh` + Smart Auto switch), Stage 3 per-model expandable accordion (Piper / VieNeu Nano + cloned voices / VieNeu Turbo + per-model tuning), and live Preflight check footer.
- `studio/StudioTopBar.kt` — Minimal bar: Back · title+meta · Workflow Setup quick button · compact `MoreVert` menu (re-translate, save/share video, share `.srt`) · 1 primary CTA.
- `studio/StudioToolRail.kt` — Collapsible left rail (`studio_rail_toggle_button`) with 4 tabs (`Lời thoại`, `Giọng & Từ`, `Âm & AI`, `Phụ đề`).
- `studio/VoicePickerSection.kt` — Multi-model voice picker (installed pack tabs, fallback engine chips, search box, gender/region filters for VieNeu, 0–64 grid for VIVOS, VieNeu Nano-only voice cloning card, Clone badge + Rename/Delete actions on cloned Nano voices, missing-pack Models Hub banner).
- `studio/sheets/StudioRightSheet.kt` — Shared right side sheet container with `displayCutout` padding.
- `studio/sheets/VoicesAndDictSheet.kt` — Unified 3-tab sheet (`Mặc định`, `Nhân vật`, `Phát âm`) with model-aware `VoiceTuningCard`, SAF `OpenDocument("audio/*")` Nano voice cloning flow + Name/Rename/Delete dialogs, cached speaker preview icons, and SAF JSON import/export (`Merge`/`Replace`).
- `studio/sheets/SubtitlesExportSheet.kt` — Subtitle lane toggle, companion `.SRT` & bilingual switches, deferred burn-in note (`beta.md`), Save Video, Export `.SRT` Only, Share Video, Share `.SRT`.
- `studio/SegmentInspector.kt` — Keyed inline segment editor, `TtsVoiceCatalog` voice label resolution, inline expandable speed slider, review filter chips & `combinedClickable` long-press multi-select with `MultiSelectActionBar` in `AllSegmentsList`, and compact `48.dp` icon action bar (Audition / Merge / Mute).
- `studio/RetranslateSelectedDialog.kt` — Confirmation dialog for selective re-translation with provider override chips (`Default` / `Kilo Free` / `Gemini Online` / `Offline GGUF`) and optional one-off instruction input.
- `studio/timeline/MultiTrackTimeline.kt` — CapCut-style vertically scrollable multi-track timeline with pinned clear buttons, `84.dp` header column, long-press clip multi-select + selection outlines, scrub/zoom, and stronger dividers.
- `studio/{TransportBar.kt, VideoPreviewPane.kt}`, `StudioFormatUtils.kt` — Playback controls and video preview with live subtitle & A/B audio switch.
- `DubbingDialogs.kt` — `SegmentEditDialog` and focused `AudioSettingsDialog` (audio mixing + GPU Vulkan + PaddleOCR v4 toggle with installed status & download link).
- `SpeakerGlossaryDialog.kt` — *(Legacy; superseded by `studio/sheets/VoicesAndDictSheet.kt`.)*
- `PipelineProgressComponents.kt` — `ProcessingOverlay` (4-step stepper, equalizer Canvas, elapsed/ETA, live feed), `DockedProcessingBanner`, `CompletionSummaryBanner`, `QuotaExhaustedBanner`.
- `DubbingUiText.kt` — Localized string mappings for errors/phases/languages.

### `:feature:settings:api` & `:feature:settings:impl`
- `SettingsApi.kt` — `SettingsRoute`, `ThemeMode`, `AppLanguageMode`, `AppSettings` (incl. `onlineTranslation`, `hasGeminiApiKey`, `savedWorkflowPresets`, `activeWorkflowPresetId`), `AppAboutInfo`, `SettingsRepository` (incl. encrypted Gemini API key, Kilo Free model/catalog, online style methods, full `DubbingAudioConfig` save, and custom workflow preset CRUD/apply).
- `AndroidKeystoreSecretCipher.kt` — AES-256-GCM encryption via `AndroidKeyStore` (with app-private fallback in JVM/Robolectric tests) for protecting user Gemini API keys at rest.
- `DataStoreSettingsRepository.kt` — DataStore Preferences persistence (incl. encrypted `gemini_api_key_enc_v1`, cached Gemini & Kilo Free models JSON, style presets & custom instruction, full `VoiceTuningParams` & audio config, and custom `savedWorkflowPresets` JSON) + cache size/cleanup.
- `OnlineTranslationSettingsCard.kt` — Online Models sub-section UI: 4-provider selector (`Offline`, `Kilo Free`, `Gemini API`, `Tự động`), Kilo Free keyless model refresh & dropdown, Gemini BYOK key input + Save & Load Free Models + dynamic dropdown, style preset `FilterChip`s & custom style note, offline fallback switch, and disabled greyed-out Firebase AI Logic `Beta` card.
- `SettingsViewModel.kt`, `SettingsScreen.kt` — Workflow Setup entry card, theme, app language, **grouped Offline & Online Models card**, default source language/TTS/speed/GPU/ducking/SRT/bilingual-SRT, permissions, cache cleanup, about info (`Nguyen Thanh An`), `displayCutout` insets.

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
| `sep-spleeter-2stems-fp16` | `VOCAL_SEPARATION` | `sherpa-onnx-spleeter-2stems-fp16.tar.bz2` | markers `vocals.fp16.onnx`, `accompaniment.fp16.onnx` | **Unwired** (`NEXO_ENABLE_SOURCE_SEPARATION=OFF`) |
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
1. **Home Hub (`DubbingHomeScreen`):** Import `< 30 min` video via Photo Picker / SAF → manage recent projects → open `DubbingStudioScreen` or `SettingsScreen` (where Source Language & Models Hub live).
2. **Phase 1 (`runPhase1AnalyzeAndTranslate`):** `extractAudio` → optional `PaddleOcrSubtitleGateway` (when `enableHardcodedSubtitleOcr` is enabled) → `VadAsrEngine.transcribe` → `AsrSegmentRefiner.refine` → batched `OfflineLlamaTranslationEngine.translateBatch` → `TranslationQualityGuard.evaluate` → `AnchorTimeAligner.evaluateAll` → `ProjectStage.REVIEW_READY`.
3. **Review & Edit (`DubbingStudioScreen`):** Collapsible `StudioToolRail` (`Lời thoại`, `Giọng & Từ`, `Âm & AI`, `Phụ đề`), timeline scrub/zoom, inline editor with expandable speed slider & compact Audition/Merge/Mute icon actions, `VoicesAndDictSheet` (3-model voice picker, per-speaker profiles, glossary, pronunciation dict with JSON import/export), `AudioSettingsDialog` (mixing, GPU, OCR), `SubtitlesExportSheet` (lane toggle, `.SRT` mono/bilingual, export/share video or `.SRT`).
4. **Phase 2 (`runPhase2DubAndRemux`):** Optional `OVERFLOW` concise rewrite → per-voice rate calibration → `VietnameseTtsNormalizer` (`normalize` for Piper; `applyPronunciationRulesOnly` for VieNeu so `SeaViNormalizer` handles raw numbers/units/quotes cleanly) → `TtsEngine.synthesizeToWave` (honoring `ttsPackId` & `voiceKey`) → `AnchorTimeAligner.planFinalPlacement` → `timeStretchWav` → `mixDubbedTrack` → `remuxVideoWithAudio` + optional companion `.srt` (mono/bilingual) → `ProjectStage.COMPLETED`.

---

## 8. Test Suite Map (29 test files)
- `:app` — `DubbingPipelineServiceRobolectricTest.kt`, `NexoTransVAppRobolectricTest.kt`
- `:buildSrc` — `GitVersionValidatorTest.kt`
- `:core:common` — `AnchorTimeAlignerTest.kt`, `AsrSegmentRefinerTest.kt`, `DictionaryJsonCodecTest.kt`, `MajorUpgradesTest.kt`, `TranslationQualityEvalTest.kt`, `VietnameseTtsNormalizerTest.kt`
- `:core:media` — `MediaRemuxHelperTest.kt`, `PcmAudioResamplerTest.kt`, `StreamingAudioEngineTest.kt`
- `:core:speech` — `PaddleOcrAndVoiceCatalogTest.kt`, `RemoteNativeGatewaysTest.kt`, `vieneu/VieNeuTurboComponentsTest.kt`
- `:core:translate` — `OfflineLlamaTranslationEngineTest.kt`, `GeminiTranslationEngineTest.kt`, `KiloTranslationEngineTest.kt`
- `:core:ui` — `theme/SegmentVisualStateTest.kt`
- `:feature:models:impl` — `DefaultModelCatalogRepositoryTest.kt`, `DefaultModelCatalogTtsAndOcrTest.kt`, `ModelsScreenRobolectricTest.kt`
- `:feature:dubbing:impl` — `AsrPcmSanityTest.kt`, `DefaultDubbingRepositoryBackgroundTest.kt`, `DubbingHomeRobolectricTest.kt`, `DubbingSpeedAndCoverTest.kt`, `DubbingStudioRobolectricTest.kt`, `MultiTrackTimelineSubtitleTest.kt`, `NanoVoiceCloningFeatureTest.kt`, `SelectiveRetranslateTest.kt`, `SubtitleWorkflowRepositoryTest.kt`, `VoiceFavoritesTest.kt`, `WorkflowSetupTest.kt`
- `:feature:settings:impl` — `DataStoreSettingsRepositoryTest.kt`, `OnlineTranslationSettingsTest.kt`, `SettingsScreenRobolectricTest.kt`

---

## 9. Current State, Conventions & Gotchas
- **Verification Scope:** In this environment **do not build APKs** — run JVM unit tests and Robolectric tests only (`./gradlew :core:common:test :core:media:testDebugUnitTest :core:speech:testDebugUnitTest :core:translate:testDebugUnitTest :core:ui:testDebugUnitTest :feature:models:impl:testDebugUnitTest :feature:dubbing:impl:testDebugUnitTest :feature:settings:impl:testDebugUnitTest :app:testDebugUnitTest`).
- **VieNeu Integrity Rule:** Do **not** add or enforce SHA-256 checksums for VieNeu packs (`tts-vieneu-turbo-onnx-fp32`, `tts-vieneu-turbo-48k`).
- **Native Build Gate:** `:core:speech/build.gradle.kts` enables CMake/NDK only with `-PnexoEnableNativeBuild=true` (GitHub Actions `_reusable-android-build.yml`).
- **Deferred Feature:** Hardcoded subtitle burn-in onto video frames is tracked in `/beta.md`.
- **Unwired Features:** Vocal Separation and Diarization remain unwired (`false` defaults, gateways `null`) until native IPC implementations are completed.
- **Signing & Namespaces:** Never modify `signingConfigs` / `buildTypes.*.signingConfig` in `app/build.gradle.kts`; never reintroduce `com.example`.
- **Robolectric SDK:** Keep `@Config(sdk = [36])` and `isIncludeAndroidResources = true` on Robolectric test modules.
- **Workflow Tag Isolation:** App release tags (`v*`, `beta-v*`) and CI workflow tags (`wf-v*`) are versioned separately.
