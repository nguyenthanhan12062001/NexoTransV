# NexoTransV — Nâng cấp lớn (đã duyệt)

Thứ tự đề xuất: **1 → 3 → 2 → 4**, mục 5 làm xen kẽ khi có chỗ, mục 6 làm sau khi tách process native. Mục 1 và 3 độc lập nhau và cho cải thiện cảm nhận rõ nhất. Mục 4 là thay đổi kiến trúc nên làm khi các engine đã ổn định.

---

## 1. Tách giọng khỏi nhạc nền, thay hẳn thoại gốc

**Hiện trạng:** Thoại Trung gốc chỉ bị ducking xuống khoảng 25% (`StreamingAudioEngine.mixMonoTracksStreaming`), nên vẫn nghe chồng lên giọng Việt. Bản mix cũng đang là mono.

**Hướng làm:**
- Chạy model tách giọng dạng ONNX (họ Demucs / MDX-Net bản nhẹ) bằng ORT đã có sẵn trong dự án.
- Giữ track nhạc nền và hiệu ứng (stem "không có giọng"), bỏ hẳn tiếng gốc, rồi mix giọng lồng lên trên.
- Mix theo từng kênh stereo để giữ chất lượng âm thanh gốc.
- Thêm một bước vào Phase 1 (sau `extractAudio`), lưu stem vào thư mục dự án.

**Kết quả:** Giữ được nhạc và hiệu ứng, không còn tiếng gốc chồng. Đây là khác biệt lớn nhất người dùng nghe được ngay.

---

## 2. Lồng tiếng nhiều nhân vật và giữ giọng

**Hiện trạng:** Mọi câu đều dùng một giọng (`speakerId`).

**Điểm tựa đã có trong code:**
- CMake đang tắt `SHERPA_ONNX_ENABLE_SPEAKER_DIARIZATION`; bật lên là có phân tách người nói.
- JNI `nativeSynthesizeChunk` đã có tham số `referenceAudioPath`.
- VieNeu có `voices_turbo.json`.

**Luồng mới:**
1. Diarization trên audio (hoặc stem giọng từ mục 1) để gán người nói cho từng `DubSegment`.
2. Gom theo người nói.
3. Gán giọng có sẵn, hoặc clone từ đoạn tham chiếu.
4. Truyền vào TTS theo từng người nói.
5. Thêm bước chuyển cảm xúc và nhịp nói nếu model hỗ trợ.

**Cần làm thêm:** Thêm `speakerLabel` vào `DubSegment`, UI chọn giọng theo từng người nói trong `DubbingStudioScreen`.

---

## 3. Dịch có ràng buộc thời lượng và ngữ cảnh

**Hiện trạng:** `translateBatch` dịch từng câu độc lập bằng model 1.8B hoặc 0.5B, rồi mới đo xem có vừa khung không (`AnchorTimeAligner`).

**Nên đảo lại:**
- Đưa ngân sách số âm tiết của từng khung thời gian vào prompt, dịch ngay trong giới hạn đó.
- Dùng cửa sổ ngữ cảnh các câu lân cận, kèm bảng thuật ngữ và tên riêng nhất quán toàn video.
- Câu nào vẫn OVERFLOW thì dịch lại tự động, ưu tiên bản ngắn gọn hơn.
- Hiệu chỉnh ước lượng thời lượng theo giọng thật (synth thử vài câu đầu để lấy tốc độ trung bình) thay cho hằng số `225ms/từ`.

**Kết quả:** Giải quyết gốc rễ việc câu dài, thay vì chỉ tăng tốc rồi cắt cứng.

---

## 4. Pipeline streaming và xem trước lồng tiếng ngay trong player

**Hiện trạng:** Hai phase chặn. Phase 1 xong mới duyệt được, Phase 2 xong mới nghe được kết quả.

**Kiến trúc mới:**
- ASR → dịch → TTS chạy theo producer-consumer, chồng lên nhau.
- Dùng một `AudioProcessor` của Media3 trộn track lồng tiếng theo thời gian thực khi phát, để người dùng nghe thử ngay khi vừa sửa câu, không cần xuất.
- Cache TTS theo hash (text, speaker, engine, tốc độ) để chỉ synth lại đoạn đã đổi.
- Chỉ xuất MP4 khi chốt bản cuối.

**Lưu ý:** Làm sau khi các engine (mục 1 đến 3) đã ổn định.

---

## 5. Dùng thêm OCR phụ đề cứng

**Vấn đề:** Video Trung thường có phụ đề đốt sẵn vào hình. ASR dễ sai với tên riêng và nhiễu nền.

