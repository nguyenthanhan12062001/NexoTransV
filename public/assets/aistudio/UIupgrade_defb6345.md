# NexoTransV — Sắp xếp lại giao diện Studio cho dựng video (`UIupgrade.md`)

> Đi kèm `upgradeedit.md` (phần logic/native). Tài liệu này chỉ nói về **bố cục và hành vi giao diện** của `DubbingStudioScreen`, đối chiếu trực tiếp source `v2.0.9` / `beta-v2.1.0-beta.10`. Chưa triển khai code.

---

## 1. Nguyên tắc

1. **Không màu mè.** Không thêm màu mới ngoài một cặp token cho clip video, không thêm gradient, bóng đổ hay animation mới. Một màu nhấn duy nhất là `colorScheme.primary` (đang dùng cho chọn mục, playhead, nút chính). Nút CTA giữ nguyên `NexoGradientButton` hiện có, không thêm nút gradient nào khác.
2. **Bám kiến trúc hiện tại.** Giữ khung `Row[ StudioToolRail | Column[ StudioTopBar, workspace ] ]`, trong workspace là `preview + panel phải`, `TransportBar`, `MultiTrackTimeline`. Không tạo màn hình mới; dùng lại `NexoRailItem`, `NexoCard`, `NexoShapes`, `TimelineTrackRow`/`TrackLabelCell`, `pinnedEndAction`, `StudioRightSheet`.
3. **Hướng CapCut:** preview lớn ở giữa; thanh công cụ **hai cấp theo ngữ cảnh** (chưa chọn clip → công cụ chung; chọn clip → công cụ của clip, có nút quay lại); playhead cố định giữa timeline (đã có); chạm vùng trống để bỏ chọn; clip được chọn có khung và hai tay nắm trim; nút `+` ở cuối track video.
4. **Không mất chức năng cũ.** Chế độ Lồng tiếng giữ nguyên toàn bộ bố cục và test tag hiện có. Màn hình chỉ chạy ngang (`sensorLandscape`), giữ `displayCutout` insets, hỗ trợ sáng/tối qua `NexoTheme`.

---

## 2. Bản đồ thay đổi

| Thành phần | Quyết định | Ghi chú |
|---|---|---|
| `StudioToolRail` (58 dp, cuộn dọc, thu gọn được) | **Giữ, mở rộng** | Thêm công tắc chế độ + công cụ hai cấp (mục 4). Đây chính là "thanh công cụ dưới" của CapCut, xoay dọc cho màn hình ngang thấp. |
| `StudioTopBar` | **Giữ** | Chỉ đổi nhãn/hành vi nút chính khi dựng (mục 5). |
| `VideoPreviewPane` | **Giữ** | Chế độ Dựng cho chiếm toàn bộ bề ngang khi không mở panel. |
| `SegmentInspector` (thẻ 292 dp) | **Giữ cho chế độ Lồng tiếng** | Chế độ Dựng ẩn nó, thay bằng panel tham số khi cần. |
| `StudioRightSheet` (Dialog modal, scrim, rộng 320–396 dp) | **Giữ cho Xuất video** | **Không dùng** cho chỉnh tốc độ/âm lượng vì scrim che mất preview. |
| `TransportBar` (40 dp) | **Sửa nhỏ** | Thêm Hoàn tác/Làm lại. |
| `MultiTrackTimeline` | **Sửa** | Track Video thành các clip chọn được; thêm trim, sắp xếp, snap, nút `+` (mục 9). |
| Banner (`CompletionSummaryBanner`, `QuotaExhaustedBanner`, `DockedProcessingBanner`) | **Giữ** | Thêm một banner "cần xuất lại" cùng kiểu (mục 11). |
| **Mới:** `StudioDockedPanel` + `ClipToolPanel` | Thêm | Panel tham số không modal (mục 7). |
| **Mới:** `VideoClipLane`, `AddClipPicker` | Thêm | Tách khỏi `MultiTrackTimeline` (901 dòng). |

---

## 3. Bố cục tổng thể

### 3.1 Chế độ Lồng tiếng — không đổi

```
┌────┬─────────────────────────────────────────────────────────────┐
│Rail│ ‹ Tên project · meta                       ⚙  ⋮  [Dub & xuất]│ StudioTopBar
│    ├───────────────────────────────────┬─────────────────────────┤
│    │                                   │ SegmentInspector (292dp)│
│    │           Preview                 │                         │
│    ├───────────────────────────────────┴─────────────────────────┤
│    │ 00:12.3 / 02:10        ‹5s  ▶  5s›                  −   +   │ TransportBar
│    │ Video │ Gốc │ Lồng tiếng │ Phụ đề   (MultiTrackTimeline)    │
└────┴─────────────────────────────────────────────────────────────┘
```

