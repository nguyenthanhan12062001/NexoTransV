# NexoTransV — Task Tracker (Theo `updateandfixbug__1__4f04c947.md`)

> File này dùng để theo dõi tiến độ các đợt sửa lỗi và nâng cấp tránh mất ngữ cảnh. Xong mỗi hạng mục/đợt thì cập nhật `[x]` và ghi chú file/test đã chạy.

---

## Đợt 1 — Chặn mất dữ liệu và mất tiếng `[DONE]`
- [x] **B08** — Ghi `project.json` an toàn (`JsonProjectStorage.kt`: `FileOutputStream` + `fd.sync()`, ghi đè nguyên tử không xóa trước, giữ `project.json.bak`, tự phục hồi khi `project.json` hỏng, ghi nhận `lastCorruptProjects`, thêm `restoreProjectFromBackup`)
- [x] **B02** — `canUsePassthrough()` trong `timeline_math.h/.cpp` & `video_timeline_renderer.cpp`: đảo sang whitelist đầy đủ (`mode`/`codec`/`container`/`burnInSubtitles`/`audioWavOverridePath`/`dubWavPath`/collections/canvas/fps/resolution/`maxHeight`/mọi trường `ClipSpec`); thêm `probeSourceVideoFormat()`; `FAST_REMUX` bị từ chối trả rõ `Status::Unsupported`; thêm 24 case table-driven trong `host_tests.cpp` *(kiểm tra tĩnh brace/paren OK; chưa biên dịch/chạy C++ vì container không có `cmake`/`g++`)*
- [x] **B04** — `EditOps.split()` rẽ nhánh đúng theo `reversed` (`leftTlDur`/`rightTlDur` theo timeline trước khi kiểm tra `minClipMs`, map vùng nguồn đúng chiều đảo ngược)
- [x] **B05** — `EditOps.split()` chia & dời gốc cả 6 danh sách keyframe (nội suy tại điểm cắt + bảo toàn `HOLD`/easing), fade in/out, animation in/out, `transitionIn`, cắt `speedCurve` đúng tỉ lệ (bake 16 mẫu khi `smoothSlowMo = true`); áp dụng tương tự cho `trimStart`/`trimEnd`
- [x] **B03** — Tách `TimelineDubMixHelper.kt`; `DubbingProjectManager.saveProjectEdit()` & `invalidateDerivedMediaArtifacts()` không còn xóa `vocalsStemPath`/`accompanimentStemPath`/`stems/*`; `exportEditedVideoOnly()` dựng lại mix giọng lồng từ WAV từng câu theo timeline hiện tại (fallback `dubbed_mix.wav` cũ khi không có WAV câu)
- [x] **B09** — `Phase2DubRemuxRunner` dùng chung `TimelineDubMixHelper.mixTimelineWithDub()`: khi timeline có chỉnh sửa âm thanh thì gọi `videoEditGateway.renderAudio()` tạo nền `audio/timeline_mix.wav` trước khi mix giọng lồng; chữ ký `dubbed_mix.sig` kèm `rev=<editRevision>` và `tlBase=<bool>`
- [x] Cập nhật `docs/CODEBASE_MAP.md` & chạy toàn bộ JVM + Robolectric test

*Ghi chú phạm vi Đợt 1:* Đã xử lý kèm phần giữ `stems/*` khi sửa của B14; phần tách invalidation đầy đủ của B14 vẫn nằm ở Đợt 3. Các hạng mục Đợt 2–4 chưa triển khai trong đợt này.

---

