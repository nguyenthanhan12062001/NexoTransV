# Tái xây dựng lại UI

Đặc tả giao diện mới cho **NexoTransV** (`com.nexo.transvideo`), đối chiếu từng phần với source hiện tại.

- **Mockup tham chiếu:** https://claude.ai/artifact/5Wu9qgVo22UzgiJEwFdLAx (2 artboard: *Studio* và *Trang chủ*, khung chuẩn 932×430 dp, hướng ngang).
- **Mục tiêu:** đưa trải nghiệm chỉnh sửa lên mức CapCut / KineMaster (timeline nhiều track, thanh công cụ theo ngữ cảnh, một hành động chính rõ ràng), **không đụng** pipeline, repository, native engine.
- **Quy ước:** `[GIỮ]` dùng lại logic cũ, chỉ đổi giao diện. `[ĐỔI]` thay cách trình bày. `[MỚI]` cần code mới ngoài UI (xem mục 9).

---

## 1. Phạm vi và nguyên tắc

### 1.1 Trong phạm vi
Viết lại lớp Compose của 4 màn hình và các thành phần dùng chung:

| Màn hình | File cũ |
|---|---|
| Trang chủ | `feature/dubbing/impl/.../DubbingHomeScreen.kt` |
| Studio | `DubbingStudioScreen.kt`, `DubbingTimelineCanvas.kt`, `DubbingDialogs.kt`, `SpeakerGlossaryDialog.kt`, `PipelineProgressComponents.kt` |
| Quản lý mô hình | `feature/models/impl/.../ModelsScreen.kt` |
| Cài đặt | `feature/settings/impl/.../SettingsScreen.kt` |
| Theme | `app/.../ui/theme/{Color,Theme,Type}.kt` |

### 1.2 Ngoài phạm vi
`DefaultDubbingRepository`, `AndroidMediaProcessor`, `StreamingAudioEngine`, toàn bộ `core:speech` (C++/JNI/IPC), `core:translate`, `core:common`. Không đổi chữ ký của `DubbingStudioViewModel`, `DubbingHomeViewModel`, `ModelsViewModel`, `SettingsViewModel` ở bước 1 (chỉ **thêm** event ở mục 9).

### 1.3 Nguyên tắc thiết kế
1. **Một hành động chính trên mỗi màn hình.** Trang chủ: *Dự án mới*. Studio: *Lồng tiếng & Xuất*.
2. **Timeline là trung tâm của Studio.** Mọi thứ khác phục vụ việc chọn và sửa một khối trên timeline.
3. **Trạng thái câu thoại đọc được bằng màu, không cần đọc chữ.** Vừa khung, sát khung, tràn khung, tắt tiếng, cần xem lại.
4. **Không dịch chuyển layout khi có thông báo.** Banner và snackbar nổi lên trên, không đẩy nội dung xuống (xem 5.8).
5. **Giữ hướng ngang.** `AndroidManifest.xml` đang khai `screenOrientation="sensorLandscape"`; không thay đổi.
6. **Mọi chuỗi chữ vào `strings.xml`** (vi và en). Source cũ còn chuỗi hard-code, xem mục 10.

---

## 2. Hiện trạng giao diện cũ (đối chiếu)

| Hạng mục | Source cũ | Vấn đề |
|---|---|---|
| Khung Studio | `Scaffold` + `Column(spacedBy 8.dp)`, padding ngang 12 / dọc 6 | 4 khối cùng kiểu thẻ bo viền, không có thứ bậc thị giác |
| Thanh trên | `StudioTopBar`: `Surface` bo 12dp, gồm Back, tiêu đề, **tối đa 7 nút** (Groups, Tune, Analyze, Dub, SaveAlt, Share, Subtitles) | Công cụ rải rác, nút icon trần không nhãn, nút chính không nổi bật |
| Hàng giữa | `Row`: preview `weight 0.55` + inspector `weight 0.45`; cả hàng `weight 0.60` chiều cao | Inspector chỉ có 2 tab chip (*Chi tiết* / *Tất cả*) |
| Timeline | `DubbingTimelineCanvas`: một `Canvas`, `weight 0.40` | 1 lane sóng âm + khối dubbing; **không có lane video, giọng gốc riêng, phụ đề** |
| Tiến trình | `ProcessingOverlay` (`widthIn max 820dp`, `heightIn max 460dp`), `DockedProcessingBanner`, `CompletionSummaryBanner` | Banner hoàn tất chèn vào `Column`, đẩy layout |
| Trang chủ | `Row` 16dp: cột trái `weight 0.37` (form dài, cuộn dọc), cột phải `weight 0.63` (`LazyVerticalGrid`) | Nút tạo dự án ngang hàng với 3 thẻ khác; thẻ dự án không có ảnh bìa |
| Quản lý mô hình | 2 cột (trái `0.36`: header + phần cứng, phải `0.64`: danh sách theo `ModelCategory`) | Chỉ cần restyle |
| Cài đặt | 2 cột (`0.48` / `0.52`) gồm các `SettingsSectionCard` | Chỉ cần restyle |
| Màu | Cyan `0xFF22D3EE`, nền xanh navy `0xFF0B111E` | Nền ngả xanh, kém "editor" so với nền trung tính |
| Chuỗi hard-code | `DubbingTimelineCanvas.kt:112` ("Kéo để tua • Chụm để thu phóng • Chạm khối thoại để chọn"), `DubbingHomeScreen.kt:189` ("NexoTransV") | Không dịch được sang `values-en` |

---

## 3. Design tokens

### 3.1 Màu chế độ tối

Ánh xạ từ `Color.kt` cũ sang giá trị mới. Giá trị mới lấy đúng từ mockup.

| Vai trò | Token cũ (`Color.kt`) | Cũ | Mới | Dùng cho |
|---|---|---|---|---|
| background | `StudioBackground` | `#0B111E` | `#0D0E12` | Nền toàn màn |
| surfaceContainerLow | `StudioSurfaceLow` | `#131B2E` | `#121318` | Thanh công cụ dọc, vùng timeline |
| surfaceContainer | `StudioSurfaceContainer` | `#19243B` | `#17181E` | Thẻ, bảng inspector |
| surfaceContainerHigh | `StudioSurfaceHigh` | `#202E4A` | `#1C1E26` | Nút phụ, ô nhập |
| surfaceContainerHighest | `StudioSurfaceHighest` | `#293A5C` | `#262933` | Chip, thanh nền tiến độ, khối phụ đề |
| outlineVariant | `StudioOutlineVariant` | `#2A3955` | `#1E2028` | Đường kẻ mảnh giữa các track |
| primary | `StudioCyanPrimary` | `#22D3EE` | `#2DE2E6` | Kim phát (nhãn thời gian), tab đang chọn, nút "Nghe thử" |
| accent (mới) | không có | n/a | `#7C6BFF` | Chỉ dùng làm điểm cuối của gradient |
| onSurface | `StudioOnSurface` | `#E6ECF7` | `#E8EAF0` | Chữ chính |
| onSurfaceVariant | `StudioOnSurfaceVariant` | `#9FB0CC` | `#A3AABB` | Chữ phụ (tỉ lệ tương phản trên nền `#0D0E12` ≈ 8:1) |

**Màu trạng thái câu thoại** (thay cho map cũ ở `DubbingTimelineCanvas`: `fits = primary`, `tight = tertiary`, `overflow = error`, `muted = outline`):

