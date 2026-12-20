# NexoTransV — Nâng cấp Studio: Dựng video kiểu CapCut đời đầu (`upgradeedit.md`)

> Đặc tả dựa trên `docs/CODEBASE_MAP.md` (`v2.0.9` / `beta-v2.1.0-beta.10`) và đối chiếu trực tiếp source. Tài liệu chỉ mô tả hướng làm, chưa triển khai code.
> **Đã chốt (2026-12-20):** track chính liền mạch (magnetic); **thêm clip từ video khác ngay từ E1** (bỏ giả định một nguồn duy nhất); tốc độ 0.25x–4x; xuất **H.264** trước, **HEVC đánh dấu Beta** (mục 2.1).
> **Nguyên tắc chốt:** mọi khâu xử lý nặng (giải mã, ghép timeline âm thanh, time-stretch, trộn dub, render/encode video, hiệu ứng khung hình, thumbnail) viết bằng **C++**. Kotlin chỉ lo UI, trạng thái, mô hình chỉnh sửa, remap lời thoại, điều phối IPC và rasterize chữ.

---

## 0. Bất biến (không được phá)

- **Không mất chức năng cũ.** Project cũ mở bình thường (`videoClips` rỗng = video nguyên bản). Khi không có chỉnh sửa, Phase 2 vẫn đi đường **Fast Remux** hiện tại (`remuxWithMediaMuxer`), không encode lại.
- **Không đụng** `signingConfigs`, namespace `com.nexo.transvideo`, và quy tắc SHA-256 của gói VieNeu (xem `CODEBASE_MAP.md` mục 9).
- **Native là tùy chọn, luôn có fallback Kotlin/Media3.** Build mặc định (`nexoEnableNativeBuild=false`, môi trường chỉ chạy JVM test) vẫn phải biên dịch và chạy được.
- **Chạy trong tiến trình `:native`** (cùng cơ chế IPC hiện có) để OOM/SIGSEGV của codec/GL không kill UI. Ngoại lệ duy nhất: bộ compositor xem trước (cần cửa sổ GL), xem mục 5.7.
- `minSdk = 24` giữ nguyên. Đường render GL native chỉ bật khi `Build.VERSION.SDK_INT >= 26` (lý do ở mục 4.3), dưới ngưỡng này dùng fallback.
- Phạm vi kiểm thử trong container: JVM + Robolectric + **test C++ build trên host** (không NDK). Không build APK.

---

## 1. Hiện trạng (đối chiếu source)

| Hạng mục | Hiện trạng | Hệ quả khi làm edit |
|---|---|---|
| Nguồn video | Một video duy nhất: `DubbingProject.sourceUriString` (~21 chỗ tham chiếu `sourceUriString`/video URI trong `feature/dubbing/impl`). | Cần khái niệm *clip* và *trục thời gian dựng* tách khỏi trục thời gian nguồn. |
| Mốc thời gian | `DubSegment.startMs/endMs`, waveform, placement TTS, SRT đều theo **thời gian nguồn**. | Cắt/xóa/đổi tốc độ làm lệch toàn bộ → phải chuyển mọi dữ liệu hạ nguồn sang **thời gian timeline** và remap khi sửa (mục 3). |
| Timeline UI | `MultiTrackTimeline.kt` (901 dòng): playhead cố định giữa, nội dung trượt, pinch-zoom, track Video chỉ vẽ filmstrip (`tapForPlayheadOrSegment(allowSegmentHit = false)`). Clip lồng tiếng/phụ đề chỉ chọn và long-press. Chưa có kéo trim, chưa có undo/redo. | Giữ mô hình "playhead giữa" (rất giống CapCut), thêm clip video chọn được + handle trim + kéo sắp xếp. |
| Preview | Một `ExoPlayer` (`DubbingStudioScreen.kt`), `activeVideoUri` là nguồn hoặc `outputVideoPath`; `LiveDubOverlayAudioProcessor` đọc `playbackPosMsRef` (thời gian nguồn). | Chuyển sang playlist theo clip, đổi `playbackPosMsRef` sang thời gian timeline. |
| Export | `Phase2DubRemuxRunner` → `mixDubbedTrack` (Kotlin `StreamingAudioEngine`) → `remuxVideoWithAudio` (MediaMuxer passthrough, fallback Media3 Transformer `remuxWithTransformerFallback`). | Thêm engine native; Transformer giữ làm fallback. |
| Native | `libnexo_tts.so` (sherpa-onnx + llama.cpp + ORT), IPC `:native` qua `NativeWorkerProtocol`/`NativeWorkerService`/`RemoteNativeGateways`, bật bằng `-PnexoEnableNativeBuild=true`, chỉ `arm64-v8a`/`x86_64`, `c++_shared`, căn lề 16 KB. | Tái dùng đúng khuôn này cho `libnexo_edit.so`. |
| Lưu trữ | `JsonProjectStorage` dùng `ignoreUnknownKeys = true`, `encodeDefaults = true`. | Thêm field mới có default là tương thích ngược. |

---

## 2. Phạm vi tính năng

| Giai đoạn | Tính năng | Khâu C++ chính |
|---|---|---|
| **E0 — Nền móng** (không đổi hành vi người dùng) | Module native, JNI, IPC, mô hình dữ liệu, `EditOps`, fallback Media3 | Probe media, khung job/cancel/progress |
| **E1 — Cắt ghép** | Chia, trim (kéo mép), xóa, sắp xếp lại, nhân đôi clip, **thêm clip từ video khác**, snap, undo/redo, xuất | Ghép timeline âm thanh đa nguồn, passthrough theo keyframe (một nguồn), render GL re-encode cơ bản (đa nguồn) |
| **E2 — Tinh chỉnh clip** | Tốc độ (0.25x–4x), âm lượng + fade, xoay/lật/crop, đóng băng khung hình, tỉ lệ khung (9:16, 16:9, 1:1, 4:5, gốc) + nền | WSOLA, compositor GLES3, thumbnail strip, port bộ trộn dub, preview dùng chung compositor |
| **E3 — Lớp phủ & hiệu ứng** | Chữ/sticker, bộ lọc (LUT), chuyển cảnh, thêm ảnh/nhạc, **đốt phụ đề cứng** (mục 1 của `beta.md`) | Overlay layer, LUT 3D, hai decoder đồng thời cho transition |