### 3.2 Chế độ Dựng — chưa mở công cụ tham số

```
┌────┬─────────────────────────────────────────────────────────────┐
│Rail│ ‹ Tên project · meta                         ⚙  ⋮  [Xuất video]│
│    ├─────────────────────────────────────────────────────────────┤
│    │                                                             │
│    │                  Preview (căn giữa, lớn)                    │
│    │                                                             │
│    ├─────────────────────────────────────────────────────────────┤
│    │ 00:12.3 / 02:10      ‹5s  ▶  5s›              ↶  ↷   −   +  │
│    │ ruler                                                       │
│    │ Video │ [clip 1 ][clip 2 ▐▌][clip 3 ]                  [＋] │
│    │ Gốc   │ ~~~~~~~~ waveform                                    │
│    │ Lồng  │ ▒▒  ▒▒▒                                              │
│    │ Phụ đề│ ░░  ░░░                                              │
└────┴─────────────────────────────────────────────────────────────┘
```

### 3.3 Chế độ Dựng — đang mở công cụ tham số (ví dụ Tốc độ)

```
│    ├────────────────────────────────────┬────────────────────────┤
│    │                                    │ Tốc độ              ✕  │
│    │         Preview (hẹp lại)          │ ○─────●────── 1.0x     │
│    │                                    │ [0.5x][1x][1.5x][2x]   │
│    │                                    │ Lời thoại sẽ cần kiểm  │
│    │                                    │ tra lại.               │
```

Panel dùng cùng vị trí và độ rộng (292 dp) với `SegmentInspector`, nên **không phải thiết kế lại phần còn lại của màn hình**.

### 3.4 Ngân sách chiều cao (landscape thấp)

Logic hiện có trong `DubbingStudioScreen` (theo `maxHeight` của workspace): `laneHeight` 38 dp khi tổng ≥ 400 dp, ngược lại 34 dp; timeline `maxHeight * 0.48` giới hạn 136–236 dp; `compactInspector` khi < 400 dp. Quy tắc mới:

- Chế độ Dựng: timeline `maxHeight * 0.52` giới hạn **150–250 dp** (preview đã được chiếm toàn bề ngang nên nhường thêm chút chiều cao cho timeline).
- Giữ nguyên `TransportBar` 40 dp và thước 20 dp. Không thêm hàng công cụ ngang nào khác.
- Vẫn dùng `verticalScroll` của timeline cho các lane thừa (E3 thêm lane Chữ/Nhạc).

---

## 4. `StudioToolRail` — thanh công cụ hai cấp

### 4.1 Công tắc chế độ
Một ô hai nửa ở đầu rail (dưới nút thu gọn): `Lồng tiếng` | `Dựng`, dùng lại kiểu `NexoRailItem` (chọn = `primary` nền 12 %). Trạng thái `studioMode: StudioMode { DUB, EDIT }` nằm trong `DubbingStudioUiState`, lưu cục bộ như `isRailCollapsed`.

**Tự chuyển chế độ theo thao tác** (giống CapCut không có "chế độ"): chạm clip video → sang `Dựng` và chọn clip; chạm clip Lồng tiếng/Phụ đề → sang `Lồng tiếng` và chọn segment. Công tắc vẫn bấm tay được.

### 4.2 Nội dung rail

| Chế độ / cấp | Mục (trên → dưới) | Loại |
|---|---|---|
| **Lồng tiếng** (như hiện tại) | `Lời thoại`, `Giọng & Từ`, `Âm & AI`, `Phụ đề` | Không đổi |
| **Dựng · cấp 0** (chưa chọn clip) | `Thêm clip` (E1), `Tỉ lệ`, `Nền` (E2), `Chữ`, `Nhạc`, `Bộ lọc` (E3) | `Thêm clip` mở picker; còn lại mở panel |
| **Dựng · cấp 1** (đã chọn clip; đầu rail có nút `‹ Quay lại`) | `Chia`, `Xóa`, `Tốc độ`, `Âm lượng`, `Xoay`, `Lật`, `Cắt khung`, `Nhân đôi`, `Đóng băng` (E2), `Bộ lọc`, `Chuyển cảnh` (E3) | Hành động tức thời hoặc mở panel |

