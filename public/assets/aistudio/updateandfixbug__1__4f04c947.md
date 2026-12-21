# NexoTransV: Lỗi cần sửa và đề xuất nâng cấp

Ngày rà soát: 21/12/2026. Nguồn: `nexotransv-dec-21-2026-10-44-55-am.zip`.
Mục tiêu dự án: đưa phần dựng video đạt bộ tính năng kiểu CapCut.

## 0. Cách dùng file này (dành cho AI thực hiện)

**Phạm vi rà soát.** Đọc `docs/CODEBASE_MAP.md` và đọc chọn lọc code phần dựng video. **Chưa build, chưa chạy test, chưa thử trên máy thật.** Phần dịch, TTS, ASR, OCR chưa được rà lỗi.

**Nhãn độ tin cậy:**

- `[CODE]`: thấy trực tiếp trong code.
- `[SUY LUẬN]`: suy ra từ code và hành vi thư viện, phải tái hiện trước khi sửa.

**Quy tắc làm việc:**

1. Với mỗi lỗi, viết test tái hiện (đỏ) trước, rồi mới sửa (xanh).
2. Sửa theo thứ tự ở mục 4. Mỗi lỗi hoặc nhóm nhỏ là một commit.
3. Môi trường container: không build APK, chỉ chạy JVM và Robolectric test (lệnh ở mục 9 của CODEBASE_MAP). Phần C++ cần host test bằng CMake/CTest; nếu thiếu công cụ thì nói rõ là chưa chạy.
4. Không sửa `signingConfigs`. Không thêm SHA-256 cho pack VieNeu. Giữ `@Config(sdk = [36])`.
5. Không làm mất dữ liệu dự án cũ: đổi schema thì thêm bước trong `ProjectSchemaMigrator`.
6. Cập nhật `CODEBASE_MAP.md` sau mỗi giai đoạn. Chỉ ghi "đã có" khi cả xem trước lẫn xuất đều chạy.

---

## 1. Lỗi nghiêm trọng (sai kết quả xuất hoặc hỏng dữ liệu dựng)

### B01. Engine native bỏ qua biến đổi của clip chính khi xuất `[CODE]`

- **Vị trí:** `core/media/src/main/cpp/include/nexo_edit/edit_plan.h` (`ClipSpec`), `src/plan/edit_plan.cpp`, `src/render/video_timeline_renderer.cpp`.
- **Bằng chứng:** `ClipSpec` không có `posX`, `posY`, `scale`, `transformRotationDeg`, `keyframesX/Y/Scale/Rotation/Opacity`; chỉ `OverlaySpec` có. `EditPlanBuilder` phía Kotlin vẫn gửi các trường này. Renderer cũng không dùng `clip.animIn/animOut/animLoop`.
- **Hậu quả:** người dùng pan, zoom, xoay, đặt keyframe, thấy đúng ở xem trước nhưng file xuất qua native không có.
- **Sửa:** thêm trường vào `ClipSpec`, parse, đánh giá theo thời gian cục bộ của clip bằng `anim_eval`, truyền ma trận vào compositor.
- **Nghiệm thu:** host test parse đủ trường; so ảnh khung hình xem trước và xuất tại 0%, 50%, 100% của keyframe.

### B02. Passthrough làm mất chỉnh sửa `[CODE]`

- **Vị trí:** `video_timeline_renderer.cpp`, `canUsePassthrough()`.
- **Bằng chứng:** với một clip, hàm không kiểm tra `adjustments`, `mask`, `chromaKey`, `blendMode`, `opacity`, biến đổi, animation, canvas.
- **Hậu quả:** ở chế độ xuất Auto, video chỉ chỉnh màu hoặc đổi canvas có thể được remux nguyên bản.
- **Sửa:** đảo logic thành "chỉ passthrough khi mọi trường hình ảnh và âm thanh đều ở mặc định", gồm cả canvas, độ phân giải, fps.
- **Nghiệm thu:** test bảng, mỗi trường khác mặc định phải trả `false`.

### B03. Sửa timeline làm mất giọng lồng ở file "Xuất video" `[CODE]` (đã đính chính)

> Bản rà 1 ghi là dùng lại bản mix cũ. **Mô tả đó sai:** bản mix bị xoá khi sửa.