### 2.1 Đánh dấu Beta

- **Xuất HEVC (H.265): `BETA`.** Bản đầu chỉ xuất H.264. Mục HEVC trong `VideoExportConfig.codec` có sẵn trong model nhưng ẩn mặc định, chỉ hiện khi máy có encoder HEVC phần cứng (Kotlin kiểm tra `MediaCodecList`) và gắn nhãn `Beta` ở `SubtitlesExportSheet`. Lỗi encoder HEVC tự quay về H.264 và báo cho người dùng. Nguồn HEVC vẫn nhập và dựng bình thường (luôn re-encode, không passthrough). Khi ổn định sẽ ghi vào `beta.md` và gỡ nhãn.

Ngoài phạm vi (ghi nhận): keyframe animation, chroma key, đa track video chồng lớp, HDR tone-mapping (đi fallback Media3).

---

## 3. Mô hình dữ liệu & quy ước thời gian

### 3.1 Hai trục thời gian

- **Thời gian nguồn:** mốc trong file video gốc. Chỉ tồn tại *bên trong* `VideoClip`.
- **Thời gian timeline:** mốc sau khi dựng. **Mọi dữ liệu hạ nguồn dùng trục này:** `DubSegment`, `importedSegments`, waveform, placement TTS, SRT, playhead.
- Track chính **liền mạch (magnetic)** như CapCut đời đầu: clip nối đuôi nhau, không có khoảng trống → `timelineStart` của clip suy ra từ thứ tự, không lưu.
- `videoClips` rỗng ⇒ ánh xạ đồng nhất (timeline = nguồn chính). Đây là cách các project cũ vẫn chạy nguyên.
- **Đa nguồn:** mỗi clip trỏ tới một nguồn (`sourceId`). `"main"` luôn là `sourceUriString` hiện có; các nguồn thêm vào nằm trong `DubbingProject.mediaSources`. Canvas mặc định lấy theo clip đầu tiên; clip khác tỉ lệ/rotation/fps được compositor co vào canvas theo `CanvasFit` (mục 5.4).

### 3.2 Model mới (`:core:model`, file `EditModels.kt`, đều `@Serializable`, có default)

```kotlin
data class VideoClip(
    val id: String,
    val originId: String,            // chung cho các mảnh sinh ra từ chia/trim; nhân đôi thì cấp originId mới
    val sourceId: String = MAIN_SOURCE_ID, // "main" = DubbingProject.sourceUriString; khác = phần tử của mediaSources
    val srcStartMs: Long,
    val srcEndMs: Long,
    val speed: Float = 1f,           // 0.25..4
    val volume: Float = 1f,          // gain âm gốc của clip
    val fadeInMs: Long = 0L,
    val fadeOutMs: Long = 0L,
    val rotationDegrees: Int = 0,    // 0/90/180/270, cộng thêm vào rotation của file
    val flipH: Boolean = false,
    val flipV: Boolean = false,
    val crop: NormalizedRect? = null,
    val freezeFrame: Boolean = false, // E2: clip 1 khung hình, giữ srcStartMs
) { val timelineDurationMs: Long get() = ((srcEndMs - srcStartMs) / speed).toLong() }

data class MediaSource(
    val id: String,
    val uriString: String,
    val displayName: String = "",
    val durationMs: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val hasAudio: Boolean = true,
)

data class CanvasSpec(val aspect: CanvasAspect = CanvasAspect.ORIGINAL, val fit: CanvasFit = CanvasFit.CONTAIN, val backgroundArgb: Int = 0xFF000000.toInt())

data class VideoExportConfig(
    val mode: VideoExportMode = VideoExportMode.AUTO, // AUTO | FAST_REMUX | REENCODE
    val maxHeight: Int = 0,        // 0 = giữ nguyên
    val fps: Int = 0,              // 0 = theo nguồn, tối đa 60
    val videoBitrateKbps: Int = 0, // 0 = tự tính
    val codec: ExportCodec = ExportCodec.H264, // H264 | HEVC (BETA, mục 2.1)
)
```

`DubbingProject` thêm (đều có default): `videoClips: List<VideoClip> = emptyList()`, `mediaSources: List<MediaSource> = emptyList()`, `canvas: CanvasSpec = CanvasSpec()`, `exportConfig: VideoExportConfig = VideoExportConfig()`, `overlays: List<OverlayItem> = emptyList()` (E3), `editRevision: Int = 0` (tăng mỗi lần sửa, dùng làm khóa cache và chống kết quả cũ).

### 3.3 `EditOps` và `TimelineMapper` (`:core:common`, thuần Kotlin, test bằng JVM)

- `TimelineMapper`: `sourceToTimeline(clips, srcMs)`, `timelineToSource(clips, tlMs)` → `(clipIndex, srcMs)`, `totalDurationMs(clips)`.
- `EditOps`: `split(at)`, `trimStart/End`, `deleteClip`, `moveClip`, `duplicateClip`, `setSpeed`, `setVolume`, … Mỗi op là hàm thuần trả về `EditResult(clips, segments, importedSegments)`.
- **Remap lời thoại dùng một hàm chung** `remapSegments(oldClips, newClips, segments)`, không viết riêng từng op:
  1. Với mỗi segment, đổi `[start,end]` (timeline cũ) sang các đoạn nguồn kèm `originId` của clip chứa nó.
  2. Chiếu từng đoạn nguồn lên các clip mới có cùng `originId`.
  3. Các mảnh liền kề trên timeline mới được gộp thành một segment; nếu không liền kề, giữ mảnh chứa điểm đầu, đặt `needsReview = true`, `qualityNote = "Bị cắt bởi chỉnh sửa video"`.
  4. Segment nằm hoàn toàn trong vùng bị xóa thì bị loại. Nhân đôi clip thì sao chép segment (id mới).
  4b. Clip thêm từ nguồn khác **chưa có lời thoại**. Thêm nút `Phân tích clip mới`: chạy ASR/dịch chỉ trên đoạn timeline của clip đó (dùng `asr_16k_mono.pcm` của timeline) rồi chèn segment vào đúng vị trí; không đụng các segment đã chỉnh.
  5. Đánh lại `index`, sắp xếp theo `startMs`, xóa `synthesizedAudioPath` của segment đổi độ dài (cache `tts/seg_cache_<hash>.wav` khóa theo text+voice nên vẫn dùng lại được; chỉ file `_aligned` phải tính lại).