## Đợt 2 — Xuất đúng `[DONE]`
- [x] **B01** — Native `ClipSpec` (`edit_plan.h/.cpp`) bổ sung `posX`, `posY`, `scale`, `transformRotationDeg`, `keyframesX/Y/Scale/Rotation/Opacity` + `animIn/animOut/animLoop`; `anim_eval.h/.cpp` thêm `ClipVisualTransform` / `evalClipVisualTransform(...)`; `frame_compositor.h/.cpp` & `video_timeline_renderer.cpp` áp dụng vào `drawQuadOes`
- [x] **B10** — Native `edit_plan.h/.cpp` parse & validate `MusicTrackSpec.trimOffsetUs` (`>= 0`) và `audioEffect`; `dsp/audio_fx.h/.cpp` thêm `applyAudioEffectPreset(...)` khớp 6 preset của `AudioFxUtil.kt`; `audio_timeline_renderer.cpp` cắt đúng `[startUs, endUs)` ở `decodeAudioRange()`, decode phần trim nhạc nền và áp dụng `applyAudioEffectPreset()`
- [x] **B07** — Native `EffectSpec` giữ `enabled`, `clipId`, `intensityKeyframes` trong `edit_plan.h/.cpp`; `anim_eval.h/.cpp` thêm `collectActiveEffects(...)` (tối đa 4 hiệu ứng chồng nhau theo thứ tự); `frame_compositor.h/.cpp` & `video_timeline_renderer.cpp` truyền mảng 4 slot (`uEffIds[4]`, `uEffInts`, `uEffTimes`) vào `kOesFragmentShader`
- [x] **B06** — Đồng bộ quy tắc chồng lấp chuyển cảnh (`0` ở clip 0, `min(prev/2, cur/2, 2000ms)` hoặc `0` nếu `< 100ms`) trong `TimelineMapper.kt`, `TimelineSyncOps.kt`, `EditOps.kt`, `Media3VideoEditEngine.kt` (cả audio crossfade `sin(p*PI/2)` & `expectedVideoUs`), `timeline_math.h/.cpp`, `dsp/audio_fx.cpp` (`mixClipWithOverlapCrossfade`), `audio_timeline_renderer.cpp`; `frame_compositor.h/.cpp` thêm dual-FBO (`fromFbo_`/`toFbo_`) + `kTransitionFragmentShader` (23 `TransitionKind`) + vẽ overlay lên trên sau khi trộn; `video_timeline_renderer.cpp` dùng 2 decoder/SurfaceTexture ping-pong (tự hạ cấp về `fromTex_` nếu codec lỗi mở decoder thứ 2); sửa `KeyframeNative` declaration order trong `edit_plan.h` & bổ sung test trong `host_tests.cpp` / 3 file JVM test Đợt 2

---

## Đợt 3 — Độ bền & Tính năng thiếu `[DONE]`
- [x] **B11** — `WavStreamWriter` trong `dsp/wav_io.h/.cpp` & streaming mix từng khúc 4 giây trong `audio_timeline_renderer.cpp` (tránh cấp phát toàn bộ PCM timeline trong RAM) + `testWavStreamWriter()` trong `host_tests.cpp`
- [x] **B12** — Chuẩn hóa lan truyền lỗi giải mã/mở audio thay vì im lặng thành công trong `MediaPcmDecoder.kt`, `Media3VideoEditEngine.kt`, `Media3MusicTrackMixer.kt`, `audio_timeline_renderer.cpp` (chỉ cho phép im lặng ở clip mute / freeze / volume 0 không keyframe / nguồn ảnh `image/*` / video container chỉ có track hình hợp lệ)
- [x] **B13** — Tuần tự hóa mutation chỉnh sửa bất đồng bộ qua hàng đợi FIFO `Channel` trong `DubbingStudioEditHandler.kt` và `DubbingStudioPhase1Handler.kt`
- [x] **B14** — Bảo toàn stem đã tách (`stems/*`, `vocalsStemPath`, `accompanimentStemPath`) và phân tầng `invalidateDerivedMediaArtifacts(..., invalidateAudioMix)` (metadata-only như marker/cover/exportConfig không xóa outputVideo hay mix/TTS; chỉ sửa hình ảnh giữ nguyên mix âm thanh; đồng thời kiểm tra `nextSources != baselineSources`)
- [x] **M02** — Chuyển `exportEditedVideoOnly` sang `backgroundScope` via `launchOrAwaitPipeline(projectId, PipelineJobPhase.VIDEO_EXPORT)`, phát `PipelineLifecycleNotifier`, ủy quyền `cancelActivePipeline` → `videoEditGateway?.cancel()`, giữ nguyên stage hợp lệ (`COMPLETED`/`REVIEW_READY`/`CREATED`) khi hủy, và khôi phục `isExportingEditedVideo` trong `DubbingStudioViewModel.kt`
- [x] **M01** — Hỗ trợ nguồn ảnh `MediaSourceKind.IMAGE` đầu-cuối (`EditModels.kt`: `DEFAULT_IMAGE_DURATION_MS = 3_000L`, `MAX_IMAGE_CLIP_DURATION_MS = 300_000L`; `AndroidMediaProcessor.kt`: đọc metadata ảnh + EXIF orientation & extract thumbnail; `DubbingProjectManager` / `DubbingStudioEditHandler` / `EditPlanBuilder` / `ProjectSchemaMigrator`; `StudioPlayerSync.kt` ExoPlayer image playback; `Media3VideoEditEngine.kt` & `timeline_math.cpp` / `video_timeline_renderer.cpp` GL static-image upload + tắt passthrough; `host_tests.cpp`: `testImageSourcePassthroughDisabled()`)