- **Vị trí:** `DubbingProjectManager.kt` (`saveProjectEdit`, `invalidateDerivedMediaArtifacts`, `exportEditedVideoOnly`), `EditPlanBuilder.kt`.
- **Bằng chứng:** mọi lần lưu chỉnh sửa đều xoá `dubbed_mix.wav`. `exportEditedVideoOnly` chỉ lấy giọng lồng từ file này; `EditPlanBuilder` không đưa audio của `segments` vào plan.
- **Hậu quả:** lồng tiếng xong, chỉ cần sửa một chút rồi bấm "Xuất video" là file ra còn tiếng gốc, không có cảnh báo.
- **Sửa:** khi xuất, mix lại giọng lồng từ WAV từng câu theo timeline hiện tại.
- **Nghiệm thu:** lồng tiếng, thêm một marker, xuất: vẫn nghe giọng lồng.

### B04. Tách clip đảo ngược bị hoán đổi hai nửa `[CODE]`

- **Vị trí:** `core/common/.../EditOps.kt`, `split()`.
- **Bằng chứng:** nửa trái luôn giữ `srcStart..srcPos`. Với clip `reversed`, nửa trái trên timeline ứng với `srcPos..srcEnd`. Độ dài hai nửa dùng để kiểm tra `minClipMs` cũng bị đảo.
- **Sửa:** rẽ nhánh theo `reversed`.
- **Nghiệm thu:** trước và sau khi tách, `timelineToSource(t)` trả cùng `srcMs` (sai số một khung hình) với mọi `t`.

### B05. Tách clip sao chép nguyên thuộc tính theo thời gian `[CODE]`

- **Vị trí:** `EditOps.split()`.
- **Bằng chứng:** hai nửa là `target.copy(...)`, chỉ đổi id và khoảng nguồn.
- **Hậu quả:** keyframe không dời gốc thời gian; fade in/out và animation lặp ở điểm cắt; chuyển cảnh đầu vào xuất hiện thêm tại điểm cắt; đường cong tốc độ co lại vào từng nửa làm đổi tổng thời lượng.
- **Sửa:** chia keyframe và dời gốc (nội suy thêm keyframe tại điểm cắt); trái giữ fade in, animation in, chuyển cảnh; phải giữ fade out, animation out; cắt đường cong tốc độ thành hai đoạn đúng tỉ lệ.
- **Nghiệm thu:** tổng thời lượng và giá trị mọi thuộc tính theo thời gian không đổi sau khi tách. Áp dụng kiểm tra tương tự cho trim.

### B06. Chuyển cảnh không trộn hai clip `[CODE]`

- **Vị trí:** `src/gl/frame_compositor.cpp`, `video_timeline_renderer.cpp`.
- **Bằng chứng:** shader chỉ có một texture video nguồn (`uTex`); `CROSSFADE` chỉ tăng alpha của clip mới.
- **Hậu quả:** crossfade, slide, push hiện từ nền chứ không từ clip trước.
- **Sửa:** giữ khung clip ra (FBO), shader nhận `texFrom`, `texTo`, `progress`. Định nghĩa rõ quy tắc thời gian chồng lấp và cập nhật `TimelineMapper`, audio crossfade, phụ đề cho khớp.
- **Nghiệm thu:** khung giữa crossfade đỏ sang xanh phải là màu trộn của cả hai.

### B07. Nhiều hiệu ứng chồng nhau chỉ xuất một `[CODE]`

- **Vị trí:** `video_timeline_renderer.cpp`, vòng lặp chọn `activeEffect` có `break`.
- **Bằng chứng:** xem trước hỗ trợ tối đa 4 hiệu ứng (`MAX_STACKED_EFFECTS`), native lấy hiệu ứng đầu tiên.
- **Sửa:** chạy chuỗi pass theo đúng thứ tự, áp dụng cả `intensityKeyframes`.

---

### B08. Ghi `project.json` không an toàn `[CODE]`

- **Vị trí:** `JsonProjectStorage.kt` (`writeAtomic`, `loadAllProjects`).
- **Bằng chứng:** xoá file đích trước rồi mới `renameTo`. Khi đọc, lỗi giải mã bị nuốt bằng `getOrNull()`.
- **Hậu quả:** app bị tắt đúng khoảng giữa thì mất `project.json`, dự án biến mất khỏi danh sách mà không báo gì.
- **Sửa:** dùng `AtomicFile` hoặc move ghi đè nguyên tử, giữ một bản `.bak`, hiện dự án lỗi kèm nút khôi phục.
- **Nghiệm thu:** giả lập hỏng giữa lúc ghi, mở lại vẫn còn dự án.

### B09. Lồng tiếng trên timeline đã cắt dùng âm nền chưa cắt `[CODE]`

