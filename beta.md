# Tính năng dự kiến (Beta / Tương lai)

Tài liệu này ghi nhận các tính năng đã được người dùng đồng ý để dành cho các phiên bản tương lai (chưa triển khai trong bản hiện tại).

## 1. Đốt phụ đề cứng tiếng Việt lên hình video (Subtitle Burn-In)

- **Trạng thái:** Đã triển khai (E3 Studio + `OverlayBitmapRasterizer` + `SubtitlesExportSheet`).
- **Mô tả:** Cho phép bật công tắc đốt phụ đề tiếng Việt (và tùy chọn song ngữ) trực tiếp lên khung hình video đầu ra (`.mp4`) trong `SubtitlesExportSheet` (`burn_in_subtitles_switch`, `burn_in_bilingual_switch`), đồng thời hỗ trợ chế độ xuất Nhanh / Nén lại / Tự động và codec H.264 hoặc `HEVC · Beta`.

## 2. Nguồn dịch miễn phí dự phòng thứ 2 không cần API Key (`Pollinations / openai-fast`)

- **Trạng thái:** Tạm hoãn (tham khảo từ mục B6).
- **Mô tả:** Tích hợp thêm nhà cung cấp miễn phí không cần API key thứ hai (`https://text.pollinations.ai/openai`, model `openai-fast`) làm phương án dự phòng tự động khi **Kilo Free** chạm hạn mức miễn phí theo giờ (`PROMOTION_MODEL_LIMIT_REACHED`) trong trường hợp thiết bị chưa tải model Offline GGUF và người dùng chưa nhập Gemini API Key.
- **Lý do hoãn:** Giới hạn tốc độ thực tế của Pollinations khá chậm (~4 req/phút), phù hợp hơn với clip ngắn hoặc dịch lại lẻ vài câu phụ đề hơn là video dài hàng trăm dòng thoại.
- **Hướng kỹ thuật đề xuất:**
  - Bổ sung một `PollinationsApiTranslationEngine` (tái sử dụng định dạng OpenAI-compatible của `KiloApiTranslationEngine`) và nối vào chuỗi dự phòng của `RoutingTranslationEngine` (`AUTO_SMART`: Gemini → Kilo Free → Offline GGUF → Pollinations, hoặc tùy chọn thủ công cho dịch lẻ).

## 3. Tùy chỉnh mức suy luận nâng cao & danh mục siêu dữ liệu `ModelsDev`

- **Trạng thái:** Tạm hoãn (tham khảo từ nhóm C).
- **Mô tả:** Cho phép người dùng chuyên sâu tùy chỉnh mức suy luận (`reasoning effort`: `none` / `low` / `medium` / `high`) cho từng model online, kết hợp đồng bộ siêu dữ liệu năng lực model (context window, khả năng reasoning, giới hạn output) từ danh mục cộng đồng `models.dev`.
- **Lý do hoãn:** Hiện tại NexoTransV đã mặc định tắt suy luận thừa (`reasoning.effort = "none"` cho các model cụ thể và bỏ qua cho `kilo-auto/*`) để dịch phụ đề nhanh và tránh cụt JSON; việc nhúng toàn bộ danh mục `models.dev` (~1MB JSON) và bộ quy tắc CEL là chưa cần thiết cho bài toán dịch phụ đề theo lô.

## 4. Dịch phụ đề trực tuyến theo luồng (SSE Streaming `stream: true`)

- **Trạng thái:** Tạm hoãn (tham khảo từ nhóm C).
- **Mô tả:** Bật chế độ `stream: true` (Server-Sent Events) khi gọi Kilo Free / Gemini API để cập nhật hiển thị từng câu phụ đề đang dịch theo thời gian thực trong `ProcessingOverlay`.
- **Lý do hoãn:** Dịch phụ đề hiện xử lý theo lô JSON có cấu trúc (`{"translations": [...]}`), cần hoàn tất payload để ánh xạ chính xác `id` và kiểm tra chất lượng (`TranslationQualityGuard`). Non-streaming với timeout 90 giây hiện gọn, ít lỗi parse và ổn định hơn.
- **Ghi chú:** Không đưa **OpenCode Zen** hay hệ thống `tool_calls` / `/responses` kiểu coding agent vào lộ trình vì Zen đã ngừng hỗ trợ anonymous free và không phù hợp với bài toán dịch phụ đề stateless.