| `DurationFitStatus` / cờ | Màu khối | Màu chữ trên khối | Chip trạng thái (nền / chữ) |
|---|---|---|---|
| `FITS` | `#3DDCB0` | `#07201F` | `#173F36` / `#6FF0CB` |
| `TIGHT` | `#F5B83D` | `#07201F` | `#3A2F12` / `#F5B83D` |
| `OVERFLOW` | `#FF7A7A` | `#07201F` | nền đỏ sẫm / `#FF7A7A` |
| `isMuted` | `#4A5160` (xám, gạch ngang chữ) | `#C9CEDA` | `#262933` / `#C9CEDA` |
| `needsReview` | giữ màu theo fit + **chấm trắng 6dp** ở góc trên phải khối | n/a | chip "Cần xem lại" (vàng) |

Quy tắc: màu trạng thái **không bao giờ là tín hiệu duy nhất**. Luôn kèm nhãn chữ trong chip ở inspector (đã có `fitLabelRes(segment)` ở source cũ, dùng lại).

**Gradient nhấn:** `linear 120°, #2DE2E6 → #7C6BFF`. Chỉ dùng cho nút chính (*Lồng tiếng & Xuất*, *Dự án mới*) và logo. Chữ trên gradient dùng `#05161A`.

### 3.1b Màu chế độ sáng

`ThemeMode.SYSTEM / LIGHT / DARK` được hỗ trợ trên **mọi màn hình, kể cả Studio** (`MainActivity` đang truyền `appSettings.themeMode` vào `NexoTransVTheme`, giữ nguyên). Bản sáng thay các giá trị trong `Color.kt` cũ (`Light*`) bằng bộ dưới đây. Mockup hiện chỉ vẽ bản tối; bảng này là đặc tả bản sáng.

| Vai trò | Tối | Sáng | Ghi chú |
|---|---|---|---|
| background | `#0D0E12` | `#F4F5F8` | |
| surfaceContainerLow (rail, vùng timeline) | `#121318` | `#ECEEF3` | |
| surfaceContainer (thẻ, inspector) | `#17181E` | `#FFFFFF` | thẻ nổi nhờ khác nền, không viền |
| surfaceContainerHigh (nút phụ, ô nhập) | `#1C1E26` | `#E6E9EF` | |
| surfaceContainerHighest (chip, nền thanh) | `#262933` | `#DADEE7` | |
| outlineVariant (đường kẻ track) | `#1E2028` | `#D5D9E2` | |
| onSurface | `#E8EAF0` | `#12141A` | |
| onSurfaceVariant | `#A3AABB` | `#4B5263` | ≈ 7:1 trên nền sáng |
| primary **dùng làm chữ/icon** | `#2DE2E6` | `#00727A` | `#2DE2E6` không đủ tương phản trên nền sáng (< 2:1) |
| primary **dùng làm nền** (nút, tab chọn) | `#2DE2E6` | `#2DE2E6` | chữ trên đó luôn `#05161A` ở cả hai chế độ |
| Gradient nhấn | `#2DE2E6 → #7C6BFF` | giữ nguyên | chữ `#05161A` đạt ≈ 4.7:1 ở đầu tím |

**Trạng thái câu thoại ở bản sáng.** Khối timeline giữ màu đặc như bản tối (chữ `#07201F` trên nền khối vẫn đạt tương phản). Chỉ **chip trạng thái** đổi để chữ đọc được trên nền sáng:

| Trạng thái | Chip nền / chữ (sáng) |
|---|---|
| `FITS` | `#D3F5EA` / `#0B5E49` |
| `TIGHT` | `#FCEBC4` / `#7A4D00` |
| `OVERFLOW` | `#FFDADA` / `#A12020` |
| `isMuted` | `#E6E9EF` / `#4B5263` |

**Các điểm riêng của Studio khi sáng:**
- **Khung preview luôn đen** `#000` ở cả hai chế độ (nền video).
- **Kim phát và viền khối được chọn** đổi từ trắng sang `onSurface` (`#12141A` ở bản sáng), vì trắng trên nền sáng không nhìn thấy.
- **Nút phát tròn** ở thanh transport: nền `onSurface`, icon `background`.
- **Sóng âm giọng gốc:** `#8A93A6` độ mờ 70% (bản tối: `#7F8799` 55%).
- **Phụ đề trên video** (nền đen 62%, chữ trắng) giữ nguyên, vì nằm trên khung đen.

**Cách cài đặt (tránh viết cứng mã màu trong composable):**
1. Giữ `darkColorScheme` / `lightColorScheme` Material 3 cho các vai trò chuẩn (`primary`, `surface*`, `outline*`, `error`...) trong `Theme.kt`.
2. Thêm `data class NexoExtendedColors` cho các màu Material 3 không có sẵn: `fits`, `tight`, `overflow`, `muted` (màu khối), `fitsChip`, `tightChip`, `overflowChip`, `mutedChip` (cặp nền/chữ), `playhead`, `waveOriginal`, `accentGradientEnd`. Cung cấp qua `CompositionLocal` (`LocalNexoColors`) trong `NexoTransVTheme`, chọn bản tối hoặc sáng theo `useDarkTheme`.
3. Truy cập qua `NexoTheme.colors.fits`... Mọi thành phần ở mục 4 chỉ đọc từ `MaterialTheme.colorScheme` và `NexoTheme.colors`, không có hex trong file màn hình.
4. `Theme.kt` đã đặt `isAppearanceLightStatusBars` / `isAppearanceLightNavigationBars` theo `useDarkTheme`; giữ nguyên.

### 3.2 Typography
Giữ `plus_jakarta_sans.ttf` và `jetbrains_mono.ttf` (đã bundle). Mockup dùng 3 độ đậm: 500, 700, **800**.

- `Type.kt` hiện chỉ khai `Normal / Medium / SemiBold / Bold` từ cùng một file. Cần thêm `FontWeight.ExtraBold` nếu muốn dùng 800, **kiểm tra file `.ttf` có phải variable font hay không** (nếu là bản tĩnh, 800 sẽ bị nội suy sai). Phương án dự phòng: dùng Bold cho mọi chỗ mockup ghi 800.
- Cỡ chữ mockup (sp, quy đổi 1px = 1sp trên khung chuẩn):

| Vai trò | Cỡ | Đậm | Ví dụ |
|---|---|---|---|
| Tiêu đề màn | 18 | 800 | "NexoTransV" |
| Tiêu đề khối | 13 | 800 | "Câu 12 · 0:14.2 – 0:18.9", tên dự án |
| Nội dung | 12–13 | 500 | Lời dịch, nhãn nút |
| Nhãn phụ | 11 | 500–700 | Chip, nhãn track, tên ngôn ngữ |
| Nhãn nhỏ | 10 | 500 | Nhãn dưới icon thanh công cụ dọc, chữ trong khối timeline |

- Số thời gian (mã thời gian, `px/s`) dùng `NexoMonoFont` để không nhảy chiều rộng khi đếm.
- Chữ 10sp chỉ cho phép ở nhãn thanh công cụ dọc và chữ trong khối timeline; phải bật `maxLines = 1`, `overflow = Ellipsis`.

### 3.3 Hình khối, khoảng cách, chuyển động

| Token | Giá trị | Nguồn mockup |
|---|---|---|
| Bo góc thẻ lớn | 12dp | thẻ dự án, inspector, khối "ngôn ngữ gốc" |
| Bo góc preview | 10dp | khung preview |
| Bo góc nút lớn | 16dp | nút *Dự án mới* |
| Bo góc nút pill | 17–18dp (full) | *Dịch lại*, *Lồng tiếng & Xuất*, chip |
| Bo góc khối timeline | 5dp | clip trong track |
| Khoảng cách giữa khối | 10–12dp | |
| Padding màn | 12dp (Studio), 20–24dp (Trang chủ) | |
| Chiều cao hàng track | 30dp (khối cao 22dp) | |

