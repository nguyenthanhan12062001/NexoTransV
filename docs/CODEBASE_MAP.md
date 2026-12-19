# NexoTransV Codebase Map

## 1. Tech Stack & Build
- **Application Name / Package / ID:** `NexoTransV` / `com.nexo.transvideo`
- **Android Toolchain:** AGP `9.1.1`, Gradle `9.3.1`, Kotlin `2.4.21` (built-in AGP Kotlin for Android modules), JVM `11`, `minSdk = 24`, `compileSdk = 37`, `targetSdk = 37`.
- **UI & Architecture:** Jetpack Compose + Material 3 (`NexoTransVTheme` supporting `ThemeMode.SYSTEM`, `LIGHT`, and `DARK` KineMaster-inspired landscape studio), Navigation Compose (type-safe `@Serializable` routes), MVI (`StateFlow` + sealed `UiEvent` + `Channel` `Effect`), manual constructor DI via `AppContainer`, pure-Kotlin `:core:model` & `:core:common`.
- **Media & Native Offline AI:**
  - `androidx.media3:{media3-exoplayer, media3-transformer, media3-ui, media3-common}:1.11.1` (`SonicAudioProcessor` pitch-preserving stretch, `Transformer` `Composition` remux).
  - Native C++20/C++17 library `libnexo_tts.so` (`:core:speech`, built via CMake/NDK on GitHub Actions when `-PnexoEnableNativeBuild=true`): `sherpa-onnx` (`v1.12.10`: Silero VAD + SenseVoice/Paraformer ASR + Piper VITS TTS + optional speaker diarization; offline source separation disabled by default until `sherpa-onnx` v2.0.2+ with verified ORT ABI), `llama.cpp` (rev `19cce69`: Vulkan/CPU GGUF offline translation `HY-MT1.5-1.8B` / `Qwen2.5-0.5B` & `VieNeu-TTS-Turbo` 48kHz), `hardware_probe.cpp`.
- **Testing (JVM-only in container):** JUnit 4, `kotlinx-coroutines-test`, Robolectric `4.16.1` (`@Config(sdk = [36])`), Compose UI Test.

