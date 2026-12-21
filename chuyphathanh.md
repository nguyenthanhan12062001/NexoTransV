# Lưu ý phát hành (Chuyển phát hành)

Tài liệu này tập hợp các ghi chú phát hành, tài nguyên tạm đóng gói vào APK, các tính năng tạm hoãn, và các hạng mục cần kiểm chứng trên CI/NDK + thiết bị thật trước khi phát hành chính thức.

---

## 1. Ghi chú tài nguyên đóng gói tạm vào APK (Cần tối ưu trước bản phát hành chính thức)

- **Quyết định hiện tại:** Trước mắt nhúng (bundle) trực tiếp các font tiếng Việt (`res/font/`), mẫu chữ động, hiệu ứng/sticker thủ tục, bộ LUT màu nhỏ, và preset xuất video vào APK để dùng ngay offline mà không phải tải thêm.
- **Lưu ý phát hành:** Trước khi phát hành rộng rãi trên kho ứng dụng, cần rà soát lại dung lượng APK, giấy phép thương mại/OFL từng font & tài nguyên, và cân nhắc chuyển các gói tài nguyên lớn (sticker ảnh, gói SFX, LUT 3D nặng) sang tải tùy chọn qua **Models Hub**.

---

## 2. Yêu cầu thiết bị & tương thích

- **Tính năng dựng nâng cao (đa lớp, keyframe, mask, blend, chroma key, effect stack):** Yêu cầu **Android 8.0 (SDK ≥ 26)** và engine native `libnexo_edit.so` (không HDR). Trên thiết bị SDK 24–25 hoặc video HDR, `RoutingVideoEditGateway` fallback về Media3 cho tập tính năng cơ bản và báo rõ `UNSUPPORTED` với các tính năng vượt khả năng fallback.
- **Giới hạn decoder phần cứng khi nhiều lớp video (PiP):** Tùy máy thường chỉ hỗ trợ đồng thời 2–4 luồng `AMediaCodec`. Khi vượt giới hạn phần cứng cần tiền render (pre-comp) hoặc hiển thị cảnh báo cho người dùng.
- **Kiểm chứng bắt buộc trên CI/NDK & máy thật:**
  - Biên dịch đầy đủ `libnexo_edit.so` và `libnexo_tts.so` với `-PnexoEnableNativeBuild=true`.
  - Xác nhận shader GLES3 (`frame_compositor.cpp`: blend/mask/chroma/color adjustments/LUT/effects), xuất video `H.264`/`HEVC`, và khớp preview↔export.
  - Xác nhận `sherpa_asr_engine.cpp` trả `tokens`/`timestamps` thực tế từ model SenseVoice hiện tại (có fallback ước lượng theo âm tiết/ký tự ở Kotlin nếu model không xuất timestamps).
  - Xác nhận ghi âm Voiceover (`RECORD_AUDIO` xin quyền runtime) và tách giọng Spleeter ngay trên clip trên thiết bị thật.

---

## 3. Hạng mục tạm hoãn / Để làm cuối cùng

### 3.1 Công cụ thông minh nặng (Smart AI Tools — Giai đoạn 7)
Các tính năng sau **chủ đích để làm cuối cùng** sau khi lõi dựng video ổn định (không nhồi model AI nặng vào APK, khi triển khai phải đi qua Models Hub):
- **Auto reframe** (theo dõi chủ thể đổi tỉ lệ khung, tự sinh keyframe vị trí/scale).
- **Remove background** (phân đoạn người bằng model ONNX như MODNet/RVM).
- **Motion tracking** (bám đối tượng bằng keyframe).
- **Stabilize** (chống rung video).
- **AI Denoise / Enhance / Upscale**.

---

## 4. Nội dung chuyển từ `beta.md` (Tính năng dự kiến Beta / Tương lai)

### 4.1 Đốt phụ đề cứng tiếng Việt lên hình video (Subtitle Burn-In)
- **Trạng thái:** Đã triển khai (E3 Studio + `OverlayBitmapRasterizer` + `SubtitlesExportSheet`).
- **Mô tả:** Cho phép bật công tắc đốt phụ đề tiếng Việt (và tùy chọn song ngữ) trực tiếp lên khung hình video đầu ra (`.mp4`) trong `SubtitlesExportSheet` (`burn_in_subtitles_switch`, `burn_in_bilingual_switch`), đồng thời hỗ trợ chế độ xuất Nhanh / Nén lại / Tự động và codec H.264 hoặc `HEVC · Beta`.

### 4.2 Nguồn dịch miễn phí dự phòng thứ 2 không cần API Key (`Pollinations / openai-fast`)
- **Trạng thái:** Tạm hoãn (tham khảo từ mục B6).
- **Mô tả:** Tích hợp thêm nhà cung cấp miễn phí không cần API key thứ hai (`https://text.pollinations.ai/openai`, model `openai-fast`) làm phương án dự phòng tự động khi **Kilo Free** chạm hạn mức miễn phí theo giờ (`PROMOTION_MODEL_LIMIT_REACHED`) trong trường hợp thiết bị chưa tải model Offline GGUF và người dùng chưa nhập Gemini API Key.
- **Lý do hoãn:** Giới hạn tốc độ thực tế của Pollinations khá chậm (~4 req/phút), phù hợp hơn với clip ngắn hoặc dịch lại lẻ vài câu phụ đề hơn là video dài hàng trăm dòng thoại.
- **Hướng kỹ thuật đề xuất:**
  - Bổ sung một `PollinationsApiTranslationEngine` (tái sử dụng định dạng OpenAI-compatible của `KiloApiTranslationEngine`) và nối vào chuỗi dự phòng của `RoutingTranslationEngine` (`AUTO_SMART`: Gemini → Kilo Free → Offline GGUF → Pollinations, hoặc tùy chọn thủ công cho dịch lẻ).