Chuyển động (mới, nhẹ): chọn khối 120 ms (viền trắng hiện ra), mở inspector 180 ms, kim phát không animate (bám playhead thật). Tôn trọng `Settings.Global.ANIMATOR_DURATION_SCALE`.

### 3.4 Khả năng truy cập
- Vùng chạm tối thiểu **48dp** cho nút, kể cả khi hình vẽ nhỏ hơn (dùng `minimumInteractiveComponentSize` hoặc `Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)`). Nút trên thanh trên của mockup cao 34dp trong khung 44dp: vùng chạm phải 48dp.
- **Khối timeline cao 22dp thấp hơn 48dp.** Vùng chạm của một khối là **toàn chiều cao lane** (30dp) và rộng tối thiểu 48dp (khối ngắn hơn được nới vùng chạm sang hai bên, nhường khối kề). Với màn cao ≥ 400dp, tăng lane lên 36dp (xem 5.9).
- Mọi icon-only button có `contentDescription` (source cũ đã làm tốt, giữ nguyên chuỗi `*_cd`).
- Tương phản chữ ≥ 4.5:1 (chữ 10–13sp), ≥ 3:1 cho thành phần đồ họa.

---

## 4. Thư viện thành phần dùng chung (mới)

Tạo package `com.nexo.transvideo.ui.components` trong `:app` hoặc module UI riêng (ưu tiên module riêng `:core:ui` nếu muốn dùng chung giữa `feature:*:impl`; hiện các feature **chưa** phụ thuộc `:app`, nên **không thể** để thành phần trong `:app`).

| Thành phần | Mô tả | Thay thế ở source cũ |
|---|---|---|
| `NexoGradientButton` | Pill/rounded, gradient nhấn, trạng thái loading | `Button` ở `StudioTopBar`, `create_project_button` |
| `NexoTonalButton` | Nền `surfaceContainerHigh`, chữ đậm | `OutlinedButton` (Analyze, SAF import) |
| `NexoChip(status)` | Chip 20dp theo bảng 3.1 | `Text` + `Surface` rải rác ở inspector, `stageContainerColor()` ở Home |
| `NexoRailItem` | Icon 20dp + nhãn 10sp, cao 52dp, rộng 56dp | các `IconButton` ở `StudioTopBar` |
| `NexoCard` | Nền `surfaceContainer`, bo 12dp, **không viền** (cũ có `BorderStroke(1.dp, outlineVariant)`) | mọi `Surface(... border = ...)` |
| `FitMeter` | Thanh 6dp: tỉ lệ `estimatedTtsMs / durationMs` | không có (mới, dữ liệu đã có sẵn trong `DubSegment`) |
| `TimelineClip` | Khối timeline theo 3.1 | `drawRoundRect` trong `DubbingTimelineCanvas` |
| `NexoTopBar` | Cao 44dp, tiêu đề + phụ đề + slot hành động | `StudioTopBar` |

Bỏ `BorderStroke(1.dp, outlineVariant)` quanh mọi thẻ: tách lớp bằng chênh lệch nền (`#0D0E12` → `#17181E` → `#262933`), giống app dựng video.

---

## 5. Màn hình Studio

Khung chuẩn 932×430 dp. Cấu trúc (từ trái sang phải, trên xuống dưới):

```
┌────┬──────────────────────────────────────────────────────────┐
│    │ TopBar 44dp   [←] tiêu đề/phụ đề      [Dịch lại][Lồng tiếng & Xuất] │
│ R  ├───────────────────────────────┬──────────────────────────┤
│ A  │ Preview (flex)                │ Inspector 292dp          │
│ I  │                               │                          │
│ L  ├───────────────────────────────┴──────────────────────────┤
│ 56 │ Transport 26dp   0:16.4 / 3:42     −5s  ▶  +5s           │
│ dp ├──────────────────────────────────────────────────────────┤
│    │ Timeline 138dp  ruler 18 + 4 lane × 30                   │
└────┴──────────────────────────────────────────────────────────┘
```

Cây layout Compose:

```
Scaffold(containerColor = background, windowInsetsPadding(safeDrawing))   // [GIỮ] như cũ
└─ Row
   ├─ StudioToolRail(width = 56.dp)                                       // [MỚI]
   └─ Column(weight = 1f)
      ├─ NexoTopBar(height = 44.dp)                                       // [ĐỔI] từ StudioTopBar
      ├─ Row(weight = 1f, padding(horizontal = 12.dp), spacedBy(10.dp))
      │  ├─ VideoPreviewPane(weight = 1f)                                 // [ĐỔI]
      │  └─ SegmentInspector(width = 292.dp)                              // [ĐỔI]
      ├─ TransportBar(height = 26.dp)                                     // [ĐỔI] tách khỏi preview
      └─ MultiTrackTimeline(height = 138.dp)                              // [ĐỔI]
```

Khác với cũ: chiều cao timeline **cố định theo dp** (cũ: `weight 0.40`) để kích thước khối thoại ổn định, vùng preview + inspector nhận phần còn lại.

### 5.1 Thanh công cụ dọc (`StudioToolRail`) `[MỚI]`
Thay cho dãy icon nằm ngang ở `StudioTopBar`. Mỗi mục: icon 20dp + nhãn 10sp, cao 52dp, đệm trên 44dp để thẳng hàng dưới thanh trên.

| Mục | Hành vi | Event / dialog dùng lại |
|---|---|---|
| **Lời thoại** (mặc định) | Inspector hiển thị chi tiết câu đang chọn; chạm lần 2 chuyển sang danh sách tất cả câu | `SelectInspectorTab(SELECTED_DETAIL / ALL_SEGMENTS)` `[GIỮ]` thay cho 2 `FilterChip` cũ (`inspector_tab_detail`, `inspector_tab_list`) |
| **Giọng đọc** | Mở bảng người nói + thuật ngữ | `SetSpeakerGlossaryOpen(true)` → `SpeakerAndGlossaryDialog` `[GIỮ]` (nút cũ: `studio_speakers_glossary_button`) |
| **Âm thanh** | Mở bảng âm lượng, ducking, engine TTS, GPU, SRT | `SetAudioSettingsOpen(true)` → `AudioSettingsDialog` `[GIỮ]` (nút cũ: `studio_audio_settings_button`) |
| **Phụ đề** | Bật/tắt hiển thị lane phụ đề, xuất SRT | lane: chỉ UI `[MỚI]`; xuất SRT: `ShareSrtSubtitle` `[GIỮ]` |
| **Tốc độ** | Chỉnh tốc độ đọc của câu đang chọn (0.8× đến `maxSpeedCap`) | **Chưa có event.** `DubSegment.speedOverride` đã có, repository đã dùng, nhưng UI/event chưa có `[MỚI]` (mục 9) |

Trạng thái: mục đang chọn tô `primary`; mục `enabled = false` khi `state.progress != null` (cũ: `enabled = !isBusy`).

### 5.2 Thanh trên (`NexoTopBar`) `[ĐỔI]`