- **Hành động tức thời** (chạm là chạy, có thể hoàn tác): `Chia`, `Xóa`, `Xoay`, `Lật`, `Nhân đôi`, `Đóng băng`.
- **Mở panel tham số:** `Tốc độ`, `Âm lượng`, `Cắt khung`, `Tỉ lệ`, `Nền`, `Chữ`, `Nhạc`, `Bộ lọc`, `Chuyển cảnh`.
- `Chia` chỉ bật khi playhead nằm trong clip và cách mép ≥ 100 ms; ngoài ra mờ đi (alpha 0.4 như `NexoRailItem` đang làm khi `enabled = false`).
- Thứ tự theo tần suất dùng, `Chia`/`Xóa` ở đầu để luôn thấy mà không phải cuộn. Rail vẫn `verticalScroll` như hiện nay.
- Icon Material đề xuất (kiểm tra tồn tại khi code, project đã dùng bộ extended): `ContentCut`, `DeleteOutline`, `Speed`, `VolumeUp`, `RotateRight`, `Flip`, `Crop`, `ContentCopy`, `AddBox`, `AspectRatio`, `FormatColorFill`, `TextFields`, `MusicNote`. **Không dùng** `Tune` vì đã là biểu tượng Thiết lập Quy trình trên top bar.
- Rail bị khóa khi pipeline chạy (`enabled = state.progress == null`) — giữ nguyên.

### 4.3 Test tag
Giữ nguyên toàn bộ tag cũ. Thêm: `edit_mode_toggle`, `rail_edit_back`, `rail_edit_split`, `rail_edit_delete`, `rail_edit_speed`, `rail_edit_volume`, `rail_edit_rotate`, `rail_edit_flip`, `rail_edit_crop`, `rail_edit_duplicate`, `rail_edit_add_clip`.

---

## 5. `StudioTopBar`

Giữ nguyên: Quay lại, Thiết lập Quy trình, menu `⋮` (hiện khi có segment), một nút chính. Chỉ đổi **logic nút chính**:

- Chế độ Dựng và project **chưa có lời thoại** (`segments` rỗng), hoặc người dùng chỉ muốn xuất video đã dựng: nút chính là `Xuất video`, mở `SubtitlesExportSheet` ở mục xuất. Pipeline cho phép xuất không lồng tiếng (placement rỗng, chỉ âm thanh gốc theo timeline; xem `upgradeedit.md` mục 6).
- Còn lại giữ `Phân tích` / `Tiếp tục` / `Dub & xuất` / `Dub lại` như `when` hiện có.
- Phụ đề (subtitle) đầu thanh: giữ `meta` (ngôn ngữ, số câu, số câu cần xem); khi có clip thêm từ video khác thì thêm số clip, ví dụ `· 5 clip`.
- Menu `⋮`: thêm mục `Xuất video…` (luôn hiện khi có clip), không thêm mục khác.

---

## 6. Vùng preview (`VideoPreviewPane`)

- Giữ chip `Lồng tiếng | Gốc` ở góc trên phải và chip Live Dub Overlay ở góc dưới trái; giữ phụ đề overlay.
- Chế độ Dựng không mở panel: preview căn giữa theo tỉ lệ canvas, chiếm cả bề ngang.
- Khi panel `Cắt khung` mở: vẽ khung crop kéo được ngay trên preview (đường viền `onSurface` mảnh, 4 góc), không popup riêng.
- Khi panel `Tỉ lệ`/`Nền` mở: preview hiện đúng canvas với phần nền (đen/trắng/xám) — không thêm lưới hay chú thích.

---

## 7. Panel tham số không modal

`StudioRightSheet` là `Dialog` có scrim `0x88000000`, che preview nên không hợp khi kéo thanh tốc độ rồi xem hình. Thêm `StudioDockedPanel` có **cùng ngôn ngữ thị giác** (tiêu đề 14 sp đậm, nút đóng `✕`, `HorizontalDivider`, nền `surfaceContainer`, `NexoShapes.Card`) nhưng **không scrim, không Dialog**, nằm trong cột phải 292 dp.