---

## Đợt 4A — Công khai năng lực, Color Grading & Tách module `[DONE]`
- [x] **M04** — Ẩn nút `smoothSlowMo` (optical flow chưa có ở engine) khỏi UI mặc định trong `ColorGradingPanel.kt`, giữ tương thích dữ liệu/serialization và chỉ hiện ghi chú + nút tắt cho clip cũ đang bật `smoothSlowMo = true`
- [x] **M05** — Thêm UI **Bánh xe màu 3 vùng (Shadows/Midtones/Highlights)** và **Đường cong sáng (Tone Curves Luma/R/G/B)** trong `ColorGradingWheelsCurves.kt` (`BASIC`/`WHEELS`/`CURVES` tabs) + đồng bộ shader giữa preview (`DynamicStudioGlEffect.kt`, `ToneCurveLut.kt`, `Media3EffectFactory.kt`) và C++ GLES3 export (`lut_loader.h/.cpp`, `frame_compositor.h/.cpp`, `host_tests.cpp:testToneCurveLut()`)
- [x] **M06** — Khai báo năng lực engine (`EditEngineCapabilities.kt` / `ExportCapabilityReport`) phân biệt Native vs Media3 fallback và hiển thị hộp thoại cảnh báo trước khi xuất (`StudioOverlaysHost.kt` + `DubbingStudioContract.kt` / `DubbingStudioViewModel.kt` / `DubbingStudioEditHandler.kt`)
- [x] **M08** — Tách nhỏ `DubbingStudioEditHandler.kt` (`1,716 -> 926` dòng, tách ra `DubbingStudioOverlayMusicHandler.kt` `414` dòng và `DubbingStudioLayerEffectsHandler.kt` `473` dòng) và `MultiTrackTimeline.kt` (`1,051 -> 799` dòng, tách ra `TimelineTrackRows.kt` `294` dòng) mà không đổi hành vi hay `testTag`

## Đợt 5 — Thao tác Timeline trực tiếp chuẩn CapCut `[DONE]`
- [x] **Zoom động & Thước thích ứng** — `TimelineMapper` mở rộng dải zoom `2..480 px/sec` (`minPxPerSec`, `clampZoomPxPerSec`) và `rulerStepMs()` tự điều chỉnh `0.2s..60s` theo mật độ pixel; `DubbingStudioViewModel.ChangeZoom` dùng `clampZoomPxPerSec`
- [x] **Trim Video chính xác cho Reverse & Speed Curve** — `VideoClipLane.kt` ánh xạ cạnh kéo trái/phải qua `mapEdgeDeltaToSourceMs()` + `SpeedCurveMapper` (clip đảo ngược `reversed = true` hoán đổi cạnh `srcEndMs`/`srcStartMs`), neo delta từ mốc bắt đầu để không trôi; `DubbingStudioEditHandler.handlePreviewTrimEnd` mở rộng fallback tối đa
- [x] **Kéo-di chuyển & Trim trực tiếp có hít từ tính** — `EditOps` thêm `moveOverlay`, `trimOverlay`, `trimAudioTrackStart` (dời `trimOffsetMs`, kẹp `sourceDurationMs`, xóa `anchor`, dịch/cắt keyframe), `moveEffectClip`, `trimEffectClip`; thêm `InteractiveLaneBlocks.kt` (`computeLaneSnapMs`, `SelectedLaneBlockControls` với tay cầm `40.dp`, snap ~8dp, rung haptic, vạch dẫn hướng, `isLeftEdge` phân biệt trái/phải)
- [x] **Effects VFX Lane & Preview/Commit nguyên tử** — `E3OverlayLanes.kt` dùng `BoxWithConstraints` (tọa độ chuẩn ngay khung hình 1, không nhảy từ `900f`), gắn controls vào Text/Music và thêm `EffectsLaneCanvas` (`timeline_lane_effects`, sắc tím Electric Violet `#7C5CFF`); `MultiTrackTimeline.kt` hiển thị track Hiệu ứng; `DubbingStudioContract`/`ViewModel`/`OverlayMusicHandler`/`LayerEffectsHandler`/`EditHandler` hỗ trợ preview mượt và 1 bước Undo/Redo nguyên tử
- [x] **Sửa kèm test** — `EditFakeDubbingRepository.restoreEditSnapshot` chuyển tiếp đủ trường (`tracks`, `markers`, `effectClips`, `mainTrackMagnet`, `coverFrameMs`, `subtitleTextStyle`) khớp với `DubbingApi.kt`