**Hướng làm:**
- OCR khung hình (ML Kit hoặc PaddleOCR) tại vùng phụ đề để lấy văn bản và mốc thời gian.
- Đối chiếu ASR với OCR để sửa lỗi nhận dạng và căn mốc thời gian chuẩn hơn.
- Bật tuỳ chọn khi phát hiện video có phụ đề cứng; bỏ qua nếu không có.

**Kết quả:** Với video có phụ đề, đây là bước nhảy chất lượng đầu vào lớn.

---

## 6. Đa ngôn ngữ giao diện app

**Hiện trạng (đếm trong code, ước lượng theo dòng):**
- `strings.xml` chỉ có khoảng 18 chuỗi; chỉ có thư mục `values` (tiếng Việt), chưa có `values-en` hay ngôn ngữ nào khác.
- Chỉ có 6 chỗ dùng `stringResource` / `getString`, trong khi khoảng 261 dòng code chứa chuỗi tiếng Việt viết thẳng: `feature/dubbing/impl` ~158, `settings` ~33, `models` ~35, `core` ~20 (chủ yếu thông báo lỗi), `app` ~8.
- Chưa có bộ chọn ngôn ngữ (`setApplicationLocales` / `LocaleManager`) và chưa khai báo `localeConfig`.

**Các bước:**
1. **Chuyển chuỗi vào `strings.xml`.** Thay chuỗi viết thẳng bằng `stringResource(R.string...)` trong Compose. Dùng placeholder (`%1$d`) và `plurals` cho chuỗi có số, như "Đang dịch $done / $total câu".
2. **Xử lý thông báo lỗi từ tầng `core`.** Repository, engine và service đang trả `message` tiếng Việt viết thẳng trong `Result.failure(...)`, mà module `core` không có `Context`. Đổi lỗi thành mã hoặc sealed class (`AppError` đã có sẵn trong `:core:model`) kèm tham số, để UI dịch ra chuỗi theo ngôn ngữ hiện tại. Thông báo của foreground service cũng cần đi qua `getString`. Đây là bước khó nhất.
3. **Thêm `values-en`** (và các ngôn ngữ khác nếu muốn). Nên bắt đầu bằng tiếng Anh.
4. **Bộ chọn ngôn ngữ trong Settings.** Dùng `AppCompatDelegate.setApplicationLocales` (hoặc `LocaleManager` trên Android 13+), kèm `res/xml/locales_config.xml` để hệ thống hiện ngôn ngữ của app trong cài đặt máy. Mặc định theo ngôn ngữ hệ thống.
5. **Kiểm tra bố cục.** Chuỗi ngôn ngữ khác dài ngắn khác tiếng Việt, cần xem lại giao diện landscape, header và các nút để tránh bị cắt chữ. Cập nhật các test Robolectric đang so chuỗi tiếng Việt.

**Lưu ý thứ tự:** Làm sau khi tách process native, vì cả hai cùng đổi cách báo lỗi (bước 2).

---

## Phụ lục: SHA256 model đã lấy được

Dùng để thêm `sha256` vào `ModelCatalogDefaults.kt` và kiểm tra trước khi `renameTo` trong `DefaultModelCatalogRepository`.

| File | Kích thước | SHA256 |
|---|---|---|
| `silero_vad_v5.onnx` | 2.313.101 byte | `6b99cbfd39246b6706f98ec13c7c50c6b299181f2474fa05cbc8046acc274396` |
| `vi_VN-vais1000-medium.onnx` | ~63.2 MB | `ec7c89e2c85f4d1edc24b6120c18aaf1bda614f06b511567eb9c7c0de15e2dab` |
| `tokens.txt` (SenseVoice zh-en-ja-ko-yue) | 315.894 byte | `f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc` |
| `tokens.txt` (Piper vi_VN vais1000) | 921 byte | `87c8ef66eae5473ed0cc0366b3964c736ca6c5f676c979522ea31234e47430b9` |

**Nguồn:** `silero_vad_v5.onnx` và hai `tokens.txt` được tính trực tiếp từ file tải về; hash `vi_VN-vais1000-medium.onnx` lấy từ trang Git LFS của HuggingFace (chưa tự tải để đối chiếu).

**Chưa có hash (3 file VieNeu):** `vieneu_turbo.gguf`, `moss_audio_tokenizer_nano_48k.onnx`, `voices_turbo.json` — các URL `pnnbao-ump/VieNeu-TTS-Turbo` trả về HTTP 401, nhiều khả năng repo đã bị gỡ hoặc đổi tên. Cần chọn lại bản VieNeu (v2 GGUF hoặc v3 ONNX) và kiểm tra `vieneu_engine.cpp` trước khi ghim hash.

**Cảnh báo:** Hash `e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855` là SHA256 của dữ liệu rỗng (0 byte), do tải lỗi — không được dùng.

---