| Phần tử | Chi tiết | Đối chiếu cũ |
|---|---|---|
| Nút quay lại | 48dp, `testTag("studio_back_button")` | Giữ nguyên |
| Tiêu đề | `project.title`, 13sp/800, 1 dòng ellipsis | `titleSmall` Bold |
| Phụ đề | "ZH → VI · 48 câu · 2 câu cần xem lại" (11sp, `onSurfaceVariant`) | cũ: `dubbing_studio_meta` (ngôn ngữ, số câu, nhãn stage). **Đổi nội dung:** thay nhãn stage bằng số câu `needsReview` |
| Nút phụ | **Dịch lại** (`NexoTonalButton`). Khi `segments.isEmpty()` nhãn là **Phân tích** | Cũ: `OutlinedButton`, `dubbing_analyze` / `dubbing_retranslate`, tag `studio_analyze_button`, event `StartPhase1Analyze` |
| Nút chính | **Lồng tiếng & Xuất** (`NexoGradientButton`); chỉ hiện khi `segments.isNotEmpty()`. Khi `stage == COMPLETED` nhãn là **Lồng lại** | Cũ: `Button` `dubbing_dub_export` / `dubbing_redub`, tag `studio_dub_export_button`, event `StartPhase2DubAndExport` (đi qua `launchWithNotificationPrompt`) |
| Sau khi có kết quả | Khi `outputVideoPath != null`: thêm nút **Chia sẻ** mở menu nhỏ (Lưu vào thư viện / Chia sẻ video / Chia sẻ phụ đề .srt) | Cũ: 3 `IconButton` rời (`studio_save_gallery_button`, `studio_share_video_button`, `studio_share_srt_button`). **Gộp vào 1 menu**, vẫn giữ 3 testTag trên 3 mục menu |

Cả hai nút bị vô hiệu khi `state.progress != null`, như cũ.

### 5.3 Khung xem trước (`VideoPreviewPane`) `[ĐỔI]`
- Nền đen `#000`, bo 10dp, `PlayerView` ExoPlayer ở giữa, giữ tỉ lệ video thật (`project.width` / `project.height`; chỉ dùng 16:9 làm mặc định khi `width == 0`).
- **Phụ đề trên video:** `state.subtitleAtPlayhead?.translatedText`, nền đen 62%, chữ 12sp/700, canh giữa cách đáy 12dp `[GIỮ]` dữ liệu.
- **Công tắc nguồn âm thanh:** control dạng 2 phân đoạn *Bản lồng tiếng | Gốc* ở góc trên phải, `[GIỮ]` event `TogglePreviewAudioMode` (`PreviewAudioMode.DUBBED_IF_AVAILABLE` / `ORIGINAL_ONLY`). Phân đoạn *Bản lồng tiếng* bị mờ khi `!hasSynthesizedClips`.
- **Nghe lồng tiếng trực tiếp (live overlay):** `ToggleLiveDubOverlay` hiện có trong preview cũ (`dubbing_preview_live_overlay`). Mockup **chưa vẽ**. Đặt thành chip nhỏ ở góc dưới trái preview, chỉ hiện khi chưa có bản mix cuối. (Chốt ở mục 11.)
- Nút tua `−5s / ▶ / +5s` **chuyển xuống thanh transport** (cũ nằm trong `VideoPreviewPane`; giữ testTag `preview_seek_back`, `preview_play_pause`, `preview_seek_forward`).

### 5.4 Bảng chi tiết câu thoại (`SegmentInspector`) `[ĐỔI]`
Rộng cố định 292dp, nền `surfaceContainer`, padding 10dp, các hàng cách 7dp. Từ trên xuống:

1. **Tiêu đề:** "Câu {index+1} · {start} – {end}" + chip trạng thái (bảng 3.1). Cũ: `dubbing_segment_title` (index, giây).
2. **Văn bản gốc:** `segment.sourceText`, 11sp, `onSurfaceVariant`, tối đa 1 dòng. Cũ: `dubbing_source_prefix`.
3. **Ô lời dịch (có thể sửa):** nền `background`, viền `primary` 1dp khi focus, chữ 13sp, cao 38dp (2 dòng, cuộn). **[ĐỔI]** Cũ không sửa trực tiếp mà mở `SegmentEditDialog`. Mới: sửa tại chỗ, lưu khi `ImeAction.Done` hoặc mất focus → `SaveSegmentEdit(id, text, isMuted)` `[GIỮ]`. Chạm biểu tượng "mở rộng" mở lại `SegmentEditDialog` cho trường hợp câu dài (`OpenEditSegment`).
4. **Thanh độ dài lời (`FitMeter`):** nhãn "Độ dài lời", thanh 6dp, phần trăm = `estimatedTtsMs / durationMs`, cắt ở 100% hiển thị nhưng ghi số thật (ví dụ "128%"). Màu thanh theo trạng thái. `[MỚI]` hiển thị, dữ liệu có sẵn.
5. **Ghi chú chất lượng:** nếu `needsReview` hoặc `qualityNote != null`, hiện dòng cảnh báo vàng. Cũ: `dubbing_quality_review_prefix`.
6. **Người nói + giọng:** 2 chip (`speakerLabel` → tên hiển thị từ `speakerProfiles.displayName`; tên giọng/engine). Chạm chip người nói mở menu chọn → `UpdateSegmentSpeaker` `[GIỮ]`.
7. **Hàng nút (đáy):** 3 nút bằng nhau cao 48dp:

| Nút | Event | Cũ |
|---|---|---|
| **Nghe thử** (primary) | `AuditionSegmentTts(id)`; đang chạy: hiện spinner, `isAuditioning` | `OutlinedButton` PlayArrow |
| **Gộp câu sau** | `MergeSegmentWithNext(id)`; ẩn nếu là câu cuối (`canMergeWithNext` ở `SegmentEditDialog`) | chỉ có trong dialog |
| **Tắt tiếng / Bật tiếng** | `ToggleMuteSegment(segment)` | `IconButton` VolumeOff/Up |

(Mockup vẽ 36dp; thực tế nâng lên 48dp, bù bằng cách giảm padding hàng trên.)

**Chế độ danh sách** (khi rail "Lời thoại" ở lần chạm thứ 2): `LazyColumn` các hàng 56dp: chấm màu trạng thái 8dp, "#12", 1 dòng lời dịch, thời lượng. Hàng đang phát có nền `surfaceContainerHigh`. Chạm hàng → `SelectSegment(id, seekToSegment = true)`. Hàng `needsReview` có chấm trắng. `[GIỮ]` logic, `[ĐỔI]` hiển thị (cũ: `Card` nền khác theo `isSelected`).

**Trạng thái rỗng:** khi `segments.isEmpty()`: hiện `lastError` (màu `error`) nếu có, ngược lại hiện `dubbing_inspector_empty_hint` và nút **Phân tích** ngay trong bảng. `[GIỮ]` chuỗi, thêm nút.

### 5.5 Thanh phát (`TransportBar`) `[ĐỔI]`
Cao 26dp (vùng chạm các nút vẫn 48dp, chồng lên lane ruler/phía trên khi cần).
- Trái: "0:16.4 / 3:42" (`NexoMonoFont`, thời gian hiện tại màu `primary` đậm, tổng thời lượng màu phụ). Giữ `testTag("timeline_playhead_label")`. Cũ nằm ở header timeline.
- Giữa: `−5s`, **Phát/Tạm dừng** (nút tròn 30×24 nền `onSurface`, icon màu `background`), `+5s`. Events `SeekRelative(∓5000)`, `TogglePlayPause`.
- Phải: điều khiển thu phóng `−` / `+` (giữ `timeline_zoom_out`, `timeline_zoom_in`; `ChangeZoom(0.8f / 1.25f)` như cũ). Mockup chưa vẽ vùng này, đặt cùng hàng, canh phải.

### 5.6 Timeline nhiều track (`MultiTrackTimeline`) `[ĐỔI]`