### 4.3 Tùy chỉnh mức suy luận nâng cao & danh mục siêu dữ liệu `ModelsDev`
- **Trạng thái:** Tạm hoãn (tham khảo từ nhóm C).
- **Mô tả:** Cho phép người dùng chuyên sâu tùy chỉnh mức suy luận (`reasoning effort`: `none` / `low` / `medium` / `high`) cho từng model online, kết hợp đồng bộ siêu dữ liệu năng lực model (context window, khả năng reasoning, giới hạn output) từ danh mục cộng đồng `models.dev`.
- **Lý do hoãn:** Hiện tại NexoTransV đã mặc định tắt suy luận thừa (`reasoning.effort = "none"` cho các model cụ thể và bỏ qua cho `kilo-auto/*`) để dịch phụ đề nhanh và tránh cụt JSON; việc nhúng toàn bộ danh mục `models.dev` (~1MB JSON) và bộ quy tắc CEL là chưa cần thiết cho bài toán dịch phụ đề theo lô.

### 4.4 Dịch phụ đề trực tuyến theo luồng (SSE Streaming `stream: true`)
- **Trạng thái:** Tạm hoãn (tham khảo từ nhóm C).
- **Mô tả:** Bật chế độ `stream: true` (Server-Sent Events) khi gọi Kilo Free / Gemini API để cập nhật hiển thị từng câu phụ đề đang dịch theo thời gian thực trong `ProcessingOverlay`.
- **Lý do hoãn:** Dịch phụ đề hiện xử lý theo lô JSON có cấu trúc (`{"translations": [...]}`), cần hoàn tất payload để ánh xạ chính xác `id` và kiểm tra chất lượng (`TranslationQualityGuard`). Non-streaming với timeout 90 giây hiện gọn, ít lỗi parse và ổn định hơn.
- **Ghi chú:** Không đưa **OpenCode Zen** hay hệ thống `tool_calls` / `/responses` kiểu coding agent vào lộ trình vì Zen đã ngừng hỗ trợ anonymous free và không phù hợp với bài toán dịch phụ đề stateless.

---

## 5. Hạng mục CHỈ DÙNG CHO BẢN CÁ NHÂN (Bắt buộc chỉnh sửa trước khi phát hành lên Google Play)

> **Cảnh báo:** Theo yêu cầu sử dụng cá nhân không phát hành, app hiện đang tận dụng quyền truy cập bộ nhớ rộng để quét trực tiếp toàn bộ thư viện `MediaStore` giống CapCut. **Trước khi đăng lên Google Play / Creator Program**, bắt buộc hoàn tác toàn bộ mục sau:

### 5.1 Quyền bộ nhớ rộng trong `app/src/main/AndroidManifest.xml`
Xóa 4 thẻ `<uses-permission>` sau:
- `android.permission.READ_MEDIA_VIDEO`
- `android.permission.READ_MEDIA_IMAGES`
- `android.permission.READ_MEDIA_VISUAL_USER_SELECTED`
- `android.permission.READ_EXTERNAL_STORAGE` (`android:maxSdkVersion="32"`)

### 5.2 Trình chọn Media (`StudioMediaPickerSheet.kt` & `MediaStoreScanner.kt`)
- **Hiện tại (Bản cá nhân):**
  - Tự động xin quyền runtime (`RequestMultiplePermissions`) và quét trực tiếp `MediaStore.Video.Media.EXTERNAL_CONTENT_URI` + `MediaStore.Images.Media.EXTERNAL_CONTENT_URI` (hỗ trợ cả chế độ cấp một phần trên Android 14+ qua `READ_MEDIA_VISUAL_USER_SELECTED`).
  - Hiển thị trực tiếp toàn bộ tab **Video**, **Ảnh**, **Album** (lưới 2 cột có ảnh bìa + số lượng tệp), thumbnail tải lười qua `loadThumbnail()`, thời lượng từ cột `DURATION`, xem trước toàn màn hình (phát video bằng `ExoPlayer` / phóng to ảnh).
- **Khi chuyển phát hành:**
  - Xóa hoặc vô hiệu hóa các hàm quét `MediaStore` (`scanDeviceMedia`, `queryVideos`, `queryImages`, `requiredMediaPermissions`) trong `MediaStoreScanner.kt`.
  - Chuyển `StudioMediaPickerSheet.kt` về thuần **Android Photo Picker không cần quyền** (`ActivityResultContracts.PickMultipleVisualMedia`) + **SAF** (`ActivityResultContracts.OpenMultipleDocuments`).

### 5.3 Rà soát thêm trước phát hành
- Kiểm tra lại `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` trong `AndroidManifest.xml` (Google Play hạn chế quyền này trừ khi app thuộc nhóm whitelist hợp lệ).
- Kiểm tra lại mục đích sử dụng `FOREGROUND_SERVICE_DATA_SYNC` và khai báo Data Safety / video demo nếu phát hành công khai.

