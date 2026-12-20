# NexoTransV — Đề xuất Tính năng Mới (`update.md`)

> Ghi chú dựa trên kiến trúc `docs/CODEBASE_MAP.md` (`v2.0.9` / `beta-v2.1.0-beta.10`). Tài liệu này chỉ tổng hợp đề xuất/ý tưởng để trao đổi, chưa triển khai code.

---

## 1. Hỗ trợ thêm nhiều ngôn ngữ nguồn video
**Hiện trạng trong codebase:** `SourceLanguage.kt` đã chừa sẵn `zh`, `yue`, `en`, `ja`, `ko`, `th`. Gói `asr-sensevoice-multi` vốn hỗ trợ sẵn `zh/yue/en/ja/ko`, nhưng `ocr-paddle-v4-zh` hiện chỉ dành cho tiếng Trung.

**Đề xuất chia 3 chặng:**
- **Chặng A — Mở khóa nhanh (không cần thêm model ASR mới):**
  - Kích hoạt chính thức `yue`, `en`, `ja`, `ko` (cùng chế độ `Tự nhận diện / Auto` của SenseVoice).
  - Chỉnh `TranslationQualityGuard` và `AsrSegmentRefiner` theo ngôn ngữ nguồn (tránh báo sai khi nguồn là tiếng Anh/Latin hoặc khác dấu câu với CJK).
- **Chặng B — Mở rộng tiếng Thái (`th`) và ngôn ngữ khác (`id`, `fr`, `es`, `ru`...):**
  - Bổ sung 1 gói ASR đa ngôn ngữ tùy chọn (như Whisper ONNX qua `sherpa-onnx` hoặc Direct-ORT), lọc model theo `supportedLanguages` trong `ModelCatalogDefaults`.
- **Chặng C — OCR theo ngôn ngữ:**
  - Map pack OCR tương ứng (`en`, `ja`, `ko`, `latin`) hoặc tự động ẩn/khóa nút OCR nếu ngôn ngữ đang chọn chưa có model OCR.
- **UX gợi ý:** Hiển thị badge tương thích (`ASR ✓ · Dịch ✓ · OCR ✓/—`) ngay tại chọn ngôn ngữ ở `WorkflowSetupScreen` & `Settings`.

---

## 2. Triển khai tách giọng / nhạc nền (Vocal Separation)
**Hiện trạng trong codebase:** Gần như đã dựng sẵn khung (`DubbingAudioConfig.enableVocalSeparation`, gói `sep-spleeter-2stems-fp16`, bước `VOCAL_SEPARATION` ở Phase 1, trộn `accompanimentStemPath` ở Phase 2), nhưng CMake đang tắt `NEXO_ENABLE_SOURCE_SEPARATION=OFF` và `AppContainer.kt` truyền `vocalSeparator = null`.

**2 hướng kỹ thuật để chọn:**
- **Hướng A (Khuyên dùng) — Chạy Direct-ORT trong Kotlin ở tiến trình `:native`:**
  - Chạy `vocals.fp16.onnx` + `accompaniment.fp16.onnx` trực tiếp qua `onnxruntime` (giống Silero VAD, PaddleOCR, VieNeu) kèm chia chunk ngắn (10–30 giây) + overlap-add STFT/iSTFT.
  - Thêm `MSG_SEPARATE_STEMS` vào `NativeWorkerProtocol` / `NativeWorkerService`.
  - *Ưu điểm:* Không phải nâng cấp `sherpa-onnx` từ `v1.12.10` lên `v2.0.2+` (tránh rủi ro vỡ build C++/NDK), dễ hủy giữa chừng, ít tốn RAM trên máy 4GB.
- **Hướng B — Nâng cấp `sherpa-onnx` lên `v2.0.2+`:**
  - Bật lại `sherpa_source_separation_engine.cpp` sẵn có.
  - *Nhược điểm:* Rủi ro xung đột API native với ASR/Diarization/TTS hiện tại.

**Cải tiến nghiệp vụ đi kèm:**
- Dùng **`vocals.wav` đã tách** làm đầu vào cho ASR (giúp nhận dạng thoại chính xác hơn hẳn với video nhạc to).
- Cache `stems/vocals.wav` & `stems/accompaniment.wav` trong thư mục project; tự fallback về `Auto-Ducking` nếu máy thiếu RAM hoặc tách lỗi.
- Trong `Audio & AI`, chuyển thành 3 chế độ rõ ràng: `Tắt (Auto-Ducking)` / `Giữ nhạc nền` / `Trộn 3 thanh (Giọng Việt · Giọng gốc · Nhạc nền)`.

---

## 3. Công cụ chỉnh sửa video cơ bản kiểu CapCut thời kỳ đầu
**Hiện trạng trong codebase:** Đã có sẵn `MultiTrackTimeline`, ExoPlayer live preview (`LiveDubOverlayAudioProcessor`), và `Media3 Transformer 1.11.1`. Hiện Phase 2 đang dùng **Fast Remux** (không encode lại video).

**Nguyên tắc kiến trúc quan trọng nhất:**
- Tách **2 đường xuất file**:
  1. Không có chỉnh sửa hình ảnh → giữ nguyên **Fast Remux** (xuất cực nhanh).
  2. Có cắt/tốc độ/crop/chữ/burn-in phụ đề → chạy **Media3 Transformer re-encode** (cho chọn `720p`/`1080p`, `30`/`60fps`).