- **Bất biến** (đưa vào test): `0 ≤ start < end ≤ tổng thời lượng`; clip rỗng ⇒ hàm trả đúng đầu vào; `remap(split)` không đổi thời gian segment; `delete` rồi `undo` trả lại y nguyên.
- **Undo/redo:** ngăn xếp snapshot `(videoClips, canvas, segments, importedSegments, overlays)` trong ViewModel, tối đa 50 mức; gom thao tác kéo trim thành một mục khi thả tay.

### 3.4 Hiệu lực dây chuyền khi sửa

Mỗi lần sửa clip: tăng `editRevision`; xóa `audio/timeline_mix.wav`, `dubbed_mix.wav`, `outputVideoPath` (nếu có); nếu đã có `segments` thì đưa `stage` về `REVIEW_READY`; chạy lại `AnchorTimeAligner.evaluateAll` cho các segment đổi độ dài (đổi tốc độ thu ngắn slot → có thể `OVERFLOW`, tận dụng `Phase2OverflowRewriter` sẵn có). Hiển thị banner "Đã thay đổi video — cần lồng tiếng/xuất lại".

---

## 4. Kiến trúc native C++

### 4.1 Vì sao thư viện riêng `libnexo_edit.so` đặt trong `:core:media`

- `libnexo_tts.so` kéo theo sherpa-onnx, llama.cpp, ORT; nạp nó chỉ để cắt video là lãng phí RAM và thời gian build CI.
- Edit engine chỉ cần NDK (`mediandk`, `EGL`, `GLESv3`, `android`, `log`), build nhanh, lỗi cô lập.
- `:core:media` vốn là nơi xử lý media (MediaCodec/MediaMuxer/Transformer), nên native và fallback Media3 nằm cạnh nhau. `:core:speech` thêm `implementation(project(":core:media"))` để `NativeWorkerService` gọi engine (`:core:media` không phụ thuộc `:core:speech`, không có vòng).
- Bật bằng **cùng** cờ `-PnexoEnableNativeBuild=true` (`_reusable-android-build.yml` không cần đổi cờ). ABI khác `arm64-v8a`/`x86_64` build bản stub `edit_unavailable.cpp` như `tts_unavailable.cpp`.

### 4.2 Cây thư mục

```
core/media/src/main/cpp/
  CMakeLists.txt                   # project(nexo_edit), c++_shared, -Wl,-z,max-page-size=16384
  include/nexo_edit/               # status.h, edit_plan.h, job.h, sink.h
  third_party/nlohmann/json.hpp    # MIT, parse EditPlan
  third_party/stb/stb_image_write.h# public domain, ghi JPEG thumbnail
  src/
    edit_jni.cpp                   # toàn bộ JNI, không logic nghiệp vụ
    edit_unavailable.cpp
    plan/        edit_plan.cpp  timeline_math.cpp
    dsp/         wsola.cpp  resampler.cpp  mixer.cpp  gain_fade.cpp  peaks.cpp  wav_io.cpp   # KHÔNG phụ thuộc Android
    media/       extractor.cpp  audio_decoder.cpp  video_decoder.cpp  audio_encoder.cpp
                 video_encoder.cpp  muxer.cpp  passthrough_remux.cpp  keyframe_scan.cpp
    gl/          egl_context.cpp  shader_program.cpp  frame_compositor.cpp
                 overlay_layer.cpp  lut3d.cpp  transitions.cpp
    render/      audio_timeline_renderer.cpp  video_timeline_renderer.cpp  thumb_strip.cpp
  test/                            # gtest, build trên host (-DNEXO_EDIT_HOST_TEST=ON), chỉ plan/ + dsp/
```

Quy tắc: `plan/` và `dsp/` **không** include header Android để biên dịch và test được trên máy host (CI Linux, không cần NDK).

### 4.3 Giới hạn API theo `minSdk = 24`

| Cần dùng | Ràng buộc | Cách xử lý |
|---|---|---|
| `AMediaExtractor`, `AMediaCodec`, `AMediaMuxer`, `AMediaFormat` | Có từ API 21 | Dùng thẳng. |
| `AMediaCodec_createInputSurface` (encoder nhận hình qua Surface) | API 26 | Đường render GL chỉ bật khi `SDK_INT >= 26`; dưới đó fallback Media3. Kotlin quyết định và truyền cờ xuống. |
| `AMediaCodec_setAsyncNotifyCallback` | API 28 | Không dùng; chạy codec ở chế độ đồng bộ (`dequeue*` có timeout). |
| `ASurfaceTexture_*` | API 28 | Không dùng; tạo `android.graphics.SurfaceTexture` qua JNI (gọi `updateTexImage`, `getTransformMatrix`). |
| `AMEDIAFORMAT_KEY_*` | Một số key chỉ có từ API > 24 | Dùng chuỗi literal (`"mime"`, `"width"`, `"i-frame-interval"`…) khi header đánh dấu `__INTRODUCED_IN` > 24. **Cần đối chiếu header NDK đang dùng khi code.** |
| Chọn codec/encoder | NDK không liệt kê codec | Kotlin dùng `MediaCodecList` chọn `codecName` phần cứng, truyền vào plan, native gọi `AMediaCodec_createCodecByName`. |
| EGL/GLES | GLES 3.0 (cần cho `GL_TEXTURE_3D` của LUT, VAO, ESSL 3.00) | `EGL_RECORDABLE_ANDROID` + `eglPresentationTimeANDROID` để gắn PTS; shader dùng `samplerExternalOES`. |

### 4.4 Luồng & tiến trình