Viết lại `DubbingTimelineCanvas`. Chiều cao 138dp = ruler 18 + 4 lane × 30 (có thể 5 lane khi thêm *Nhạc nền*, xem 9).

**Nhãn track:** cột trái rộng 64dp (nhãn 11sp), cố định, không cuộn ngang. Track đang liên quan tới khối được chọn có nhãn màu `primary`.

| Lane | Nội dung | Nguồn dữ liệu | Cũ |
|---|---|---|---|
| **Video** | Dải ảnh thu nhỏ theo thời gian | **Chưa có** `[MỚI]`: trích khung hình (mục 9). Tạm thời: dải màu phẳng | không có |
| **Giọng gốc** | Sóng âm giọng gốc, mờ 55% | `state.waveform` (đã có) | lane sóng âm duy nhất ở bản cũ (cao `28%` chiều cao) |
| **Lồng tiếng** | Khối theo `DubSegment`, màu theo 3.1, hiện 1 phần văn bản dịch | `project.segments` | khối `drawRoundRect` ở lane dưới cùng |
| **Phụ đề** | Khối xám `#262933` cùng mốc thời gian | cùng `translatedText`, không dữ liệu mới | không có |

**Tọa độ & cử chỉ** (giữ nguyên mô hình cũ, vì đã chạy ổn và phù hợp CapCut):
- **Kim phát cố định giữa viền nhìn thấy, nội dung trượt bên dưới** (`centerX + ((ms − playheadMs)/1000) × pxPerSec`). Mockup đặt kim ở x=300 chỉ để minh họa vị trí; **khi lập trình giữ kim ở giữa vùng track** như code cũ.
- Kéo ngang = tua (`detectDragGestures`, `deltaMs = −dragX / pxPerSec × 1000`) → `ScrubTo`.
- Chụm 2 ngón = thu phóng (`detectTransformGestures`) → `ChangeZoom(zoom)`.
- Chạm 1 khối ở lane *Lồng tiếng* hoặc *Phụ đề* = chọn → `SelectSegment(id, true)`.
- `pxPerSec` mặc định 56 (`DubbingStudioUiState.pxPerSec`).

**Thước thời gian:** giữ bước tick theo `pxPerSec` như cũ (≥110 → 1s, ≥50 → 2s, ≥25 → 5s, thấp hơn theo code hiện có), nhãn `formatRulerShort`. Chữ 10sp `onSurfaceVariant`.

**Khối được chọn:** viền ngoài 2dp màu `playhead` (trắng ở bản tối, `#12141A` ở bản sáng), offset 1dp (bản tối đã vẽ ở mockup). Cũ tô màu đặc hơn.

**Kim phát:** thanh 2dp màu `NexoTheme.colors.playhead` (trắng ở bản tối, `#12141A` ở bản sáng) xuyên toàn bộ ruler + 4 lane, tay cầm tròn 12dp ở đỉnh.

**Hiệu năng (bắt buộc):** chỉ vẽ khối trong khoảng nhìn thấy (`visibleLeftMs..visibleRightMs`, đã có ở code cũ); sóng âm lấy mẫu theo `pxPerSec` (không vẽ từng điểm); ảnh thu nhỏ video giải mã nền và cache.

### 5.7 Hộp thoại và bảng phụ `[ĐỔI] giao diện, [GIỮ] logic`
- `SegmentEditDialog`, `AudioSettingsDialog`, `SpeakerAndGlossaryDialog`: đổi từ `AlertDialog` giữa màn sang **bảng trượt từ phải (side sheet), rộng 360dp**, vì màn ngang thấp, hộp thoại giữa dễ che bàn phím. Giữ nguyên field, slider, `onSave`, `onDismiss`.
- `AudioSettingsDialog` (hiện 2 cột: bên trái chip engine + 3 công tắc `ducking / gpu / srt`, bên phải 3 slider âm lượng dub 0.2–1.5, gốc 0–1.0, trần tốc độ 1.0–1.55): đổi thành 1 cột trong sheet, nhóm *Giọng đọc*, *Trộn âm*, *Xuất*.
- Nút "Áp dụng"/"Hủy" cố định đáy sheet, cao 48dp.

### 5.8 Tiến trình và hoàn tất `[ĐỔI] giao diện, [GIỮ] logic`
- `ProcessingOverlay` (stepper 4 bước, equalizer, thời gian đã chạy/ETA, live feed): giữ cấu trúc 2 cột `0.48 / 0.52`, `widthIn(max = 820.dp)`, `heightIn(max = 460.dp)`. Đổi nền sang `surfaceContainer`, stepper dùng màu `primary`, bỏ viền. Nút *Thu nhỏ* / *Hủy* cao 48dp (đã có).
- `DockedProcessingBanner` (đang `Alignment.BottomCenter`): đặt **trên** timeline, không che vùng kim phát; cao 44dp.
- `CompletionSummaryBanner`: **bỏ chèn trong `Column`** (cũ chèn giữa thanh trên và hàng giữa, đẩy preview xuống). Mới: thẻ nổi đặt dưới thanh trên, căn giữa, rộng ≤ 480dp, tự ẩn sau khi người dùng chạm hành động. Giữ 4 hành động: *Xem câu cần sửa* (`JumpToFirstReviewSegment`), *Nghe thử* (`PreviewDubbedNow`), *Lưu vào thư viện* (`ExportToGallery`), *Đóng* (`DismissCompletionSummary`).

### 5.9 Màn thấp (thích ứng)
Tổng chiều cao cố định: thanh trên 44 + transport 26 + timeline 138 = **208dp**. Phần còn lại cho preview/inspector:

| Chiều cao khả dụng (sau inset) | Hành vi |
|---|---|
| ≥ 400dp | Bố cục chuẩn; lane 30dp |
| 360–399dp | Lane 26dp, ẩn nhãn phụ ở inspector; preview ≥ 150dp |
| < 360dp | Ẩn lane *Phụ đề* (bật lại qua rail *Phụ đề*), preview ≥ 130dp |

Cần kiểm thử trên 360×640 (xoay ngang = 640×360) và máy có tai thỏ (vẫn dùng `WindowInsets.safeDrawing` như cũ).

---

## 6. Màn hình Trang chủ

Khung 932×430. Hai cột, padding 20/24dp, khoảng cách 20dp. Cũ: cột trái `weight 0.37` cuộn dọc, cột phải `weight 0.63`. Mới: cột trái **cố định 300dp**, cột phải `weight 1f`.

### 6.1 Cột trái

| Thứ tự | Phần tử | Chi tiết | Đối chiếu cũ |
|---|---|---|---|
| 1 | Logo + tên | Ô 36dp gradient bo 10dp, "NexoTransV" 18sp/800, khẩu hiệu 11sp | Cũ chỉ có chữ màu `primary`; đưa chuỗi "NexoTransV" ra `strings.xml` (`DubbingHomeScreen.kt:189`) |
| 2 | **Dự án mới** | `NexoGradientButton` cao **72dp**, icon + 16sp/800. Mở Photo Picker (`PickVisualMediaRequest(VideoOnly)`), loading khi `state.isImporting` | Cũ: `Button` 48dp trong thẻ viền cyan (`create_project_button`) |
| 3 | Nhập từ thư mục | `NexoTonalButton` 44dp → `safDocumentLauncher.launch(arrayOf("video/*"))` | Cũ: `OutlinedButton` (`import_saf_button`) |
| 4 | Ngôn ngữ gốc | Chip theo `SourceLanguage.entries`, tag `lang_chip_${code}`. Ngôn ngữ chưa sẵn sàng (`!isReadyForMvp`) mờ và ghi "· sắp có" | Cũ: `FilterChip`, mọi chip đều chọn được. **[ĐỔI]**: chip "sắp có" không chọn được, chạm hiện snackbar. Event `SelectSourceLanguage` chỉ gửi với ngôn ngữ sẵn sàng |
| 5 | Mô hình | Chấm trạng thái (xanh khi `readiness.isAllReady`, vàng khi thiếu) + "Mô hình đã sẵn sàng" + nút *Quản lý* | Cũ: thẻ có `CheckCircle`/cảnh báo, nút `dubbing_models_manage` → `onManageModels` |