- **Vị trí:** `repository/Phase2DubRemuxRunner.kt`.
- **Bằng chứng:** nền để mix là `audio/original_mix.wav` (hoặc stem nhạc nền) của video nguồn, trong khi vị trí câu thoại theo timeline đã sửa. Bản mix này thay toàn bộ âm thanh của video đã dựng. Không thấy đưa `musicTracks` vào.
- **Hậu quả:** tiếng nền lệch hình; mất nhạc đã thêm; volume, tốc độ, fade của clip không có tác dụng lên âm thanh.
- **Sửa:** dựng âm thanh timeline trước (`renderAudio`), dùng nó làm nền rồi mới đặt giọng lồng. Gộp chung một đường mix với B03.
- **Nghiệm thu:** cắt bỏ 10 giây đầu, lồng tiếng: tiếng nền khớp hình, nhạc vẫn còn.

### B10. Native bỏ qua điểm bắt đầu và hiệu ứng của nhạc `[CODE]`

- **Vị trí:** `audio_timeline_renderer.cpp`, `edit_plan.h/.cpp`.
- **Bằng chứng:** Kotlin gửi `trimOffsetUs` và `audioEffect`, phía C++ không parse; nhạc luôn giải mã từ 0. Fallback Media3 thì có xử lý.
- **Hậu quả:** tách hoặc cắt đầu đoạn nhạc, file xuất phát lại từ đầu bài; hiệu ứng âm thanh mất.
- **Sửa:** parse hai trường, giải mã từ `trimOffsetUs`, áp `audio_fx`.

### B11. Giữ toàn bộ âm thanh timeline trong RAM `[CODE]`, nguy cơ OOM `[SUY LUẬN]`

- **Vị trí:** `audio_timeline_renderer.cpp`, vector `mixed`.
- **Tính toán:** 30 phút, stereo, 48 kHz, float là khoảng 690 MB, chưa kể bộ đệm giải mã.
- **Sửa:** mix theo khối vài giây và ghi WAV dần.

### B12. Lỗi giải mã audio bị biến thành im lặng `[CODE]`

`renderAudioTimeline` chỉ dừng khi `Cancelled` hoặc `Unsupported`. Lỗi khác để clip toàn số 0 và vẫn báo thành công. Cần trả lỗi hoặc cảnh báo rõ clip nào mất tiếng.

### B13. Hai thao tác sửa liên tiếp có thể đè nhau `[SUY LUẬN]`

`commitEdit` tính từ `proj` của UI state rồi lưu bất đồng bộ cả danh sách. Thao tác thứ hai đến trước khi state cập nhật sẽ ghi đè thao tác đầu. Sửa: gửi lệnh và áp lên bản mới nhất bên trong mutex. Test: gọi split rồi đổi volume ngay, cả hai phải còn.

### B14. Sửa gì cũng xoá video đã xuất và stem đã tách `[CODE]`

`saveProjectEdit` xoá `outputVideoPath`, stem giọng/nhạc, kể cả khi chỉ đổi marker, ảnh bìa hoặc cấu hình xuất. Người dùng phải chạy lại tách lời/nhạc. Chỉ nên huỷ sản phẩm phụ thuộc đúng phần vừa đổi; stem của video nguồn không phụ thuộc timeline.

---

## 2. Lỗi ở khung xem trước

### P01. Chưa thấy chuyển cảnh và đảo ngược `[CODE]`

`StudioPlayerSync.kt` phát playlist ExoPlayer chạy xuôi; shader xem trước không xử lý chuyển cảnh. Clip đảo ngược khi seek tính `srcMs` ngược nhưng vẫn phát xuôi, nên đầu phát dễ nhảy sai.

### P02. Chưa áp dụng âm thanh theo clip `[CODE]`

Trong `StudioPlayerSync.kt` không thấy dùng `clip.volume`, fade, `volumeKeyframes`. Nhạc nền không truyền `trimOffsetMs` và `audioEffect` sang `LiveDubOverlayClip`.

### P03. Nhạc và giọng lồng có thể bị kéo giãn theo tốc độ clip `[SUY LUẬN]`

`LiveDubOverlayAudioProcessor` nằm trong chuỗi audio processor của ExoPlayer, trộn trước bước đổi tốc độ (Sonic). Clip 2x có thể làm nhạc và giọng cũng 2x.

### P04. Mất nhạc và giọng khi đóng băng hoặc video không có tiếng `[SUY LUẬN]`

Đóng băng khung gọi `player.pause()`, nên processor không nhận dữ liệu. Nguồn không có track audio cũng có thể không chạy processor.