- Mỗi job render chạy **đồng bộ trên luồng gọi JNI** (coroutine `Dispatchers.IO` ở worker), nên EGL context và `JNIEnv` thuộc cùng một luồng, không cần `AttachCurrentThread`.
- Không có biến toàn cục có trạng thái: mỗi job là một đối tượng trong `JobRegistry` (`std::map<jobId, shared_ptr<Job>>` có mutex). `nativeCancel(jobId)` đặt `std::atomic<bool>`, các vòng lặp decode/encode/DSP kiểm tra theo chu kỳ.
- Tiến độ trả về qua `NativeEditSink.onProgress(jobId, fraction, message): Boolean` (trả `false` = hủy), service gửi tiếp `MSG_PROGRESS` về UI như các tác vụ khác.
- Mã trạng thái: `OK=0, CANCELLED=1, UNSUPPORTED=2, IO_ERROR=3, CODEC_ERROR=4, GL_ERROR=5, INVALID_PLAN=6`. **`UNSUPPORTED`/`CODEC_ERROR` làm Kotlin tự thử lại đúng một lần bằng đường Media3** và ghi log hiển thị trong `ProcessingOverlay`.
- Export chạy trong `DubbingPipelineService` (foreground `dataSync` + `PARTIAL_WAKE_LOCK`) như Phase 2 hiện tại.

### 4.5 JNI (`com.nexo.transvideo.core.media.edit.NativeEditBridge`)

```kotlin
object NativeEditBridge {
    fun ensureLoaded(): Result<Unit>                                   // System.loadLibrary("nexo_edit")
    external fun nativeCapabilitiesJson(): String                      // ABI, cờ build, GLES, giới hạn
    external fun nativeProbeMedia(fd: Int): String?                    // JSON: track, codec, rotation, fps, bitrate, colorTransfer
    external fun nativeScanSyncSamples(fd: Int): LongArray?            // thời điểm sync sample (µs)
    external fun nativeRenderAudioTimeline(jobId: Long, planJson: String, outWav: String, outAsrPcm16k: String, sink: NativeEditSink): String?
    external fun nativeMixDubbed(jobId: Long, planJson: String, sink: NativeEditSink): String?          // E2
    external fun nativeRenderVideo(jobId: Long, planJson: String, audioWav: String, outMp4: String, sink: NativeEditSink): String?
    external fun nativeBuildThumbStrip(jobId: Long, planJson: String, outDir: String, sink: NativeEditSink): String? // E2
    external fun nativeCancel(jobId: Long)
    external fun nativeLastError(jobId: Long): String
}
```

Mọi hàm trả JSON kết quả (hoặc `null` + `nativeLastError`) đúng phong cách `nativeRunVadAsrJson`. Tên hàm JNI theo khuôn `Java_com_nexo_transvideo_core_media_edit_NativeEditBridge_...` đặt hết trong `edit_jni.cpp`.

### 4.6 IPC (`:core:speech`)

Thêm vào `NativeWorkerProtocol`: `MSG_EDIT_RENDER_AUDIO = 9`, `MSG_EDIT_RENDER_VIDEO = 10`, `MSG_EDIT_MIX_DUB = 11` (E2), `MSG_EDIT_THUMB_STRIP = 12` (E2), cùng các DTO `@Serializable`: `WorkerEditAudioPayload/Result`, `WorkerEditVideoPayload/Result`, … Thêm `RemoteVideoEditGateway` (cùng khuôn `RemoteVocalSeparatorGateway`: `client.execute(command, payloadJson, onRequestIdAssigned)`), nối trong `AppContainer.kt`; `NativeWorkerService` thêm nhánh `when` gọi `NativeVideoEditEngine` qua `dispatchRequest`.

Lưu ý bắt buộc:

- **Không truyền fd qua IPC.** Payload mang `uri` của từng nguồn (chuỗi); handler trong `:native` tự mở `ContentResolver.openFileDescriptor(uri, "r")` cho mỗi nguồn, `detachFd()` rồi đưa số fd vào plan JNI (C++ sở hữu và đóng fd). **Cần kiểm chứng trên máy thật** rằng quyền đọc URI của Photo Picker còn hiệu lực trong tiến trình `:native`; nếu không, sao chép nguồn vào thư mục project khi import (áp dụng cả cho nguồn thêm sau).
- **Không nhét bitmap vào Bundle** (giới hạn Binder ~1 MB). Lớp phủ chữ/sticker được Kotlin rasterize ra file `edit/overlays/<id>_<rev>.rgba` rồi plan chỉ chứa đường dẫn.

### 4.7 Hợp đồng `VideoEditGateway` (Kotlin, `:core:media`)

```kotlin
interface VideoEditGateway {
    suspend fun renderTimelineAudio(plan: EditPlan, outWav: File, outAsrPcm: File, onProgress: (Float, String) -> Unit): Result<TimelineAudioResult>
    suspend fun renderVideo(plan: EditPlan, audioWav: File, outMp4: File, onProgress: (Float, String) -> Unit): Result<File>
    suspend fun scanSyncSamples(uri: String): Result<LongArray>
    fun cancel()
}
```

Hai hiện thực: `NativeVideoEditEngine` (JNI, chạy trong `:native`) và `Media3VideoEditEngine` (fallback, mở rộng `remuxWithTransformerFallback` sang nhiều `EditedMediaItem` có `ClippingConfiguration`). Một lớp `RoutingVideoEditGateway` chọn theo bảng:

| Điều kiện | Đường chạy |
|---|---|
| Không có chỉnh sửa | Fast Remux cũ (không qua gateway) |
| Không nạp được `libnexo_edit` / build native tắt / ABI khác | Media3 |
| `SDK_INT < 26`, HDR/10-bit, codec nguồn lạ | Media3 (E2 trở đi chỉ hỗ trợ tập con tính năng, UI cảnh báo phần bị bỏ) |
| Xuất HEVC (Beta) mà máy không có encoder HEVC phần cứng, hoặc encoder lỗi | Quay về H.264 và báo người dùng |
| Còn lại | Native (passthrough hoặc GL re-encode) |

### 4.8 `EditPlan` JSON (phiên bản 1)

