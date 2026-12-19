# NexoTransV — Các vấn đề cốt lõi (đợt 1)

> Kết quả đọc code, chưa build/chạy test.

## Nghiêm trọng

### 1. Hai hàm native nặng nhất không có `try/catch`
- **Vị trí:** `core/speech/src/main/cpp/src/nexo_tts_jni.cpp` — `nativeRunVadAsrJson`, `nativeTranslateBatch`.
- **Vấn đề:** `nativeInitModel` và `nativeSynthesizeChunk` có bắt exception, hai hàm này thì không. Nếu `std::bad_alloc` (video dài, hết RAM) hoặc ORT/llama ném exception, nó thoát qua JNI → `std::terminate` → app chết, thay vì trả `Result.failure`.
- **Cách sửa:** Bọc `try/catch (const std::exception&)` và `catch (...)` như `nativeSynthesizeChunk`, gọi `setLastError(...)` rồi trả `nullptr`.

### 2. Tải model không kiểm tra toàn vẹn
- **Vị trí:** `feature/models/impl/.../DefaultModelCatalogRepository.kt`, `ModelCatalogDefaults.kt`.
- **Vấn đề:** Chỉ kiểm tra `expectedMinBytes` (kích thước tối thiểu), không có SHA256 hay so khớp kích thước chính xác. File hỏng nhưng đủ dài vẫn được nhận là model hợp lệ rồi đưa vào native; sherpa-onnx thường gọi `exit()` khi gặp model sai, làm cả app thoát.
- **Cách sửa:** Thêm `sha256` (hoặc `expectedSize`) cho từng file trong catalog, kiểm tra trước khi `renameTo`. Có thể đối chiếu `Content-Length` với số byte đã ghi.

### 3. Xoá project khi pipeline đang chạy thì project "hồi sinh"
- **Vị trí:** `DefaultDubbingRepository.deleteProject` / `cancelActivePipeline` / `markCancelled`.
- **Vấn đề:** `deleteProject` gọi cancel (bất đồng bộ) rồi xoá thư mục ngay. Pipeline bắt `CancellationException` hoặc `failOrCancel` → `markCancelled` → `upsertProject`, ghi lại `project.json` và đưa project vào danh sách.
- **Cách sửa:** `activeJobs[projectId]?.cancelAndJoin()` trước khi xoá, hoặc thêm cờ `deletedIds` để `upsertProject` bỏ qua project đã xoá.

### 4. Piper + `speedOverride` bị tăng tốc hai lần
- **Vị trí:** `DefaultDubbingRepository.executePhase2`, `AnchorTimeAligner.planFinalPlacement`.
- **Vấn đề:** Với Piper, `nativeSpeed = recommendedSpeed` (đã gồm `speedOverride`) được truyền vào TTS native. Sau đó `planFinalPlacement` lại dùng `finalStretch = speedOverride ?: requiredStretch` → time-stretch thêm một lần nữa. Ví dụ 1.4 × 1.4 ≈ 1.96, bị kẹp ở 1.8.
- **Cách sửa:** Với Piper, không truyền `speedOverride` vào `planFinalPlacement` (chỉ stretch theo `requiredStretch` từ độ dài thực tế sau TTS), hoặc chỉ áp tốc độ ở một nơi.

## Cần kiểm chứng

### 5. "Fast Remux" có thể đang re-encode video
- **Vị trí:** `AndroidMediaProcessor.remuxVideoWithAudio`.
- **Vấn đề:** `Composition` hai sequence (video + WAV) trong Transformer mặc định thường transcode video. Video 30 phút có thể rất chậm và nóng máy.
- **Việc cần làm:** Đo thử với video dài; xem xét transmux video nếu Media3 hỗ trợ cho cấu hình này.

### 6. Bản mix ra là mono
- **Vị trí:** `extractAudio` và `StreamingAudioEngine.mixMonoTracksStreaming`.
- **Vấn đề:** Cả hai đều downmix mono, nên mất stereo và nhạc nền stereo của video gốc.