- Mô hình **non-destructive**: không sửa file video gốc, preview trực tiếp bằng ExoPlayer + overlay Compose.
- Nên tách thành module mới `:feature:editor:{api,impl}` (hoặc model thuần Kotlin trong `:core:model`) để không làm phình lại `:feature:dubbing:impl`.

**Đề xuất phạm vi MVP kiểu CapCut đời đầu (xếp theo độ hữu ích thực tế):**
1. **Trim / Split / Delete clip trên timeline:** cắt intro/outro hoặc đoạn thừa (tự động dời lại mốc `DubSegment` theo vùng bị xóa — rất lợi nếu cắt trước khi chạy Phase 1).
2. **Tỷ lệ khung hình & Transform:** `Original`, `16:9`, `9:16`, `1:1`, `4:5`; `Fit` (nền đen/mờ) hoặc `Crop`, xoay `90°`, lật ngang.
3. **Tốc độ video:** chỉnh tốc độ toàn video hoặc theo clip đã tách (`0.5x – 4x`).
4. **Burn-in phụ đề tiếng Việt & Text/Logo overlay:** giải quyết luôn mục hoãn trong `beta.md` (chọn font, cỡ chữ, màu, viền/nền mờ, watermark PNG).
5. **Track nhạc nền (BGM) độc lập:** thêm file âm thanh từ SAF, chỉnh âm lượng, cắt đoạn, Fade In/Out (kết hợp rất hợp với tính năng #2).
6. **Undo / Redo:** lưu stack snapshot bất biến của trạng thái edit + segments (nhỏ gọn mà trải nghiệm giống CapCut hơn hẳn).
7. **Để pha sau MVP:** bộ lọc màu (Brightness/Contrast/Saturation) & chuyển cảnh cơ bản (`Fade`).

---

## Thứ tự triển khai gợi ý & Trạng thái
1. **[ĐÃ TRIỂN KHAI — Đợt 1] #1 Chặng A (`yue/en/ja/ko` + kiểm soát chất lượng & tương thích UI):**
   - Đã mở khóa `isReadyForMvp = true` cho `yue`, `en`, `ja`, `ko` (giữ `th = false` chờ gói ASR) kèm cờ `supportsSenseVoiceAsr`, `supportsBuiltInOcr`, `isCompactScript` trong `SourceLanguage.kt`.
   - Đã bổ sung kiểm tra sót chữ Kana (`ja`), Hangul (`ko`), Thai (`th`) trong `TranslationQualityGuard.kt`.
   - Đã chỉnh ngưỡng tách câu & nối chữ theo ngôn ngữ nguồn trong `AsrSegmentRefiner.kt`.
   - Đã hiển thị badge tương thích (`ASR ✓/— · Dịch ✓ · OCR ✓/—`) và khóa/cảnh báo OCR theo ngôn ngữ ở `SettingsScreen` & `WorkflowSetupScreen`.
2. **[ĐÃ TRIỂN KHAI — Đợt 2] #2 Tách giọng/nhạc nền (Hướng A Direct-ORT + IPC + Trộn 3 thanh):**
   - Đã thêm `SpleeterStftProcessor.kt` (STFT/iSTFT 4096/1024, Wiener mask, linear resample) và `SpleeterOnnxEngine.kt` chạy Direct-ORT theo chunk ~11.9s ở tiến trình `:native`.
   - Đã thêm `MSG_SEPARATE_STEMS = 8`, `RemoteVocalSeparatorGateway`, và gắn `vocalSeparator` vào `AppContainer.kt`.
   - Phase 1 cache `stems/vocals.wav` & `stems/accompaniment.wav`, resample `vocals.wav` → `stems/vocals_16k_mono.pcm` làm đầu vào cho ASR/Diarization, tự fallback về Auto-Ducking nếu thiếu model hoặc lỗi.
   - Đã thêm `VocalMixMode` (`AUTO_DUCK`, `KEEP_ACCOMPANIMENT`, `THREE_STEM_MIX`) + `originalVocalsVolume`, trộn 3 thanh trong `StreamingAudioEngine`, lưu DataStore, và cập nhật `AudioSettingsDialog`.
3. **[ĐỢT 3 — CHỜ TRIỂN KHAI / NHẮC SAU] #3 Editor kiểu CapCut đời đầu:**
   - Lộ trình nấc: `Trim/Split/Delete` → `Aspect Ratio/Crop` → `Subtitle Burn-in & Text` → `BGM` → `Color/Filter`.
   - Đề xuất bổ sung cần giữ lại để làm ở Đợt 3:
     - `TimelineRemapper` thuần Kotlin trong `:core:common` để dời/cắt mốc `DubSegment` khi xóa hoặc đổi tốc độ đoạn video.
     - `VideoEditPlan` bất biến trong `:core:model` (chỉ định đường Fast Remux vs Media3 Transformer re-encode).
     - `VideoEditorExporter` tách riêng khỏi `Phase2DubRemuxRunner`.
     - Auto-save bản nháp chỉnh sửa theo từng hành động & Undo/Redo snapshot.
     - Overlay khung **Safe Zone 9:16** khi canh phụ đề / text / watermark.