```json
{
  "version": 1,
  "workDir": "/data/user/0/com.nexo.transvideo/files/nexo_projects/<id>",
  "sources": [{"id": "main", "uri": "content://...", "fd": 57}],
  "canvas": {"width": 1080, "height": 1920, "fps": 30, "fit": "CONTAIN", "backgroundArgb": -16777216},
  "clips": [{"id": "c1", "source": "main", "srcStartUs": 0, "srcEndUs": 12500000, "speed": 1.0,
             "volume": 1.0, "fadeInUs": 0, "fadeOutUs": 0, "rotate": 0, "flipH": false, "flipV": false, "crop": null}],
  "overlays": [{"id": "t1", "kind": "BITMAP", "path": ".../t1_3.rgba", "w": 512, "h": 128,
                "startUs": 1000000, "endUs": 4000000, "x": 0.5, "y": 0.85, "scale": 1.0, "rotation": 0, "opacity": 1.0}],
  "audio": {"sampleRate": 44100, "channels": 2},
  "video": {"mode": "REENCODE", "mime": "video/avc", "codecName": "c2.qti.avc.encoder", "bitrate": 8000000, "iFrameIntervalSec": 1}
}
```

`uri` chỉ có trong payload IPC; trước khi gọi JNI, handler thay bằng `fd`. C++ kiểm tra plan (`INVALID_PLAN` nếu `srcEnd ≤ srcStart`, speed ngoài khoảng, kích thước lẻ…) và **tính lại tổng thời lượng**, đối chiếu với `TimelineMapper.totalDurationMs` do Kotlin gửi kèm (`expectedDurationUs`, sai lệch > 1 khung hình là lỗi).

### 4.9 Gradle/CMake

- `core/media/build.gradle.kts`: sao chép khối `enableNativeBuild` từ `core/speech/build.gradle.kts` (cppFlags `-std=c++17 -fexceptions -frtti`, `-DANDROID_STL=c++_shared`, `externalNativeBuild.cmake.path = src/main/cpp/CMakeLists.txt`, version `3.22.1`).
- Link: `mediandk android log EGL GLESv3 nativewindow`.
- Hai thư viện cùng dùng `c++_shared`, AGP chỉ đóng gói một `libc++_shared.so`.
- Job CI mới chạy test host: `cmake -S core/media/src/main/cpp -B build/host -DNEXO_EDIT_HOST_TEST=ON && ctest`. Sửa workflow phải đi qua quy trình `wf-v*` (xem `workflow-governance.yml`).

---

## 5. Chi tiết từng khâu C++

### 5.1 Probe (`nativeProbeMedia`)
`AMediaExtractor` đọc từng track: mime, kích thước, `rotation-degrees`, fps (ước lượng từ sample time), bitrate, `color-transfer`/`color-standard` (phát hiện HDR), kênh/sample rate audio, thời lượng. Kết quả quyết định route (mục 4.7) và kích thước canvas mặc định. Thay thế dần `readVideoMetadata`, nhưng giữ hàm Kotlin cũ làm fallback.

### 5.2 Ghép timeline âm thanh (`audio_timeline_renderer.cpp`)
Thay vai trò `original_mix.wav` bằng `audio/timeline_mix.wav` khi có chỉnh sửa. Với mỗi clip theo thứ tự:

1. `AMediaExtractor_seekTo(SEEK_PREVIOUS_SYNC)` tại `srcStart`, giải mã bằng `AMediaCodec` ra PCM 16-bit (đọc `pcm-encoding` thực tế từ output format như `extractAudio` đang làm), bỏ mẫu trước `srcStart`, dừng tại `srcEnd`.
2. Chuyển về sample rate/kênh của plan (resampler tuyến tính ở E1, polyphase ở E2). Các nguồn khác sample rate/kênh được đưa về cùng một định dạng; nguồn không có audio (`hasAudio=false`) sinh im lặng đúng độ dài clip.
3. Đổi tốc độ bằng **WSOLA** tự cài (giữ cao độ, cửa sổ ~20–30 ms, dò ±10 ms; không phụ thuộc license thư viện ngoài), áp dụng khi `speed ≠ 1`.
4. Áp `volume` và fade; nối clip bằng crossfade ngắn 5–10 ms để tránh tiếng "tạch".
5. Ghi WAV 16-bit (header patch sau cùng), đồng thời xuất `asr_16k_mono.pcm`, 160 bucket waveform peaks (cùng định dạng `waveform.json`) và `timeline_mix.wav`.

Tốc độ ngoài 0.5x–2x chất lượng giảm; trên 4x tắt tiếng clip (UI giới hạn 0.25x–4x ở E2). Chỉ ghi stereo khi nguồn là stereo hoặc có stem (khớp quy tắc `mixDubbedTrack` hiện tại).

### 5.3 Trộn lồng tiếng (`mixer.cpp`, E2 — port có kiểm chứng)
Port `StreamingAudioEngine.mixMonoTracksStreaming` / `mixStereoTracksStreaming`: chunk streaming, auto-ducking, 3-stem blend (`vocalsStemWav`/`vocalsStemVolume`), chuẩn hóa RMS theo clip, fade biên 15 ms. **Điều kiện nghiệm thu:** sinh vector vàng từ bản Kotlin (test JVM xuất WAV nhỏ + tham số), C++ phải khớp trong ±1 LSB (hoặc sai số RMS < −90 dBFS). Chưa đạt thì giữ bản Kotlin. `MediaProcessor.mixDubbedTrack` chọn native/Kotlin theo cờ capabilities.

### 5.4 Render video (`video_timeline_renderer.cpp`)

**Chế độ A — Passthrough theo keyframe (không encode lại).** Điều kiện: **chỉ một nguồn** (hoặc các nguồn có cùng codec/kích thước/tham số), không hiệu ứng/đổi tốc độ/xoay/crop/canvas khác gốc, codec H.264, mọi điểm cắt trùng sync sample (`nativeScanSyncSamples`). Với mỗi clip: seek, `readSampleData`, cộng offset PTS (`timelineStart − srcStart`), `AMediaMuxer_writeSampleData`; video giữ nguyên chất lượng, nhanh bằng Fast Remux. UI đề xuất "cắt nhanh" bằng cách snap vào keyframe gần nhất; HEVC mặc định đi chế độ B (tránh open-GOP/CRA).