Khi mô hình thiếu: chấm vàng, dòng phụ liệt kê loại còn thiếu, nút đổi thành **Tải mô hình** (cùng `onManageModels`). Nút *Dự án mới* **không bị khóa** (cũ cũng cho tạo dự án khi thiếu mô hình; kiểm tra lại `DubbingHomeViewModel` trước khi đổi).

### 6.2 Cột phải
- **Hàng tiêu đề:** "Dự án gần đây" (16sp/800) + nút Cài đặt tròn 48dp (`home_settings_button`, `onOpenSettings`). Cũ: tiêu đề `dubbing_home_recent_projects` (kèm số lượng) + gợi ý `dubbing_home_tap_to_open`.
- **Lưới thẻ dự án:** `LazyVerticalGrid(GridCells.Adaptive(minSize = 200.dp))` `[GIỮ]` kiểu lưới như cũ. Mỗi thẻ (`ProjectDraftCard` → `ProjectCard`):
  - **Ảnh bìa 16:9** cao 104dp, góc dưới phải có huy hiệu thời lượng (`formatHomeDuration(durationMs)`). `[MỚI]`: thumbnail (mục 9). Tạm thời: gradient theo hash của `project.id`.
  - Tên dự án (13sp/700, 1 dòng).
  - Chip stage theo bảng dưới.
  - Thanh tiến độ 4dp theo stage.
  - Menu "⋮" 48dp: *Xóa* → `DeleteProject(id)` (cũ: nút xóa `dubbing_home_delete_cd` hiện trực tiếp trên thẻ; chuyển vào menu để tránh chạm nhầm).
  - Chạm thẻ → `OpenStudio(projectId)`.

| `ProjectStage` | Chip (nền / chữ) | Thanh tiến độ |
|---|---|---|
| `CREATED` | `#262933` / `#C9CEDA` ("Bản nháp") | rỗng |
| `ANALYZING`, `DUBBING` | `#0F3B4D` / `#2DE2E6` + vòng tròn xoay | không xác định (indeterminate) |
| `REVIEW_READY` | vàng nếu có câu `needsReview`, ngược lại xanh dương nhạt ("Cần xem lại · n") | 64% (đã phân tích, chưa lồng) |
| `COMPLETED` | `#173F36` / `#6FF0CB` ("Hoàn tất") | 100% màu mint |
| `FAILED`, `CANCELLED` | nền đỏ sẫm / `#FF7A7A` | rỗng, kèm `lastError` rút gọn |

  Nhãn chữ lấy từ `project.stage.toDubbingLabelRes()` `[GIỮ]`; thay `stageContainerColor(stage)` (cũ, hàm `@Composable` trả `Color`) bằng bảng trên.