## Đợt 4B — Kiến trúc lõi & Trước khi phát hành `[PENDING]`
- [ ] **P01–P05** — Engine xem trước có đồng hồ timeline riêng, decoder theo lớp, dùng chung compositor & audio mixer với khâu xuất
- [x] **M03** — Hỗ trợ đầy đủ Lớp phủ (Overlay) kiểu CapCut (`BITMAP`, `PIP_VIDEO`, `ADJUSTMENT`, `TEXT`, `STICKER`): xếp lớp `zIndex` (Lên/Xuống), chuyển đổi hai chiều `Track chính ↔ Lớp phủ` (`demoteClipToOverlay` / `promoteOverlayToMainTrack`), mixer âm thanh & compositor GLES3 C++ (`kMaxConcurrentPip = 2`, `adjFbo_`), preview WYSIWYG (`PipOverlayPreviewSlot` + `DynamicStudioGlEffect`), `OverlayToolsPanel` phong cách Studio Bento, và hiển thị phân lớp màu trên timeline đa track
- [ ] **M07** — Khi phát hành Play Store: bỏ quyền đọc media rộng, quay về Photo Picker (xem `chuyphathanh.md` §5)
- [ ] **Gap tự do trên Video track chính** — Chưa giả lập vì cần đổi đồng bộ `TimelineMapper`, `EditPlanBuilder` và compositor C++ end-to-end

---

## Đợt 7 — Nexo Export Studio & Nâng phiên bản (`v2.4.0` / `2.5.0-beta.1`) `[DONE]`
- [x] **Nexo Video Export Screen** — Tạo `studio/export/{NexoExportEstimator,NexoExportVisualComponents,NexoVideoExportScreen}.kt`: thiết kế Studio Bento (Dark Slate `#0D1017`/`#161B26`/`#1D2433` & Light `#F4F6FB`/`#FFFFFF`, viền mảnh `1.dp`, màu nhấn Cyan–Electric Violet `#7C5CFF` & Teal `#2DD4BF`), Hero Card `24.dp` kèm ước tính dung lượng/bitrate (`NexoExportEstimator`), `EditEngineCapabilities` readiness card, lưới Bento 2 cột (`Mẫu nền tảng`, `Độ phân giải & FPS`, `Codec & Định dạng`, `Chế độ & Phụ đề`), monitor tiến trình kết xuất + thu nhỏ/hủy, và panel hoàn tất lưu Thư viện/chia sẻ; nối vào `StudioOverlaysHost.kt`, `DubbingStudioScreen.kt`, `VideoEditorScreenLayout.kt`, `DubbingPortraitLayout.kt`, `SubtitlesExportSheet.kt`, và thêm `NexoVideoExportScreenTest.kt`
- [x] **Nâng phiên bản (`version.json`)** — Tăng `stable` lên `2.4.0` (`versionCode = 42`, tag `v2.4.0`) và `beta` lên `2.5.0-beta.1` (`versionCode = 43`, `baseStableVersionCode = 42`, tag `beta-v2.5.0-beta.1`, tách biệt hoàn toàn prefix với stable); cập nhật `NexoTransVAppRobolectricTest.kt` và `docs/CODEBASE_MAP.md`

---

## Nhật ký kiểm chứng
- **Đợt 1 (2026-12-20):**
  - 10/11 module Gradle PASS 100% ở lượt chạy đầy đủ (`:buildSrc:test`, `:core:model:test`, `:core:common:test`, `:core:media:testDebugUnitTest`, `:core:speech:testDebugUnitTest`, `:core:translate:testDebugUnitTest`, `:core:ui:testDebugUnitTest`, `:feature:models:impl:testDebugUnitTest`, `:feature:settings:impl:testDebugUnitTest`, `:app:testDebugUnitTest`).
  - `:feature:dubbing:impl:testDebugUnitTest`: lượt đầy đủ 72/73 PASS (1 lỗi do test fake `FakeModelCatalogRepository` ở `b09`); đã thay fake trong `Batch1StorageAndAudioMixTest.kt` và chạy lại `Batch1StorageAndAudioMixTest` → **4/4 PASS** (`BUILD SUCCESSFUL in 30s`).
  - C++ host test (`core/media/src/main/cpp/test/host_tests.cpp` — 24 case `testCanUsePassthrough()`): kiểm tra tĩnh brace/paren 6 file C++ đạt `0/0`; **chưa biên dịch/chạy** do container không có `cmake`/`g++`.
  - Không build APK trong container theo quy tắc.