**Chế độ B — GL re-encode.**
```
AMediaExtractor → AMediaCodec decoder ──▶ SurfaceTexture (OES)
        └──▶ FrameCompositor (GLES3: transform, crop, canvas, lọc, overlay, transition)
                  └──▶ EGLSurface(encoder input surface) ──▶ AMediaCodec encoder ──▶ AMediaMuxer
audio: timeline_mix.wav ──▶ AAC encoder ──▶ AMediaMuxer
```
- **Đồng hồ ra theo fps đầu ra:** với mỗi khung đầu ra `t_k = k / fps` (timeline), tính thời điểm nguồn `src(t_k)` (đã tính speed) và dùng khung nguồn gần nhất có PTS ≤ `src(t_k)`. Cách này xử lý đồng thời đổi tốc độ (bỏ/lặp khung) và video VFR. PTS đầu ra gắn bằng `eglPresentationTimeANDROID`.
- **Đa nguồn:** mỗi nguồn có `AMediaExtractor` + decoder riêng, mở lần lượt theo thứ tự clip (đóng decoder clip trước khi mở clip sau; mở sẵn clip kế tiếp ở E3 khi có transition). Khung khác kích thước/tỉ lệ/fps/rotation được co vào canvas theo `CanvasFit` (`CONTAIN` có nền, hoặc `COVER`).
- Seek tại đầu clip về sync sample trước đó, giải mã bỏ các khung trước `srcStart` (không render).
- Xoay/lật/crop và rotation metadata của file được "nướng" vào khung (đầu ra luôn thẳng đứng, `orientationHint = 0`); kích thước encoder làm tròn chẵn (và theo bội yêu cầu của codec).
- Codec đầu ra mặc định H.264; HEVC chỉ khi người dùng bật Beta (mục 2.1). Bitrate mặc định = bitrate nguồn nếu biết, ngược lại `w×h×fps×0.07`; I-frame interval 1 s; giới hạn theo năng lực encoder mà Kotlin đã đọc.
- Mux audio AAC từ `timeline_mix.wav`/`dubbed_mix.wav` giống cách `remuxWithMediaMuxer` đang làm (resolve sample rate AAC hợp lệ bằng `MediaRemuxHelper.resolveAacSampleRate`).
- Hủy: kiểm tra cờ sau mỗi khung; hủy xong xóa file `.tmp` (ghi vào `.tmp` rồi `rename`, giống `extractThumbnail`).
- Một số máy giới hạn số decoder đồng thời; E3 (transition cần 2 decoder) phải có đường dự phòng: render khung chuyển cảnh từ khung cuối clip A đã cache.

### 5.5 Compositor (`gl/`)
- Shader: biến đổi (xoay/lật/crop/scale/canvas) bằng một ma trận 3×3; lọc cơ bản (sáng/tương phản/bão hòa) và **LUT 3D** (`GL_TEXTURE_3D`, nạp từ `.cube` được Kotlin chuyển sang bảng nhị phân); overlay bitmap có alpha, vị trí/scale/xoay/opacity theo thời gian; transition `crossfade`/`slide`/`wipe` (E3).
- **Chữ/sticker rasterize ở Kotlin** (`Canvas`/`StaticLayout`) vì cần shaping tiếng Việt và font hệ thống; C++ chỉ ghép texture. Đây cũng là đường đốt phụ đề cứng: mỗi `DubSegment` → một overlay có `startUs/endUs`, thay cho hướng `OverlayEffect` của Media3 trong `beta.md`.
- Cùng một mã shader dùng cho **cả preview lẫn export** để thấy gì xuất nấy.

### 5.6 Thumbnail strip (`thumb_strip.cpp`, E2)
Thay `MediaMetadataRetriever` + `Semaphore(2)`: decode tuần tự theo sync sample (nhanh hơn nhiều so với truy vấn từng khung), thu nhỏ, ghi JPEG bằng `stb_image_write`, cache theo `(source, srcMs bucket)` để thumbnail không bị tính lại khi trim/sắp xếp. Chạy qua `MSG_EDIT_THUMB_STRIP`, `StudioViewModel.loadThumbnail(bucketMs)` vẫn là điểm vào (đổi bucket timeline → `(clip, srcMs)` bằng `TimelineMapper`). Giữ `extractThumbnail` Kotlin làm fallback.

### 5.7 Compositor xem trước (E2, chạy trong tiến trình UI)
`ExoPlayer.setVideoSurface(...)` trỏ vào `SurfaceTexture` do compositor sở hữu; luồng GL riêng vẽ ra `SurfaceView` bằng cùng `FrameCompositor`. API: `nativeCompositorCreate/AttachOutput/InputSurface/SetStateJson/Release`. Đây là chỗ duy nhất native chạy ngoài `:native` nên **chỉ chứa code vẽ**, bọc `try/catch` ở Kotlin; lỗi khởi tạo thì tự quay về `PlayerView` thường (không hiệu ứng). E1 chưa cần compositor.

---

## 6. Tích hợp vào pipeline hiện có