| Panel | Nội dung | Áp dụng |
|---|---|---|
| `Tốc độ` | Thanh trượt 0.25x–4x, chip nhanh `0.5x 1x 1.5x 2x`, dòng lưu ý "Lời thoại sẽ cần kiểm tra lại" khi ≠ 1x | Tức thời, hoàn tác được |
| `Âm lượng` | Thanh trượt 0–200 %, `Mờ dần vào`/`Mờ dần ra` (thanh 0–3 s) | Tức thời |
| `Cắt khung` | Chip `Tự do 1:1 9:16 16:9 4:5` + khung kéo trên preview | Tức thời |
| `Tỉ lệ` (canvas) | `Gốc 9:16 16:9 1:1 4:5` + `Vừa/Lấp đầy` | Tức thời |
| `Nền` | Ô màu `Đen Trắng Xám` (E3 thêm `Mờ`) | Tức thời |

- Không có nút "Áp dụng": thay đổi tác động ngay, đã có `Hoàn tác`. Tiêu đề có `✕` để đóng. `BackHandler` đóng panel trước.
- Mỗi lần kéo thanh trượt chỉ tạo **một** mục undo khi thả tay.
- Panel bị vô hiệu hóa (chỉ đọc) khi pipeline chạy.

`StudioSheetTab` hiện có 3 giá trị (`VOICES_DICT`, `AUDIO_AI`, `SUBTITLES_EXPORT`) dành cho sheet modal; **không nhét công cụ clip vào enum này**. Dùng state riêng `activeClipTool: ClipTool?` (`SPEED, VOLUME, CROP, CANVAS, BACKGROUND, …`) để hai loại không lẫn nhau.

---

## 8. `TransportBar`

`[thời gian]  [‹5s ▶ 5s›]  [↶ ↷  −  +]`

- Thêm `Hoàn tác` và `Làm lại` ngay trái cặp zoom, icon 16 dp như nút zoom, `onSurfaceVariant`, mờ 0.4 khi không dùng được.
- Hiển thị cả hai ở chế độ Lồng tiếng nếu muốn dùng chung ngăn xếp undo; **quyết định:** chỉ hiện ở chế độ Dựng ở E1 để chế độ Lồng tiếng không đổi.
- Tag: `edit_undo`, `edit_redo`.

---

## 9. `MultiTrackTimeline`

### 9.1 Thứ tự lane và tiêu đề

Giữ `TimelineTrackRow` + `TrackLabelCell` (cột tiêu đề 84 dp).

- E1/E2 (từ trên xuống): `Video` · `Gốc` · `Lồng tiếng` · `Phụ đề gốc` · `Phụ đề nhập` — **đúng thứ tự hiện nay**.
- E3: thêm `Chữ/Sticker` **phía trên** `Video` và `Nhạc` **phía dưới** `Lồng tiếng`, như CapCut. Khi có lane phía trên, `scrollState` đặt sẵn vị trí để lane `Video` nằm ở đầu khung nhìn lúc mở.
- Nút `＋ Thêm clip` đặt bằng `pinnedEndAction` của lane `Video` (cơ chế đang dùng cho nút xóa lane phụ đề, rộng 48 dp), nên luôn thấy dù cuộn ngang.

### 9.2 Khối clip video

- Mỗi clip là một khối `NexoShapes.Clip` (5 dp), chứa filmstrip thumbnail (đã có), tên nguồn nhỏ nếu clip thuộc video thêm vào, và huy hiệu tốc độ (`2x`) khi ≠ 1x. Giữa các clip chỉ có khe 1 dp, không có icon chuyển cảnh ở E1.
- Chọn clip: viền `onSurface` 2 dp quanh khối; hai **tay nắm trim** hai đầu: thanh đứng 14 dp rộng, nền `onSurface`, vạch chevron màu `background`.
- **Vùng chạm tay nắm 40 dp** mỗi bên (nằm cả bên trong và bên ngoài mép clip, ưu tiên cao hơn thân clip). Khi clip hẹp hơn 80 dp chỉ tay nắm gần điểm chạm nhất được kích hoạt, và hiện gợi ý phóng to. Con số 40 dp thấp hơn mức 48 dp khuyến nghị vì hai tay nắm cùng nằm trong một clip, đã ghi nhận để kiểm tra trên máy thật.
- Kéo tay nắm: playhead nhảy theo mép đang kéo (preview hiện khung ở mép), timeline giãn/co theo track liền mạch; thả tay mới ghi một mục undo.
- **Snap** vào playhead, mép clip khác và mép segment trong ~8 dp, có haptic nhẹ (`HapticFeedbackType.LongPress` như đang dùng), vạch snap 1 dp màu `playhead`.