- **Đợt 2 (2026-12-20):**
  - Chạy toàn bộ 11 module Gradle (`./gradlew :buildSrc:test :core:model:test :core:common:test :core:media:testDebugUnitTest :core:speech:testDebugUnitTest :core:translate:testDebugUnitTest :core:ui:testDebugUnitTest :feature:models:impl:testDebugUnitTest :feature:dubbing:impl:testDebugUnitTest :feature:settings:impl:testDebugUnitTest :app:testDebugUnitTest`): **275/275 test PASS** (`failures=0`, `errors=0`, `skipped=0`), gồm `Batch2TransitionOverlapTest`, `Batch2EditPlanBuilderTest` và `Batch2AudioFxAndGlStateTest`.
  - Kiểm tra tĩnh 13 file C++ (`edit_plan.h/.cpp`, `anim_eval.h/.cpp`, `timeline_math.h/.cpp`, `audio_fx.h/.cpp`, `frame_compositor.h/.cpp`, `audio_timeline_renderer.cpp`, `video_timeline_renderer.cpp`, `host_tests.cpp`), `CMakeLists.txt` (không sót `.cpp` nào trong `src/`), và cặp `{}`/`()` + tên uniform trong shader GLSL: **OK** (`brace_diff=0`, `paren_diff=0`).
  - **Giới hạn môi trường:** Container không có `cmake`/`g++`/emulator nên `host_tests.cpp` (đã thêm `testBatch2VisualAudioVfxOverlap` và sửa `.preset` -> `.kind`) và shader NDK GL chưa được biên dịch/chạy thực tế.
  - Không build APK trong container theo quy tắc.
- **Đợt 3 (2026-12-20):**
  - Chạy toàn bộ 11 module Gradle (`./gradlew :buildSrc:test :core:model:test :core:common:test :core:media:testDebugUnitTest :core:speech:testDebugUnitTest :core:translate:testDebugUnitTest :core:ui:testDebugUnitTest :feature:models:impl:testDebugUnitTest :feature:dubbing:impl:testDebugUnitTest :feature:settings:impl:testDebugUnitTest :app:testDebugUnitTest`): **283/283 test PASS** (`failures=0`, `errors=0`, `skipped=0`), bao gồm `Batch3AudioFailureAndImageEditTest` và `Batch3DurabilityAndImageClipTest`.
  - Kiểm tra tĩnh 39 file `.cpp`/`.h` (`core/media/src/main/cpp`), `CMakeLists.txt` (không sót `.cpp` nào), `#include` nội bộ, cặp `{}`/`()` cân bằng (`0/0`), và khớp đầy đủ chữ ký JNI giữa `NativeEditBridge.kt` với `edit_jni.cpp` / `preview_compositor_jni.cpp` / `edit_unavailable.cpp`: **OK**.
  - **Giới hạn môi trường:** Container không có `cmake`/`g++`/emulator nên `host_tests.cpp` (`testWavStreamWriter()`, `testImageSourcePassthroughDisabled()`) và GL static-image upload trong `video_timeline_renderer.cpp` mới được kiểm tra tĩnh, chưa biên dịch/chạy NDK thực tế.
  - Không build APK trong container theo quy tắc.