### P05. Đồng hồ phát phụ thuộc ExoPlayer và vòng lặp 33 ms `[CODE]`

Freeze được giả lập bằng `seekTo` lặp lại và đồng hồ ảo.

**Hướng sửa chung cho P01–P05:** làm một engine xem trước có đồng hồ timeline riêng, decoder cho từng lớp, dùng chung compositor và audio mixer với khâu xuất (mục 5).

---

## 3. Lỗi và thiếu sót khác

| ID | Mức | Vấn đề | Hướng xử lý |
|---|---|---|---|
| M01 | Cao `[CODE]` | Thêm ảnh làm clip: `addMediaSourceAndClip` từ chối thời lượng `<= 0`, trong khi trình chọn cho phép chọn ảnh | Thêm loại nguồn `IMAGE`, thời lượng mặc định 3 giây, decode ảnh ở cả xem trước và xuất |
| M02 | Cao `[CODE]` | "Xuất video" chạy trong `viewModelScope`; luồng này không gọi notifier foreground service | Chuyển sang scope ứng dụng kèm foreground service, có huỷ và khôi phục tiến trình |
| M03 | Cao `[CODE]` | `PIP_VIDEO` và `ADJUSTMENT` mới có trong enum/contract, chưa có UI và dựng hình | Làm cùng timeline đa track |
| M04 | Trung bình `[CODE]` | `smoothSlowMo` được parse nhưng renderer không dùng | Nội suy khung (optical flow) hoặc ẩn nút cho tới khi có |
| M05 | Trung bình `[CODE]` | Bánh xe màu, tone curve có mô hình nhưng chưa thấy UI | Làm UI, kiểm tra khớp xem trước/xuất |
| M06 | Trung bình `[CODE]` | Fallback Media3 không hỗ trợ `mixDub`, `extractThumbStrip`; không thấy xử lý chuyển cảnh | Khai báo năng lực từng engine, báo người dùng tính năng sẽ bị bỏ trước khi xuất |
| M07 | Trung bình `[CODE]` | Ứng dụng khai báo quyền đọc media rộng (bản cá nhân) | Trước khi lên Play, quay về Photo Picker như ghi chú trong manifest |
| M08 | Thấp `[CODE]` | `DubbingStudioEditHandler.kt` dài hơn 1.100 dòng, `MultiTrackTimeline.kt` hơn 1.000 dòng | Tách theo nhóm lệnh và theo lane khi làm đa track |

---

## 4. Thứ tự sửa đề xuất

1. **Đợt 1, chặn mất dữ liệu và mất tiếng:** B08, B02, B03, B09, B04, B05.
2. **Đợt 2, xuất đúng:** B01, B10, B07, B06.
3. **Đợt 3, độ bền:** B11, B12, B13, M02, M01.
4. **Đợt 4:** giai đoạn kiến trúc ở mục 5, giải quyết P01–P05 và M03.

Không nên vá riêng P01–P05 trên playlist ExoPlayer, vì phần này sẽ được thay.

---

## 5. Đề xuất kiến trúc lõi

### 5.1 Mô hình timeline

```
Project
 ├─ canvas, fps, sampleRate
 ├─ assets[]     : VIDEO | IMAGE | AUDIO | FONT | LUT | STICKER
 └─ tracks[]     : thứ tự = thứ tự lớp
      └─ items[] : id, assetId, timelineStart, duration,
                   sourceIn, sourceOut, speedMap,
                   transform, effects[], keyframes[], transitionIn
```

- Thời gian dùng microsecond kiểu `Long`.
- Track chính giữ chế độ nam châm; track phụ đặt tự do.
- Mọi thay đổi đi qua lệnh bất biến, có undo/redo.
- Migrator chuyển `videoClips`, `overlays`, `musicTracks`, `effectClips`, `segments` sang mô hình mới; giữ bản sao `project.json` cũ.

### 5.2 Một nguồn sự thật cho dựng hình

- `evaluate(timeline, t)` trả về danh sách lớp và tham số tại thời điểm `t`.
- Xem trước và xuất cùng dùng kết quả đó, cùng shader, cùng audio mixer.
- Khác nhau duy nhất: xem trước vẽ ra Surface (cho phép giảm độ phân giải), xuất đẩy vào encoder.
- Hiệu ứng khai báo bằng registry: id, tham số, shader, tên hiển thị. Thêm hiệu ứng không phải sửa ở nhiều nơi.

### 5.3 Hiệu năng

Proxy 540p cho video lớn, cache thumbnail và waveform, giới hạn decoder đồng thời theo máy, xử lý HDR sang SDR trong cùng pipeline thay vì đổi engine.