### 9.3 Sắp xếp lại (reorder)
Nhấn giữ một clip → vào chế độ sắp xếp: timeline thu về mức zoom vừa khít, mỗi clip thành một ô vuông thumbnail xếp ngang (kiểu CapCut). Kéo ô sang vị trí mới rồi thả; chạm vùng trống để thoát. Cách này tránh tự cuộn khi kéo trong timeline dài. `BackHandler` thoát chế độ này trước.

### 9.4 Thứ tự ưu tiên cử chỉ

| Cử chỉ | Ưu tiên |
|---|---|
| Hai ngón (pinch) | Zoom (đã có) |
| Kéo trên tay nắm trim | 1 (cao nhất khi clip đang chọn) |
| Nhấn giữ clip video | Vào chế độ sắp xếp |
| Chạm clip video / segment | Chọn (segment: giữ nhấn giữ = chọn nhiều để dịch lại như hiện tại) |
| Chạm vùng trống | Bỏ chọn, rail về cấp 0 |
| Kéo ngang vùng trống/thước | Scrub playhead (đã có) |

Lane Video hiện đang `allowSegmentHit = false`; đổi thành hit-test riêng cho clip video, các lane còn lại giữ nguyên.

### 9.5 Quan hệ chọn
Chọn clip video và chọn segment loại trừ nhau (`selectedClipId` / `selectedSegmentId`); `multi-select` dịch lại chỉ thao tác với segment như hiện tại.

---

## 10. Màu, chữ, hình khối — chỉ dùng thứ đã có

| Phần tử | Dùng |
|---|---|
| Nền rail / panel / timeline | `surfaceContainerLow` / `surfaceContainer` / `surfaceContainerLow` (như hiện nay) |
| Mục rail được chọn | `primary` + nền `primary` alpha 12 % (`NexoRailItem`) |
| Khối clip video | `videoAccent` — đang hardcode trong `MultiTrackTimeline` (`0xFF8EA0C8` tối / `0xFF475B8A` sáng); **chuyển thành token duy nhất mới** `videoClipFill` trong `NexoColors` (hai giá trị sáng/tối giữ nguyên) |
| Viền chọn, tay nắm | `onSurface` (chữ chevron `background`) — đủ tương phản cả sáng/tối, không cần màu mới |
| Vạch snap, playhead | `palette.playhead` |
| Biểu tượng bị khóa | alpha 0.4 |
| Hình khối | `NexoShapes.Clip` (clip), `Card` (panel), `Control` (mục rail, chip), `Pill` (chip trên preview) |
| Chữ | Nhãn rail 10 sp; tiêu đề panel 14 sp đậm; nội dung panel `labelMedium` 12 sp; không thêm cỡ chữ mới |
| Chuyển động | Không thêm. Chọn clip, mở/đóng panel đổi trạng thái ngay |

Token mới duy nhất: `videoClipFill`. Không thêm `trimHandle`, `snapLine`, `clipVideoSelected` như bản nháp trước vì đã có `onSurface` và `playhead`.

---

## 11. Trạng thái & luồng

- **`BackHandler`** (từ trong ra ngoài): thoát chế độ sắp xếp → đóng panel tham số → bỏ chọn clip (rail về cấp 0) → thoát multi-select dịch lại → rời Studio. Giữ nguyên hai `BackHandler` hiện có và đặt thêm phía trên.
- **Sửa video khi đã có kết quả:** hiện banner cùng kiểu `CompletionSummaryBanner` (nằm dưới top bar, lệch phải đúng như đang tính `start = 66.dp` khi rail mở): "Đã thay đổi video — cần lồng tiếng/xuất lại", hành động `Xuất lại`, không chặn thao tác. Kích hoạt khi `editRevision` tăng sau lần xuất cuối.
- **Đang xử lý (`state.progress != null`):** rail khóa, panel chỉ đọc, `ProcessingOverlay`/`DockedProcessingBanner` giữ như hiện tại.
- **Rail thu gọn:** nút nổi mở rộng đã có (`studio_rail_toggle_button`); ở chế độ Dựng người dùng có thể thu rail để có thêm bề ngang cho preview.
- **Điểm chạm tối thiểu:** mọi nút bấm ≥ 48 dp (`minimumInteractiveComponentSize`), ngoại trừ tay nắm trim (mục 9.2).

---

## 12. Màn hình thấp