1. **Phase 1** (`Phase1ExtractTranscribeRunner`): nếu `videoClips` không rỗng, gọi `renderTimelineAudio` trước, dùng `asr_16k_mono.pcm` của timeline cho VAD/ASR; segment sinh ra đã ở thời gian timeline. Nếu người dùng sửa video **sau** khi phân tích thì dùng `remapSegments` (mục 3.3), không phân tích lại.
2. **Phase 2** (`Phase2DubRemuxRunner`): `origMixWav` chọn `timeline_mix.wav` khi có chỉnh sửa; placement TTS đã ở thời gian timeline nên `AnchorTimeAligner`/`planFinalPlacement` không đổi. Bước cuối: không chỉnh sửa → `remuxVideoWithAudio` cũ; có chỉnh sửa → `RoutingVideoEditGateway.renderVideo`.
3. **Preview** (`DubbingStudioScreen`): thay `setMediaItem` bằng playlist theo clip (`ConcatenatingMediaSource2` hoặc danh sách `MediaItem` có `ClippingConfiguration`; **kiểm tra API thực tế ở Media3 1.11.1**), `playbackPosMsRef` = thời gian timeline (đổi qua `TimelineMapper`), tốc độ clip đặt bằng `PlaybackParameters` khi chuyển item. Preview âm thanh khi đổi tốc độ chỉ là xấp xỉ, bản export mới là chuẩn.
4. **`DubbingStudioViewModel`**: `ScrubTo`/`SeekRelative`/`UpdatePlayheadFromPlayer` chuyển sang thời gian timeline; thêm sự kiện `Edit*` và `Undo/Redo`; `SeekPlayer` effect đổi timeline → `(clipIndex, srcMs)`.
5. **SRT/`SubtitlesExportSheet`**: không cần đổi logic vì segment đã ở thời gian timeline.
6. **Gỡ giả định một nguồn (làm ở E0/E1):** thêm `DubbingProject.resolveSourceUri(sourceId)`; đổi mọi chỗ đọc thẳng `sourceUriString` (`Phase1ExtractTranscribeRunner`, `Phase2DubRemuxRunner`, `DubbingProjectManager.thumbnailAt`, `DubbingStudioScreen.activeVideoUri`, `PaddleOcrSubtitleGateway`…) sang đi qua clip/nguồn. OCR phụ đề cứng và `extractAudio` chạy theo từng nguồn khi project có `mediaSources`. Không đổi nghĩa `sourceUriString` để project cũ không vỡ.
7. **`MediaProcessor`**: thêm `val videoEdit: VideoEditGateway?` (hoặc inject riêng ở `AppContainer`); hàm cũ giữ nguyên chữ ký.

---

## 7. Giao diện Studio

Bố cục hiện tại (rail 58 dp · preview + inspector · `TransportBar` 40 dp · timeline cao 136–236 dp) rất thấp theo chiều dọc, nên **không** thêm hàng công cụ ngang riêng.

- **Công tắc chế độ** trong `StudioToolRail`: `Lồng tiếng` | `Dựng`. Chế độ `Dựng` thay `SegmentInspector` bên phải preview bằng **`ClipInspector`**: hàng icon cuộn ngang (48 dp, cùng phong cách thanh icon của `SegmentInspector`) + vùng thuộc tính bên dưới.
  - Không chọn clip: `Thêm clip` (E1, mở Photo Picker/SAF như màn Home, chèn tại playhead hoặc cuối timeline), `Phân tích clip mới` (khi có clip chưa có lời thoại), `Tỉ lệ khung`, `Nền`, (E3) `Chữ`, `Nhạc`, `Ảnh`.
  - Chọn clip: `Chia`, `Xóa`, `Nhân đôi`, `Tốc độ`, `Âm lượng`, `Xoay`, `Lật`, `Cắt khung`, `Đóng băng`, (E3) `Bộ lọc`, `Chuyển cảnh`.
- Giữ giới hạn tổng thời lượng timeline như giới hạn import hiện tại (video `< 30 phút`); `Thêm clip` báo lỗi nếu vượt.
- **`TransportBar`**: thêm `Hoàn tác`/`Làm lại` cạnh nút zoom.
- **`MultiTrackTimeline`**: tách track Video thành `VideoClipLane`; mỗi clip là khối có thumbnail, viền chọn, hai **handle trim** (vùng chạm rộng 28 dp mỗi bên, ưu tiên cao hơn thân clip và hơn scrub), long-press để kéo sắp xếp, **snap** vào playhead/biên clip/biên segment trong ~8 dp kèm haptic. Các lane Dub/Original/Sub tự di chuyển theo vì dùng thời gian timeline. Cử chỉ kéo ngang đang dùng để scrub nên cần thứ tự ưu tiên hit-test rõ: handle > thân clip > thước/scrub.
- **Xuất video** (`SubtitlesExportSheet`): thêm mục `Chế độ xuất`: `Nhanh (giữ chất lượng)` / `Dựng lại (re-encode)` + độ phân giải/fps/bitrate + codec `H.264` / `HEVC · Beta` (chỉ hiện khi máy hỗ trợ). `AUTO` tự chọn Nhanh nếu hợp lệ, ngược lại cảnh báo thời gian xử lý lâu hơn và dung lượng có thể đổi. Cùng chỗ này sẽ nhận tùy chọn "Đốt phụ đề cứng" ở E3.
- **Giao diện sáng/tối:** màu clip, handle, đường snap lấy từ token (thêm vào `NexoColors`: `clipVideo`, `clipVideoSelected`, `trimHandle`, `trimHandleOn`, `snapLine`), thay hai mã màu `videoAccent` đang hardcode trong `MultiTrackTimeline`.
- **Chuỗi:** thêm vào `values/strings.xml` (vi) và `values-en/strings.xml` (en), tiền tố `dubbing_edit_*`.
- **Test tag mới:** `edit_mode_toggle`, `edit_undo`, `edit_redo`, `edit_toolbar_split`, `edit_toolbar_delete`, `edit_toolbar_speed`, `edit_trim_handle_start`, `edit_trim_handle_end`, `timeline_clip_<id>`; giữ nguyên toàn bộ tag `timeline_*` hiện có.

---

## 8. Kiểm thử