- **Trạng thái rỗng:** minh họa + `dubbing_home_empty_title` / `dubbing_home_empty_desc` `[GIỮ]` + mũi tên chỉ về nút *Dự án mới*.
- **Thẻ quyền chạy nền** (dải dưới cùng, chỉ hiện khi thiếu quyền): "Pin và thông báo" + nút *Bật ngay*. Cũ: khối `dubbing_home_bg_title` trong cột trái với 2 nút (tối ưu pin `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, thông báo `POST_NOTIFICATIONS`), logic ở `BackgroundPermissionUtils.kt` `[GIỮ]`. Khi đủ quyền: ẩn thẻ.

---

## 7. Quản lý mô hình và Cài đặt (làm sau Studio và Trang chủ)

Mockup chưa vẽ hai màn này. Quy tắc áp dụng (không đổi bố cục 2 cột):

- **Models** (`ModelsScreen`): giữ cột trái `0.36` (tiêu đề, thẻ phần cứng) + cột phải `0.64` (`LazyColumn` nhóm theo `ModelCategory`: VAD, ASR, TRANSLATION, TTS, VOCAL_SEPARATION, DIARIZATION, OCR). `ModelPackCard`: đổi sang `NexoCard`, nút Tải/Dừng/Xóa cao 48dp, thanh tải 4dp màu `primary`, trạng thái *Đã cài* dùng chip mint. Giữ nguyên logic tải có resume, kiểm SHA-256.
- **Settings** (`SettingsScreen`): giữ 2 cột `0.48 / 0.52`; `SettingsSectionCard` → `NexoCard` không viền; công tắc dùng màu `primary` khi bật. Các nhóm hiện có: Giao diện (`ThemeMode`), Ngôn ngữ app, Chạy nền, Bộ nhớ đệm, mặc định lồng tiếng, giới thiệu.

---

## 8. Bảng đối chiếu sự kiện: UI mới ↔ ViewModel hiện có

`DubbingStudioViewModel` (events có sẵn) và vị trí gắn vào UI mới:

| Event | UI mới | Ghi chú |
|---|---|---|
| `StartPhase1Analyze` | TopBar: *Dịch lại / Phân tích*; nút trong inspector rỗng | `[GIỮ]` |
| `StartPhase2DubAndExport` | TopBar: *Lồng tiếng & Xuất / Lồng lại* | `[GIỮ]` |
| `CancelPipeline`, `ToggleProgressMinimized` | `ProcessingOverlay`, `DockedProcessingBanner` | `[GIỮ]` |
| `SelectSegment` | Chạm khối timeline, hàng danh sách | `[GIỮ]` |
| `OpenEditSegment`, `DismissEditSegment`, `SaveSegmentEdit` | Sửa tại chỗ + sheet mở rộng | `[ĐỔI]` cách tương tác |
| `UpdateSegmentSpeaker` | Chip người nói → menu | `[GIỮ]` |
| `ToggleMuteSegment`, `MergeSegmentWithNext`, `AuditionSegmentTts` | 3 nút hàng đáy inspector | `[GIỮ]` |
| `SetAudioSettingsOpen`, `UpdateAudioConfig` | Rail *Âm thanh* → sheet | `[GIỮ]` |
| `SetSpeakerGlossaryOpen`, `SaveSpeakerProfile`, `SaveGlossary` | Rail *Giọng đọc* → sheet | `[GIỮ]` |
| `SelectInspectorTab` | Rail *Lời thoại* (chạm lần 2) | `[GIỮ]` |
| `ScrubTo`, `UpdatePlayheadFromPlayer`, `SetPlaying`, `TogglePlayPause`, `SeekRelative` | Timeline kéo, transport | `[GIỮ]` |
| `TogglePreviewAudioMode`, `ToggleLiveDubOverlay` | Preview: phân đoạn nguồn âm; chip live overlay | `[GIỮ]` |
| `ChangeZoom` | Chụm 2 ngón; nút `−` `+` ở transport | `[GIỮ]` |
| `ExportToGallery`, `ShareOutputVideo`, `ShareSrtSubtitle` | Menu *Chia sẻ* ở TopBar | `[ĐỔI]` gom 3 nút thành 1 menu |
| `JumpToFirstReviewSegment`, `PreviewDubbedNow`, `DismissCompletionSummary` | Thẻ hoàn tất nổi | `[GIỮ]` |

Effect `TriggerHaptic`, `PlayAuditionWav`, `ShareFile`, `OpenModelsManager`, `SeekPlayer`, `ShowMessage` giữ nguyên.

`DubbingHomeViewModel`: `Refresh`, `SelectSourceLanguage`, `ImportVideo(uriString, displayTitle)`, `DeleteProject`; effect `OpenStudio`, `ShowMessage` `[GIỮ]` toàn bộ.

---

## 9. Việc cần code mới (ngoài UI thuần)

Những điểm mockup có nhưng **source hiện chưa hỗ trợ**. Không nên hứa tính năng này trước khi làm.

| # | Hạng mục | Hiện trạng | Việc cần làm |
|---|---|---|---|
| 1 | Ảnh thu nhỏ trên lane *Video* | Không có | Trích khung hình định kỳ (ví dụ mỗi 1–2s theo `pxPerSec`) bằng `MediaMetadataRetriever.getFrameAtTime`, cache vào thư mục dự án (`JsonProjectStorage` đã quản lý thư mục dự án). Giải mã trên `Dispatchers.IO`, chỉ cho khoảng đang nhìn thấy |
| 2 | Ảnh bìa dự án (Trang chủ) | `DubbingProject` không có field ảnh bìa | Trích 1 khung (~1s) khi `ImportVideo`, lưu đường dẫn. `coil-compose 2.7.0` có trong `gradle/libs.versions.toml` nhưng dòng dependency ở `app/build.gradle.kts:130` đang **bị comment** và chưa module nào dùng. Hoặc bật Coil cho `feature:dubbing:impl`, hoặc tự đọc bitmap từ file cache (không thêm thư viện) |
| 3 | Chỉnh tốc độ từng câu (rail *Tốc độ*) | `DubSegment.speedOverride` có, repository áp dụng (`coerceIn(0.8f, audioConfig.maxSpeedCap)`; riêng Piper không stretch lần hai), **UI/event chưa có** | Thêm `DubbingStudioUiEvent.SetSegmentSpeed(segmentId, speed)` + xử lý ở ViewModel/repository, và test (`DefaultDubbingRepositoryBackgroundTest` đã có ca liên quan `speedOverride`) |
| 4 | Lane *Phụ đề* + bật/tắt | Không có | Chỉ hiển thị (dữ liệu = `translatedText`). Cờ bật/tắt lane lưu trong `DubbingStudioUiState` |
| 5 | Kéo cạnh khối để đổi mốc thời gian | Không có (khối chỉ chọn được) | Chưa nằm trong mockup. Cần event đổi `startMs/endMs` và ảnh hưởng `AnchorTimeAligner`. **Để sau** |
| 6 | Lane *Nhạc nền* | `DubbingProject.accompanimentStemPath` có nhưng `vocalSeparator` chưa nối (`AppContainer` để `null`) | Chỉ làm khi tách giọng/nhạc hoàn thiện (mục 1 trong `public/assets/aistudio/nangcaplon__1__9932aee2.md`) |
| 7 | Chip "người nói" có tên giọng đọc | `speakerProfiles.displayName` có; map sang tên giọng cần kiểm tra `ttsEngineKind`/`speakerId` | Chỉ hiển thị |
| 8 | Chữ đậm 800 | `Type.kt` chưa khai `ExtraBold` | Thêm hoặc dùng Bold |

---

### 9.1 Trạng thái triển khai (đã viết, chưa biên dịch)

Phần logic của các mục 9.1–9.4 và 9.8 đã được viết vào source, **chỉ thêm, không sửa hành vi cũ**. Chưa chạy Gradle (môi trường không có Android SDK), nên cần build và chạy test ở máy bạn. Bản vá: `ui-features.patch` (toàn bộ), `ui-features-changed-files.zip` (chỉ các file đổi/mới).

| Mục | Đã làm | Chưa làm |
|---|---|---|
| 1. Ảnh thu nhỏ lane Video | `MediaProcessor.extractThumbnail` (mặc định trả lỗi, `AndroidMediaProcessor` triển khai bằng `MediaMetadataRetriever`), `DubbingRepository.thumbnailAt` (cache JPEG trong `thumbs/`, bước 2s, tối đa 2 luồng giải mã), `DubbingStudioViewModel.loadThumbnail`, composable `FilmstripLane` | Gắn `FilmstripLane` vào bố cục timeline mới |
| 2. Ảnh bìa dự án | Field `DubbingProject.coverImagePath` (mặc định `null`, JSON cũ vẫn đọc được), tự tạo `cover.jpg` khi `createProjectFromVideo` (lỗi thì bỏ qua) | Hiển thị trên thẻ dự án. Dự án tạo trước bản này chưa có ảnh bìa: dùng `thumbnailAt(id, 1000)` làm dự phòng |
| 3. Tốc độ từng câu | `DubbingRepository.updateSegmentSpeed` (ép 0.8 đến `maxSpeedCap`, xoá bản TTS đã cache của câu đó, đánh giá lại `AnchorTimeAligner`), event `SetSegmentSpeed(segmentId, speed?)` | Thanh trượt trong rail *Tốc độ*; test repository |
| 4. Lane Phụ đề | `isSubtitleLaneVisible` trong state, event `ToggleSubtitleLane` | Vẽ lane |
| 7. Màu sáng/tối mới | Module `:core:ui`: `NexoExtendedColors` (bản tối và sáng), `ProvideNexoColors` gắn vào `NexoTransVTheme`, `SegmentVisualState`, `fitRatio()`, `FitMeter`, test JVM | Thay palette Material 3 trong `Color.kt` (làm cùng bố cục mới để không đổi diện mạo màn cũ giữa chừng) |
| 8. Chữ đậm 800 | Khai `FontWeight.ExtraBold` trong `Type.kt` | Kiểm tra `plus_jakarta_sans.ttf` là variable font |

Lưu ý khi dùng: `AnchorTimeAligner` đang ép `speedOverride` tối thiểu 1.0 khi đo độ vừa khung, còn repository cho phép 0.8 khi tổng hợp. Chọn tốc độ dưới 1.0 sẽ có tác dụng ở bước TTS nhưng không làm câu "vừa khung" hơn trong ước tính.

### 9.2 Bảo toàn chức năng cũ (checklist trước khi gộp)

- Không đổi chữ ký hay hành vi của hàm đã có trong `DubbingRepository`; hàm mới đều có cài đặt mặc định, nên các lớp giả (fake) trong test hiện có vẫn biên dịch.
- Không đổi event cũ; chỉ thêm 2 event mới vào `DubbingStudioUiEvent`.
- `DubbingProject` chỉ thêm 1 field có giá trị mặc định (storage dùng `ignoreUnknownKeys` và `encodeDefaults`, nên đọc/ghi qua lại giữa bản cũ và mới đều an toàn).
- Tạo ảnh bìa không được làm hỏng việc tạo dự án: lỗi giải mã khung hình bị bỏ qua.
- Chạy lại toàn bộ test hiện có, đặc biệt `DefaultDubbingRepositoryBackgroundTest` (dùng fake `MediaProcessor`).

## 10. Dọn nợ trong lúc viết lại

1. Đưa chuỗi hard-code ra `strings.xml` (`values/` và `values-en/`): hint timeline ở `DubbingTimelineCanvas.kt:112`, "NexoTransV" ở `DubbingHomeScreen.kt:189`. Chạy `grep -rn 'text = "'` trên `feature/*/impl` để tìm thêm.
2. `StudioTopBar` truyền 10 lambda; gom thành `data class StudioActions` hoặc nhận `onEvent: (DubbingStudioUiEvent) -> Unit`, tránh danh sách tham số dài khi thêm nút.
3. `DubbingStudioScreen.kt` (~45 KB), `DubbingHomeScreen.kt` (~30 KB), `PipelineProgressComponents.kt` (~38 KB): tách mỗi composable thành file riêng khi viết lại (xem 12.2).
4. `AppContainer` không đổi.

---

## 11. Quyết định cần chốt trước khi code

| # | Câu hỏi | Đề xuất |
|---|---|---|
| 1 | ~~Studio luôn tối hay theo `ThemeMode`?~~ **Đã chốt:** hỗ trợ cả sáng và tối trên mọi màn, kể cả Studio | Xem 3.1b |
| 2 | Sửa lời tại chỗ hay giữ dialog? | Sửa tại chỗ + giữ dialog làm chế độ mở rộng |
| 3 | Ngôn ngữ "sắp có" có chọn được không? | Không chọn được, báo snackbar |
| 4 | Vị trí công tắc *live overlay*? | Chip góc dưới trái preview |
| 5 | Nút xóa dự án? | Chuyển vào menu "⋮" |
| 6 | Có làm lane *Video* ngay (cần mục 9.1) hay để dải màu phẳng giai đoạn đầu? | Dải màu phẳng ở giai đoạn 1, thumbnail ở giai đoạn 3 |
| 7 | Có tạo module `:core:ui` không? | Có, vì các `feature:*:impl` không phụ thuộc `:app` |

---

## 12. Kế hoạch triển khai

### 12.1 Các giai đoạn

| GĐ | Nội dung | Kết quả kiểm chứng |
|---|---|---|
| 1 | Token tối **và sáng** (`Color.kt`, `Theme.kt`, `NexoExtendedColors`, `Type.kt`), module `:core:ui`, các thành phần mục 4 | App chạy ở cả 2 chế độ, màu mới áp lên màn cũ, chưa vỡ layout |
| 2 | Trang chủ mới (không thumbnail thật) | Tạo / mở / xóa dự án, chọn ngôn ngữ, mở Models và Settings |
| 3 | Studio: khung (rail, top bar, preview, inspector, transport) | Toàn bộ event ở mục 8 hoạt động như cũ |
| 4 | Timeline nhiều track (lane Giọng gốc, Lồng tiếng, Phụ đề; chưa Video) | Kéo tua, chụm zoom, chọn khối giống cũ |
| 5 | Sheet (audio, giọng/thuật ngữ, sửa câu), overlay tiến trình, banner hoàn tất nổi | Chạy trọn pipeline: phân tích → sửa → lồng tiếng → xuất |
| 6 | Thumbnail video và ảnh bìa; `SetSegmentSpeed` (mục 9.1–9.3) | |
| 7 | Models và Settings | |

### 12.2 Cấu trúc file đề xuất

```
core/ui/                                  (module mới)
  theme/NexoColors.kt  NexoType.kt  NexoShapes.kt
  components/NexoButtons.kt  NexoChip.kt  NexoCard.kt  NexoRail.kt  FitMeter.kt
feature/dubbing/impl/.../studio/
  DubbingStudioScreen.kt                  (chỉ lắp ráp)
  StudioToolRail.kt  StudioTopBar.kt  VideoPreviewPane.kt
  SegmentInspector.kt  TransportBar.kt
  timeline/MultiTrackTimeline.kt  TimelineClip.kt  TimelineGestures.kt
  sheets/AudioSettingsSheet.kt  SegmentEditSheet.kt  SpeakerGlossarySheet.kt
  progress/ProcessingOverlay.kt  DockedProcessingBanner.kt  CompletionBanner.kt
feature/dubbing/impl/.../home/
  DubbingHomeScreen.kt  ProjectCard.kt  PermissionCard.kt
```

### 12.3 TestTag phải giữ nguyên (tests Robolectric/Compose hiện dùng)
`studio_back_button`, `studio_speakers_glossary_button`, `studio_audio_settings_button`, `studio_analyze_button`, `studio_dub_export_button`, `studio_save_gallery_button`, `studio_share_video_button`, `studio_share_srt_button`, `inspector_tab_detail`, `inspector_tab_list`, `preview_seek_back`, `preview_play_pause`, `preview_seek_forward`, `timeline_zoom_out`, `timeline_zoom_in`, `timeline_playhead_label`, `home_settings_button`, `create_project_button`, `import_saf_button`, `lang_chip_{code}`.

Khi gom 3 nút lưu/chia sẻ vào menu, các tag `studio_save_gallery_button`, `studio_share_video_button`, `studio_share_srt_button` gắn lên **mục menu**; test cũ cần mở menu trước khi chạm. Chạy lại `NexoTransVAppRobolectricTest`, `DubbingPipelineServiceRobolectricTest`, `SettingsScreenRobolectricTest` và các test `feature/dubbing/impl/src/test` sau mỗi giai đoạn.

---

## 13. Tiêu chí nghiệm thu

1. Mọi event ở mục 8 còn hoạt động; pipeline không bị sửa.
2. Studio hiển thị đúng ở 640×360, 780×360, 932×430 dp, có tai thỏ; không có chữ bị cắt ở khối quan trọng, nút chính luôn nhìn thấy.
3. Mọi nút tương tác có vùng chạm ≥ 48dp; mọi icon-only có `contentDescription`.
4. Màu trạng thái luôn có nhãn chữ đi kèm ở inspector; tương phản chữ ≥ 4.5:1.
5. Timeline kéo/zoom mượt trên dự án ≥ 500 câu (không rơi khung hình rõ rệt khi kéo; chỉ vẽ phần nhìn thấy).
6. Không còn chuỗi tiếng Việt hard-code trong composable; có đủ `values-en`.
7. `ThemeMode.SYSTEM/LIGHT/DARK` hoạt động đúng ở **mọi màn hình kể cả Studio**: không chữ/icon mất tương phản (≥ 4.5:1), kim phát và khối đang chọn luôn nhìn thấy, preview luôn nền đen. Đổi chế độ khi đang ở Studio không làm mất vị trí kim phát hay phần đang chọn.
8. Các test hiện có vẫn pass; thêm test cho `FitMeter`, ánh xạ trạng thái→màu (cả sáng và tối), và chip stage.

---

## 14. Rủi ro

| Rủi ro | Giảm thiểu |
|---|---|
| Màn ngang thấp (360dp) quá chật khi có 4 lane + inspector | Mục 5.9: lane thu nhỏ, ẩn lane phụ đề |
| Khối timeline 22dp khó chạm | Vùng chạm = cả lane, tối thiểu rộng 48dp; tăng lane theo chiều cao màn |
| Ảnh thu nhỏ video chậm, tốn RAM | Giải mã nền, cache đĩa, chỉ khoảng nhìn thấy, độ phân giải thấp (~160px cao) |
| Sửa tại chỗ gây lưu liên tục | Chỉ lưu khi Done hoặc mất focus, không lưu theo từng ký tự |
| Đổi layout làm vỡ test Compose | Giữ testTag (12.3), chạy test sau mỗi giai đoạn |
| Font 800 không tồn tại | Dùng Bold hoặc kiểm tra variable font (3.2) |
| Bản sáng của Studio chưa có mockup | Vẽ thêm artboard sáng trước giai đoạn 3; kiểm tra tương phản bằng bảng 3.1b |

---

*Tài liệu này mô tả đích đến của giao diện. Mockup là bản dựng tĩnh dựa trên đọc source, chưa chạy trên thiết bị thật; các kích thước dp cần được tinh chỉnh trên máy thật ở giai đoạn 3–4.*