| Chiều cao workspace | Quy tắc |
|---|---|
| ≥ 400 dp | `laneHeight` 38 dp, nhãn rail đầy đủ |
| 360–400 dp | `laneHeight` 34 dp; rail hiển thị khoảng 6 mục, phần còn lại cuộn |
| < 360 dp | Rail chỉ icon (ẩn nhãn 10 sp, giữ `contentDescription`); timeline hạ về 136 dp; panel tham số cuộn dọc, không thu nhỏ chữ |

---

## 13. Chuỗi, trợ năng, sáng/tối

- Chuỗi mới tiền tố `dubbing_edit_*` trong `values/strings.xml` (vi) và `values-en/strings.xml` (en).
- Mọi nút icon có `contentDescription`; trạng thái chọn/khóa đọc được bằng TalkBack (`stateDescription` cho tay nắm: "Đầu clip", "Cuối clip").
- Không dùng màu cứng ngoài token; kiểm tra tương phản `onSurface` trên `videoClipFill` ở cả sáng và tối (test ảnh chụp hoặc kiểm tra thủ công).
- Giữ `windowInsetsPadding(WindowInsets.displayCutout)` cho panel mới (như `StudioRightSheet`).

---

## 14. Thay đổi theo file

**Thêm:** `studio/StudioModeSwitch.kt` · `studio/ClipToolPanel.kt` · `studio/StudioDockedPanel.kt` · `studio/timeline/VideoClipLane.kt` · `studio/AddClipPicker.kt`.

**Sửa:**
- `DubbingStudioViewModel.kt` — `StudioMode`, `ClipTool`, `selectedClipId`, sự kiện chọn/đổi chế độ/công cụ, `BackHandler` order.
- `DubbingStudioScreen.kt` — nhánh bố cục theo `studioMode`; nhận `activeClipTool`; ẩn `SegmentInspector` khi Dựng; `maxTimelineHeight` theo chế độ.
- `studio/StudioToolRail.kt` — công tắc chế độ, cấp 0/1, nút quay lại.
- `studio/StudioTopBar.kt` — logic nút chính khi dựng, mục menu `Xuất video…`.
- `studio/TransportBar.kt` — Hoàn tác/Làm lại.
- `studio/timeline/MultiTrackTimeline.kt` — lane Video mới, hit-test, snap, reorder, `pinnedEndAction` thêm clip.
- `studio/VideoPreviewPane.kt` — khung crop khi panel `Cắt khung` mở.
- `core/ui/.../NexoColors.kt` — token `videoClipFill`.
- `res/values*/strings.xml`.

**Test (Robolectric, `@Config(sdk = [36])`):** `StudioModeSwitchTest` (tự chuyển chế độ khi chạm clip/segment), `StudioToolRailEditLevelsTest` (cấp 0/1, `Chia` mờ khi playhead ngoài clip), `ClipToolPanelTest` (một mục undo mỗi lần thả thanh trượt), `BackHandlerOrderTest`, mở rộng `MultiTrackTimelineSubtitleTest` cho hit-test tay nắm và thứ tự cử chỉ; chạy ở cả theme sáng và tối.

---

## 15. Thứ tự triển khai (khớp `upgradeedit.md`)

- **E1:** công tắc chế độ + rail cấp 0/1 (`Thêm clip`, `Chia`, `Xóa`, `Nhân đôi`), `VideoClipLane` (chọn, trim, snap, sắp xếp), Hoàn tác/Làm lại, nút `Xuất video`, banner "cần xuất lại".
- **E2:** `StudioDockedPanel` + `Tốc độ`, `Âm lượng`, `Xoay`, `Lật`, `Cắt khung`, `Tỉ lệ`, `Nền`, `Đóng băng`, huy hiệu tốc độ trên clip.
- **E3:** lane `Chữ/Sticker`, `Nhạc`; `Bộ lọc`, `Chuyển cảnh`; hiển thị lựa chọn `HEVC · Beta` ở màn xuất.

---

## 16. Giả định cần xác nhận

1. Chế độ Dựng ẩn hẳn `SegmentInspector` để preview lớn như CapCut (người dùng muốn sửa lời thoại thì chạm một clip Lồng tiếng để tự về chế độ Lồng tiếng).
2. Tinh chỉnh áp dụng tức thời, không có nút "Áp dụng", dựa vào Hoàn tác.
3. Hoàn tác/Làm lại ở E1 chỉ hiện trong chế độ Dựng.