| Tầng | Nội dung | Chạy ở đâu |
|---|---|---|
| `:core:common` JVM | `EditOpsTest`, `TimelineMapperTest`, `RemapSegmentsTest` (split/trim/delete/move/duplicate/speed, **thêm clip đa nguồn**, bất biến mục 3.3, project cũ đồng nhất) | `./gradlew :core:common:test` |
| `:core:model` | Serialization tương thích ngược (project JSON cũ → mới, `ignoreUnknownKeys`) | JVM |
| C++ host (`dsp/`, `plan/`) | WSOLA (độ dài đầu ra theo speed, không clip biên), resampler, mixer **so với vector vàng Kotlin**, `timeline_math`, `wav_io`, validate plan | `ctest` trên Linux, không NDK |
| `:core:media` | `RoutingVideoEditGatewayTest` (bảng route, fallback khi `UNSUPPORTED`), `Media3` fallback bằng fake | JVM/Robolectric |
| `:feature:dubbing:impl` | `EditModeViewModelTest` (undo/redo, vô hiệu hóa cache), `DubbingStudioEditRobolectricTest` (toggle chế độ, toolbar, theme sáng/tối), mở rộng `MultiTrackTimelineSubtitleTest` | Robolectric `@Config(sdk = [36])` |
| Thiết bị thật (checklist thủ công/instrumented) | Ghép 2 video khác tỉ lệ/fps/rotation; HEVC Beta bật/tắt và tự quay về H.264; Passthrough khớp keyframe; GL re-encode 1080p30; video dọc có rotation 90; VFR; đổi tốc độ; hủy giữa chừng; `:native` bị kill khi export; Photo Picker URI trong `:native`; máy `SDK_INT 24–25` (fallback); HDR (fallback) | Thủ công |

---

## 9. Lộ trình & nghiệm thu(tôi sẽ tự test trực tiếp trên thiết bị rồi đưa ra phản hồi)

- **E0 — Nền móng.** Gỡ giả định một nguồn (`resolveSourceUri`, `MediaSource`), module native + stub, JNI `probe`, IPC `9–12`, `RemoteVideoEditGateway`, `RoutingVideoEditGateway`, model + `EditOps` + remap + test, Media3 fallback khung. *Nghiệm thu:* build native tắt vẫn xanh; project cũ không đổi hành vi sau refactor nguồn; build native bật gọi được `nativeProbeMedia` qua `:native`; project cũ mở y hệt.
- **E1 — Cắt ghép.** UI chia/trim/xóa/sắp xếp/nhân đôi/**thêm clip từ video khác**/undo/redo, preview playlist, `renderTimelineAudio`, passthrough + GL re-encode cơ bản, tích hợp Phase 1/2, banner "cần xuất lại". *Nghiệm thu:* video 5 phút cắt 3 chỗ xuất ra đúng độ dài; ghép thêm một video khác tỉ lệ vẫn ra một file đúng canvas; A/V lệch < 100 ms (cùng ngưỡng `isSignificantAvDrift`), lời thoại khớp hình sau remap.
- **E2 — Tinh chỉnh clip.** WSOLA, tốc độ/âm lượng/fade, xoay/lật/crop/canvas, đóng băng, compositor preview dùng chung, thumbnail strip, port mixer. *Nghiệm thu:* mixer khớp vector vàng; preview và export cùng hình ở các khung kiểm tra.
- **E3 — Lớp phủ & hiệu ứng.** Chữ/sticker, LUT, transition, thêm ảnh/nhạc, đốt phụ đề cứng. *Nghiệm thu:* phụ đề cứng khớp `VideoPreviewPane`; transition không rơi khung trên máy giới hạn decoder.

Sau mỗi giai đoạn cập nhật `docs/CODEBASE_MAP.md` (module `:core:media` native, tin nhắn IPC mới, bảng test) và mục tương ứng trong `beta.md`.

---

## 10. Rủi ro & quyết định cần chốt

**Rủi ro**
- Đổi tốc độ/cắt làm lệch dub đã căn khớp → chấp nhận `needsReview` + `OVERFLOW` rewrite thay vì tự sửa im lặng.
- Re-encode video dài (≤ 30 phút) tốn pin/nhiệt: bắt buộc chạy trong foreground service, có tiến độ, ETA và hủy.
- Passthrough chỉ đúng với H.264 một nguồn khớp keyframe; còn lại phải re-encode. Xuất HEVC còn Beta, phụ thuộc encoder từng máy.
- Ghép nhiều nguồn: khác fps/rotation/sample rate, và quyền URI của từng nguồn trong `:native`.
- Số decoder đồng thời khác nhau theo SoC (ảnh hưởng transition E3).
- Kích thước/độ chẵn của encoder, VFR, rotation metadata dễ gây lệch hình — cần test trên nhiều máy.
- `SDK_INT 24–25` và HDR chỉ có fallback Media3, tính năng hạn chế.

**Quyết định đã chốt (2026-12-20)**
1. Track chính liền mạch (magnetic); chưa làm khoảng trống hay lớp video chồng.
2. Thêm clip từ video khác nằm trong **E1**, nên giả định một nguồn duy nhất bị gỡ ngay từ E0/E1.
3. Tốc độ 0.25x–4x; xuất H.264 trước, **HEVC là Beta** (mục 2.1).

---

## 11. Danh sách file dự kiến thêm/sửa

**Thêm:** `core/model/.../EditModels.kt` (gồm `MediaSource`) · `core/common/.../{TimelineMapper,EditOps,RemapSegments}.kt` · `core/media/.../edit/{NativeEditBridge,NativeVideoEditEngine,Media3VideoEditEngine,RoutingVideoEditGateway,EditContracts}.kt` · `core/media/src/main/cpp/**` (mục 4.2) · `core/speech/.../ipc/RemoteVideoEditGateway.kt` · `feature/dubbing/impl/.../studio/{ClipInspector,VideoClipLane,AddClipPicker}.kt` · test tương ứng mục 8.

**Sửa:** `core/model/.../DubbingModels.kt` (field mới trong `DubbingProject`) · `core/media/build.gradle.kts` · `core/media/.../MediaContracts.kt` · `core/speech/build.gradle.kts` (dependency `:core:media`) · `core/speech/.../ipc/{NativeWorkerProtocol,NativeWorkerService}.kt` · `app/.../AppContainer.kt` · `feature/dubbing/impl/.../{DubbingStudioScreen,DubbingStudioViewModel}.kt` · `studio/{StudioToolRail,TransportBar,timeline/MultiTrackTimeline}.kt` · `studio/sheets/SubtitlesExportSheet.kt` · `repository/{Phase1ExtractTranscribeRunner,Phase2DubRemuxRunner,DubbingProjectManager}.kt` · `core/ui/.../NexoColors.kt` · `res/values*/strings.xml` · `docs/CODEBASE_MAP.md`, `beta.md`.