## 2. Module & Folder Map
- `:app` — Application shell (`NexoTransVApp`, `AppContainer`, `MainActivity`, `NexoTransVNavHost`, `service/DubbingPipelineService`), theme (`Color.kt` dark + light palettes, `Type.kt`, `Theme.kt`), bundled fonts (`plus_jakarta_sans.ttf`, `jetbrains_mono.ttf`), custom adaptive icon, `AndroidManifest.xml` (`sensorLandscape`, `FileProvider`, `FOREGROUND_SERVICE_DATA_SYNC`, `WAKE_LOCK`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, `POST_NOTIFICATIONS`), `app/build.gradle.kts` (reads `versionCode`/`versionName` from `version.json`, preserves `signingConfigs`).
- `:core:model` — Pure Kotlin domain models: `SourceLanguage` (extensible `zh` MVP + `yue/en/ja/ko/th` slots), `TargetLanguage.VIETNAMESE`, `DubbingProject`, `DubSegment` (`needsReview`, `qualityNote`, `confidence`), `SpeakerVoiceProfile` (`pronounPair`), `DubbingAudioConfig`, `TtsEngineKind`, `DurationFitStatus`, `ProjectStage`, `PipelineProgress`, `ModelPack`, `ModelReadiness`, `HardwareCapability`, `AppError`.
- `:core:common` — Pure Kotlin utilities: `DispatcherProvider`, `AnchorTimeAligner` (anchor-based drift-free slot evaluation, lead-silence borrowing & placement), `AsrSegmentRefiner` (clause merging & silence splitting), `TranslationContextCodec` (`PREV`/`GLOSS`/`PRON`/`STYLE=concise`), `TranslationQualityGuard` (rule-based verifier + confidence scoring), `VietnameseTtsNormalizer` (numbers/units/currencies/abbreviations/pauses), `SubtitleOcrAligner`, `SrtExporter`.
- `:core:speech` — Native JNI wrapper (`NativeNexoBridge`), `SpeechContracts.kt`, `NativeHardwareProbeGateway`, `NativeVadAsrEngine`, `NativeLlmTranslationGatewayImpl`, `NativeTtsEngine`, plus C++/CMake sources under `core/speech/src/main/cpp/` (includes `llama_translator_engine.cpp` repeat penalties, few-shot prompt, degenerate-output detection & retry).
- `:core:media` — `MediaProcessor`, `StreamingAudioEngine` (WAV header utils, Media3 `SonicAudioProcessor` time-stretch, streaming chunked auto-ducking mixer with RMS clip loudness normalization & 15ms fades), `AndroidMediaProcessor` (MediaCodec 16kHz downsample + waveform peaks, Media3 `Transformer` remux, `MediaStore` Gallery export).
- `:core:translate` — `TranslationEngine`, `OfflineLlamaTranslationEngine` (batched chunked LLM translation wrapper over `NativeLlmTranslationGateway`).
- `:feature:models:api` & `:feature:models:impl` — `ModelsRoute`, `ModelCatalogRepository`, `ModelCatalogDefaults`, `DefaultModelCatalogRepository` (OkHttp download/resume-temp/delete/readiness), `ModelsViewModel`, `ModelsScreen` (2-column landscape manager).
- `:feature:dubbing:api` & `:feature:dubbing:impl` — `DubbingHomeRoute`, `DubbingStudioRoute`, `DubbingRepository`, `PipelineLifecycleNotifier`, `JsonProjectStorage` (incl. `cache_translations.json` content-hashed translation cache), `DefaultDubbingRepository` (2-phase pipeline orchestrator on detached `applicationScope` with per-voice rate calibration & edit-glossary feedback), `BackgroundPermissionUtils`, `DubbingHomeViewModel`, `DubbingHomeScreen` (header Settings shortcut + Battery Optimization & Notification card), `DubbingStudioViewModel`, `DubbingTimelineCanvas`, `DubbingDialogs`, `SpeakerGlossaryDialog` (speaker pronoun pairs & glossary), `DubbingStudioScreen` (review warning indicator).
- `:feature:settings:api` & `:feature:settings:impl` — `SettingsRoute`, `ThemeMode` (`SYSTEM`/`LIGHT`/`DARK`), `AppSettings`, `AppAboutInfo` (`Nguyen Thanh An` + app description), `SettingsRepository`, `DataStoreSettingsRepository` (DataStore Preferences + cache cleanup), `SettingsViewModel`, `SettingsScreen`.
- `/buildSrc` — Build-time versioning & changelog tooling: `VersionManifest.kt`, `GitVersionValidator.kt`, `ChangelogGenerator.kt`, `SimpleJson.kt`.
- `/.github/` — Independent CI/CD & workflow lifecycle governance: `.github/workflow-version.json`, `.github/scripts/{validate_workflows.py, rollback_workflow.sh, generate_provenance.py}`, `.github/workflows/{_reusable-android-build.yml, ci.yml, workflow-governance.yml, build-apk.yml, release-beta.yml, release-stable.yml}`.

## 3. Entry Points & Core Flows
1. **Home Hub (`DubbingHomeScreen`):** User selects `SourceLanguage`, verifies `ModelReadiness` (or opens `ModelsScreen`), picks a `< 30 min` video via Photo Picker / SAF, or opens a saved draft in `DubbingStudioScreen`.
2. **Phase 1 — Analyze & Translate (`DefaultDubbingRepository.runPhase1AnalyzeAndTranslate`):** `MediaProcessor.extractAudio` (16kHz mono PCM + original WAV + waveform peaks) -> `VadAsrEngine.transcribe` -> `TranslationEngine.translateBatch` -> `AnchorTimeAligner.evaluateAll` -> stops at `ProjectStage.REVIEW_READY`.
3. **Translation Review & Edit (`DubbingStudioScreen` + `DubbingTimelineCanvas` + `DubbingDialogs`):** User scrubs/zooms timeline, inspects Chinese vs Vietnamese text, edits Vietnamese lines (`SegmentEditDialog`), auditions single-line TTS, mutes/merges segments, and adjusts mixer settings (`AudioSettingsDialog`).
4. **Phase 2 — Dub & Remux (`DefaultDubbingRepository.runPhase2DubAndRemux`):** `TtsEngine.synthesizeToWave` per active segment -> `AnchorTimeAligner.planFinalPlacement` -> `MediaProcessor.timeStretchWav` -> `MediaProcessor.mixDubbedTrack` (streaming auto-ducking) -> `MediaProcessor.remuxVideoWithAudio` + optional `.srt` -> `ProjectStage.COMPLETED` -> A/B preview, `MediaStore` Gallery export, or `FileProvider` Share.
5. **App & Workflow Lifecycle:**
   - App releases read `/version.json` (`stable` and `beta` channels independent; monotonic `versionCode`; validated against full Git history/tags by `./gradlew validateVersionManifest`; changelogs via `./gradlew generateChangelog`).
   - CI/CD workflow changes are versioned in `/.github/workflow-version.json`, validated by `validate_workflows.py --strict-pinning`, tagged separately (`wf-vX.Y.Z`), traced via `provenance.json`, and rolled back cleanly via `rollback_workflow.sh`.