## Nhỏ hơn nhưng nên sửa

- **Cắt cứng giọng khi TTS dài hơn khung:** mixer cắt tại `maxDurationMs` không có fade → tiếng bụp, mất cuối câu. `timeStretchWav(...).getOrDefault(...)` còn nuốt lỗi âm thầm.
- **`activeJobs` dùng chung Phase 1 và Phase 2:** check-then-put không atomic; gọi Phase 2 khi Phase 1 đang chạy sẽ nhận kết quả của Phase 1.
- **`mergeWithNextSegment`:** `isMuted = curr.isMuted && next.isMuted` làm câu đã mute, khi gộp với câu chưa mute, có text bị mute quay lại.

## Phần đã ổn

- Cancel và `nativeBeginSession` được gọi đúng ở cả bốn engine.
- JNI không rò local ref; `g_engine_mutex` dùng nhất quán.
- Ghi `project.json` qua file tạm rồi đổi tên.
- Mixer chạy streaming theo chunk; đặt clip theo mốc thời gian gốc nên không bị lệch dồn.
- Cấu hình foreground service và các file XML hợp lệ.

---

# Đề xuất nâng cấp cốt lõi

## 1. Chạy native nặng trong process riêng (`android:process`)
- ASR và LLM chạy trong process riêng thì `exit()`, OOM hay exception không giết UI; app chỉ cần báo lỗi và cho thử lại.
- Đây là lớp bảo vệ gốc cho mục 1 và 2 ở phần lỗi nghiêm trọng, đáng giá hơn vá từng chỗ.
- **Nên làm trước.**

## 2. Remux không re-encode bằng `MediaMuxer`
- Mã hoá bản mix sang AAC bằng `MediaCodec`, rồi copy sample video gốc sang `MediaMuxer` mà không giải mã lại.
- Nhanh hơn nhiều và ít nóng máy hơn so với Transformer (xem mục 5 phần "Cần kiểm chứng").
- Cho phép ghi nhiều track âm thanh.

## 3. Cache TTS theo nội dung
- `executePhase2` hiện synth lại toàn bộ câu mỗi lần xuất, dù `synthesizedAudioPath` đã được lưu.
- Đặt tên file theo hash của (text, speaker, engine, tốc độ native) và dùng lại nếu file còn.
- Khi người dùng sửa vài câu rồi xuất lại, thời gian giảm đáng kể.

## 4. Cải thiện xử lý câu quá dài (OVERFLOW)
- Hiện chỉ tăng tốc tối đa 1.6 lần rồi cắt cứng.
- Nhờ LLM dịch lại ngắn gọn hơn cho riêng các câu OVERFLOW.
- Cho câu mượn khoảng lặng liền kề (đã có `slotMs`, chỉ cần nới).
- Hiệu chỉnh ước lượng thời lượng theo giọng thật thay cho hằng số `225ms/từ`: synth thử vài câu đầu để lấy tốc độ trung bình.

## 5. Pipeline có checkpoint
- Phase 1 trên video dài có thể mất hàng chục phút.
- Lưu kết quả từng bước (PCM, segment ASR, bản dịch từng lô) để nếu app bị kill thì tiếp tục từ chỗ dừng.
- Làm download model thật sự resume bằng `Range` (mô tả trong `CODEBASE_MAP` nói có resume nhưng code hiện ghi lại từ đầu mỗi lần) và thêm SHA256.

## Hướng lớn hơn, làm sau
- Tách giọng khỏi nhạc nền để giữ nhạc và hiệu ứng nguyên vẹn. Hiện thoại gốc chỉ bị ducking xuống khoảng 25%, nên vẫn nghe tiếng gốc chồng lên giọng lồng.
- Mix theo từng kênh stereo để giữ chất lượng âm thanh gốc.
- Cần thêm một model nặng, nên chỉ làm khi các mục trên đã ổn.
