# Tính năng dự kiến (Beta / Tương lai)

Tài liệu này ghi nhận các tính năng đã được người dùng đồng ý để dành cho các phiên bản tương lai (chưa triển khai trong bản hiện tại).

## 1. Đốt phụ đề cứng tiếng Việt lên hình video (Subtitle Burn-In)

- **Trạng thái:** Tạm hoãn (sẽ làm trong tương lai).
- **Mô tả:** Kết xuất trực tiếp phụ đề tiếng Việt (và tùy chọn song ngữ) lên khung hình video đầu ra (`.mp4`), thay vì chỉ xuất file `.srt` rời đi kèm.
- **Lý do hoãn:** Hiện tại ưu tiên xuất file phụ đề `.srt` đi kèm (tốc độ nhanh, giữ nguyên chất lượng video gốc với Fast Remux, không tốn thời gian re-encode).
- **Hướng kỹ thuật đề xuất:**
  - Sử dụng **Media3 Transformer `OverlayEffect`** với `BitmapOverlay` / `TextOverlay` vẽ theo timestamp từng `DubbingSegment`.
  - Hỗ trợ tùy chỉnh kiểu chữ (cỡ chữ, màu chữ, viền đen/hộp nền mờ, lề dưới) tương ứng với khung hiển thị trên `VideoPreviewPane`.
  - Cho phép người dùng chọn rõ giữa:
    1. **Nhanh (Fast Remux + file `.srt` rời)** — mặc định.
    2. **Đốt phụ đề cứng (Re-encode)** — hiển thị cảnh báo thời gian xử lý lâu hơn và dung lượng có thể thay đổi.