### 5.4 Kiểm thử bắt buộc

- Golden frame: so xem trước với xuất cho từng tính năng.
- Property test: split, trim, move, speed không làm đổi ánh xạ thời gian ngoài ý muốn.
- Test đồng bộ A/V với timeline dài.

---

## 6. Lộ trình tính năng kiểu CapCut

Trạng thái: **Có** (thấy trong code, chưa chạy thử), **Một phần**, **Chưa thấy**, **Chưa kiểm**.

| Nhóm | Tính năng | Trạng thái |
|---|---|---|
| Cơ bản | Cắt, tách, trim, sắp xếp, nhân bản | Một phần (B04, B05) |
| Cơ bản | Tốc độ, đường cong tốc độ, đảo ngược, đóng băng | Một phần |
| Cơ bản | Crop, xoay, lật, canvas | Có |
| Cơ bản | Ảnh làm clip | Chưa hoạt động (M01) |
| Lớp | PiP, nhiều track video, lớp điều chỉnh | Chưa thấy |
| Lớp | Mask, blend, chroma key | Có |
| Chuyển động | Keyframe, pan/zoom/xoay | Một phần (B01) |
| Hình ảnh | Filter, chỉnh màu, LUT | Một phần |
| Hình ảnh | Chuyển cảnh, hiệu ứng | Một phần (B06, B07) |
| Hình ảnh | HSL, bánh xe màu, đường cong qua UI | Chưa thấy / Một phần |
| Chữ | Chữ, mẫu chữ, sticker, animation | Một phần |
| Chữ | Phụ đề tự động | Có |
| Chữ | Karaoke theo từ | Một phần, chưa kiểm |
| Âm thanh | Nhạc, fade, tách tiếng, dò beat | Một phần |
| Âm thanh | Ghi âm lời bình, khử ồn cho clip, đổi giọng | Chưa kiểm |
| AI | Lồng tiếng, dịch, nhân bản giọng, tách lời/nhạc | Có (chưa rà lỗi) |
| AI | Tách nền người, chống rung, làm đẹp, tự reframe | Chưa thấy |
| Xuất | Độ phân giải, fps, H.264/HEVC | Có |
| Xuất | 2K/4K, bitrate tuỳ chọn, HDR, GIF | Chưa kiểm |
| Mẫu | Lưu và áp template cục bộ | Chưa kiểm |

### Giai đoạn A: Nền đúng
Mục 1, M01, M02. **Xong khi:** mọi tính năng đang có cho ra file xuất đúng như mô hình.

### Giai đoạn B: Timeline đa track và compositor chung
Mục 5. **Xong khi:** golden frame xem trước và xuất khớp trong sai số cho phép; P01–P05 hết.

### Giai đoạn C: Dựng nâng cao
PiP, lớp điều chỉnh, ảnh và GIF, chọn nhiều, gộp nhóm, compound clip, ghi âm lời bình, keyframe cho mọi tham số, trình sửa đường cong easing.

### Giai đoạn D: Sáng tạo
Trình soạn chữ đầy đủ, animation theo ký tự và từ, karaoke, font nhập ngoài, registry hiệu ứng và chuyển cảnh, HSL, bánh xe màu, curves, scopes.

### Giai đoạn E: AI trên máy
Tách nền người, bám đối tượng, tự reframe, chống rung, khử ồn, cắt khoảng lặng, dựng theo lời thoại (xoá chữ là xoá đoạn video). Chọn model có giấy phép cho phép dùng, tải theo pack như Models Hub hiện có, có đo RAM và nhiệt.

### Giai đoạn F: Mẫu và hệ sinh thái
Template cục bộ (JSON timeline và ô thay media), nhập/xuất gói dự án. Kho mẫu và nhạc trên mây, cộng tác, AI tạo sinh cần máy chủ, bản quyền nội dung và chi phí vận hành, nên quyết định riêng.

Không sao chép tên, icon, mẫu, sticker, nhạc hay tài nguyên của CapCut. Chỉ học cách tổ chức tính năng.

---

## 7. Việc đầu tiên nên giao cho AI

```
Đọc docs/CODEBASE_MAP.md và updateandfixbug.md.
Làm Đợt 1 (B08, B02, B03, B09, B04, B05).
Với mỗi lỗi: xác nhận lại trong code, viết test tái hiện, sửa, chạy test.
Nếu code khác mô tả trong file, báo lại trước khi sửa.
Kết thúc bằng danh sách file đã đổi và những gì chưa kiểm chứng được.
```