- **Đợt 4A (2026-12-21):**
  - Chạy toàn bộ 11 module Gradle (`:buildSrc:test` 11, `:core:model:test` 5, `:core:common:test` 64, `:core:media:testDebugUnitTest` 43, `:core:speech:testDebugUnitTest` 39, `:core:translate:testDebugUnitTest` 17, `:core:ui:testDebugUnitTest` 3, `:feature:models:impl:testDebugUnitTest` 19, `:feature:dubbing:impl:testDebugUnitTest` 82, `:feature:settings:impl:testDebugUnitTest` 8, `:app:testDebugUnitTest` 2): **293/293 test PASS** (`failures=0`, `errors=0`, `skipped=0`), gồm `Batch4CapabilitiesAndToneCurveTest` và `Batch4ColorGradingAndExportWarningTest`.
  - Kiểm tra tĩnh Python lexer trên 19 file `.cpp` + toàn bộ header trong `core/media/src/main/cpp` (`CMakeLists.txt`, `#include` nội bộ, `{}`/`()`/`[]` bỏ qua `R"(...)"` & digit separator, và đối xứng JNI `edit_jni.cpp` + `preview_compositor_jni.cpp` vs `edit_unavailable.cpp` `14 == 14`): **`STATIC_CPP_OK`**.
  - **Giới hạn môi trường:** Container không có `g++`/`cmake`/emulator (`NO_GPP`) nên `host_tests.cpp` (`testToneCurveLut()`) và shader GLES3 mới được kiểm tra tĩnh, chưa biên dịch/chạy NDK thực tế.
  - Không build APK trong container theo quy tắc.
- **Đợt 5 (2026-12-21):**
  - Chạy toàn bộ 11 module Gradle (`:buildSrc:test`, `:core:model:test`, `:core:common:test`, `:core:media:testDebugUnitTest`, `:core:speech:testDebugUnitTest`, `:core:translate:testDebugUnitTest`, `:core:ui:testDebugUnitTest`, `:feature:models:impl:testDebugUnitTest`, `:feature:dubbing:impl:testDebugUnitTest`, `:feature:settings:impl:testDebugUnitTest`, `:app:testDebugUnitTest`): **300/300 test PASS** (`FAIL=0 ERR=0 SKIP=0`), thêm `Batch5TimelineDirectEditTest` (5 test thuần Kotlin) và `Batch5DirectLaneGesturesTest` (2 test Robolectric/Compose).
  - Không thay đổi C++ trong Đợt 5; không build APK trong container theo quy tắc.
- **Đợt 6 — Overlay `M03` (2026-12-21):**
  - Chạy toàn bộ 11 module Gradle (`:app:testDebugUnitTest` 2, `:buildSrc:test` 11, `:core:common:test` 73, `:core:media:testDebugUnitTest` 43, `:core:model:test` 5, `:core:speech:testDebugUnitTest` 39, `:core:translate:testDebugUnitTest` 17, `:core:ui:testDebugUnitTest` 3, `:feature:dubbing:impl:testDebugUnitTest` 87, `:feature:models:impl:testDebugUnitTest` 19, `:feature:settings:impl:testDebugUnitTest` 8): **307/307 test PASS** (`FAIL=0 ERR=0 SKIP=0`), thêm `Batch6OverlayOpsTest` và `Batch6OverlayUiTest` cùng cập nhật `Batch4CapabilitiesAndToneCurveTest`.
  - Kiểm tra tĩnh C++ (`STATIC_CPP_OK`): 41 file `.cpp`/`.h` (`CMakeLists.txt` không sót file, `balance_errors=[]`, `inc_errors=[]`, `jni_parity=24==14 diff=set()`).
  - **Giới hạn môi trường:** Container không có NDK/`g++`/`cmake`/ADB nên shader GLES3 (`adjFbo_`, `drawPipOesOverlay`, `kOverlayFragmentShader`) và renderer audio/video C++ mới được kiểm tra tĩnh, chưa biên dịch/chạy NDK thực tế. Không build APK trong container theo quy tắc.
- **Đợt 7 — Nexo Export Studio & Nâng phiên bản `v2.4.0` / `2.5.0-beta.1` (2026-12-21):**
  - Chạy toàn bộ 11 module Gradle (`:buildSrc:test`, `:core:model:test`, `:core:common:test`, `:core:media:testDebugUnitTest`, `:core:speech:testDebugUnitTest`, `:core:translate:testDebugUnitTest`, `:core:ui:testDebugUnitTest`, `:feature:models:impl:testDebugUnitTest`, `:feature:dubbing:impl:testDebugUnitTest`, `:feature:settings:impl:testDebugUnitTest`, `:app:testDebugUnitTest`): **312/312 test PASS** (`FAIL=0 ERR=0 SKIP=0`), gồm 5 test mới trong `NexoVideoExportScreenTest` (nâng `:feature:dubbing:impl` lên 92 test) và cập nhật `BuildConfig.VERSION_NAME`/`VERSION_CODE` trong `NexoTransVAppRobolectricTest`.
  - Không build APK/chạy emulator trong container theo quy tắc.