## 4. Key Contracts & Interfaces
- `DubbingRepository`: `projects`, `observeProject`, `observeProgress`, `observeWaveform`, `createProjectFromVideo`, `runPhase1AnalyzeAndTranslate`, `updateSegment`, `mergeWithNextSegment`, `previewSegmentTts`, `updateAudioConfig`, `runPhase2DubAndRemux`, `exportToGallery`, `deleteProject`, `cancelActivePipeline`.
- `SettingsRepository`: `settings` (`StateFlow<AppSettings>`), `setThemeMode`, `setDefaultSourceLanguage`, `setDefaultTtsEngine`, `setUseGpuIfAvailable`, `setAutoDucking`, `setExportSrt`, `setMaxSpeedCap`, `resetDefaults`, `getCacheSizeBytes`, `clearCache`.
- `PipelineLifecycleNotifier` / `AndroidPipelineLifecycleNotifier` / `DubbingPipelineService`: manages `foregroundServiceType="dataSync"` + `PARTIAL_WAKE_LOCK` during Phase 1/Phase 2 execution on `AppContainer.applicationScope` and posts `nexo_pipeline_result` notifications on success or failure.
- `ModelCatalogRepository`: `modelPacks`, `readiness`, `hardwareCapability`, `downloadPack`, `cancelDownload`, `deletePack`, `resolvePhase1Models`, `resolveTtsModels`.
- `MediaProcessor`, `VadAsrEngine`, `TranslationEngine`, `TtsEngine`, `HardwareProbeGateway`, `NativeLlmTranslationGateway`: pure `Result<T>` boundary contracts.
- `NativeNexoBridge`: JNI methods mapped in `core/speech/src/main/cpp/src/nexo_tts_jni.cpp` (`Java_com_nexo_transvideo_nativebridge_NativeNexoBridge_*`).

## 5. Current State
- All Kotlin/Compose modules, C++/CMake scaffolding, custom launcher icon, `version.json`, `buildSrc` Git validator/changelog tasks, and GitHub Actions workflows/governance scripts are implemented.
- Verified locally via JVM unit tests, Compose Robolectric tests (`@Config(sdk = [36])`), and `validate_workflows.py --strict-pinning`.
- Full native NDK C++ compilation (`-PnexoEnableNativeBuild=true`) and signed release APK builds are deferred to GitHub Actions runners (`_reusable-android-build.yml`) — CMake uses `nexo_download_with_retry` (180s timeout, 4 retries, shared `NEXO_DEPS_CACHE_DIR` / CI `~/.cache/nexo-cmake-deps` cache) and pre-caches `sherpa-onnx` CMake sub-dependencies (`kaldifst`, `openfst`, etc.) before `add_subdirectory`; `vulkan_headers`/`spirv_headers` omit strict `URL_HASH` to prevent CI checksum mismatch errors.
- HuggingFace/GitHub model URLs in `ModelCatalogDefaults.kt` are best-effort defaults and should be verified before shipping (`(unconfirmed)`).

## 6. Conventions & Gotchas
- **Never** leave `com.example` anywhere in the codebase.
- **Never** modify `signingConfigs` (`release`/`debugConfig`) or `buildTypes.*.signingConfig` in `app/build.gradle.kts`.
- **Robolectric SDK:** Keep `@Config(sdk = [36])` and `testOptions { unitTests { isIncludeAndroidResources = true } }` on modules running Robolectric Compose tests.
- **Native Build Gate:** `:core:speech/build.gradle.kts` enables `externalNativeBuild` only when `-PnexoEnableNativeBuild=true` is passed (used in CI).
- **Workflow Tag Isolation:** App tags (`v*`, `beta-v*`) and Workflow tags (`wf-v*`) are strictly separated.
