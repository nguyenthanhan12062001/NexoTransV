# Đề xuất nâng cấp công cụ dựng video NexoTransV theo hướng CapCut (bản chi tiết)

> **Cơ sở:** (1) `docs/CODEBASE_MAP.md` v2.0.10 / beta-v2.1.0-beta.11 và code thực tế (`EditModels.kt`, `EditOps.kt`, `E3OverlayToolsPanel.kt`, `OverlayBitmapRasterizer.kt`, `frame_compositor.cpp`, `StudioToolRail.kt`, `VideoPreviewPane.kt`); (2) tra cứu tài liệu/hướng dẫn chính thức và bài đánh giá về CapCut (mobile, desktop, web) — danh sách nguồn ở Phụ lục B.
> **Lưu ý trung thực:** CapCut đổi giao diện và gói Free/Pro thường xuyên; tên menu có thể khác theo bản. Tài liệu này mô tả *hành vi tính năng*, không sao chép giao diện. Các tính năng AI tạo sinh đám mây của CapCut (tạo video bằng Seedance/Kling/VEO, credits…) **không nằm trong phạm vi** vì NexoTransV là ứng dụng offline-first cho lồng tiếng.

---

## 0. Tóm tắt điều hành

1. NexoTransV đã có **khung xương đúng** (timeline đa track, engine C++ GLES3, `EditPlan`, undo/redo) nhưng mới ở mức "cắt ghép + vài hiệu ứng cố định". CapCut mạnh nhờ 6 trụ cột mà NexoTransV chưa có hoặc mới có sơ sài:
   - **Keyframe** mọi thuộc tính + preset animation vào/ra/lặp.
   - **Đa lớp thật sự** (overlay/PiP) có mask, blend, chroma key, độ mờ.
   - **Chữ & phụ đề cao cấp** (mẫu, animation, từng-từ-một, nhiều font).
   - **Điều khiển thời gian**: speed curve, tua ngược, slow-mo mượt (nội suy khung).
   - **Màu sắc chuyên sâu**: Basic/HSL/Curves/Color wheels/LUT.
   - **Timeline thông minh**: magnet track chính, linkage, snap, marker, khóa/ẩn/tắt tiếng track, compound clip.
2. Bản đề xuất cũ (3 đợt A/B/C) **quá thô**. Nghiên cứu cho thấy phải làm **Giai đoạn 0 – Nền móng** trước (mô hình đa lớp + keyframe + effect stack + preview bằng GL), nếu không mọi tính năng sau sẽ phải làm lại.
3. Đề xuất **9 giai đoạn** (0 → 8), mỗi giai đoạn build được, có test, tương thích ngược `project.json`.
4. **Lợi thế riêng** của NexoTransV mà CapCut không có: lồng tiếng AI offline (VieNeu/Piper), ASR + dịch, tách giọng Spleeter, nhân bản giọng, từ điển phát âm. Công cụ dựng phải **giữ đồng bộ với `DubSegment`** — đây vừa là ràng buộc vừa là điểm bán.

---

## 1. Bản đồ tính năng CapCut (đã tra cứu)

Nhóm theo cách người dùng CapCut thao tác. Cột "Nguồn" tham chiếu Phụ lục B.

### 1.1 Timeline & thao tác cơ bản
| Tính năng CapCut | Mô tả hành vi | Nguồn |
|---|---|---|
| Multi-track | Track chính + nhiều track phụ cho overlay, chữ, sticker, nhạc, hiệu ứng | B11, B12 |
| **Main Track Magnet** | Clip phụ/chữ/sticker "dính" vào clip chính bên dưới; xóa clip chính thì khoảng trống tự khép (ripple); tắt thì lớp phụ nổi tự do | B11, B12, B13 |
| **Auto Snapping** | Cạnh clip hít vào playhead, marker, cạnh clip khác | B11, B12 |
| **Linkage** | Chữ/sticker gắn vào điểm của clip và di chuyển cùng clip | B12 |
| Hide / Lock / Mute track | Điều khiển ở đầu mỗi track | B12 |
| Marker | Đánh dấu điểm, dùng để snap theo nhịp nhạc | B12, B14 |
| Group / Compound clip | Gộp nhiều clip thành một; mở ra/hoàn tác được | B12 |
| Split / Split all / In-Out point | Cắt tại playhead, cắt mọi track | B12 |
| Zoom timeline (pinch), fit-to-screen | Phóng to để cắt chính xác | B12, B15 |
| Freeze, Reverse, Mirror, Replace clip | Thao tác nhanh trên clip | B12, B16 |
| Undo/Redo | — | — |

### 1.2 Keyframe & animation
| Tính năng | Mô tả | Nguồn |
|---|---|---|
| Keyframe bằng nút "◆" | Đặt keyframe tại playhead; đổi giá trị ở hai thời điểm → CapCut nội suy | B1, B2, B3 |
| Thuộc tính keyframe | Vị trí, scale, xoay, độ mờ, blend; cả **âm lượng** audio | B2, B4, B5 |
| Kéo keyframe để đổi thời điểm | — | B5 |
| Đồ thị easing (Ease in/out, v.v.) | Có trên desktop, mobile tùy bản | B6 |
| **Preset animation** | Vào / Ra / Kết hợp (combo) / Lặp cho clip, chữ, sticker | B7, B8 |

### 1.3 Overlay, PiP, mask, blend, chroma key
| Tính năng | Mô tả | Nguồn |
|---|---|---|
| Overlay (PiP) | Thêm video/ảnh lớp trên; kéo, phóng, xoay trực tiếp trong preview | B9, B10 |
| Opacity | Làm lớp trong suốt | B9 |
| **Blend mode** | Screen, Multiply, Overlay… để trộn texture/light leak/double exposure | B9, B17 |
| **Mask** | Linear/ngang, Mirror, Circle, Rectangle, Heart, Star, Split, Filmstrip, **Draw (vẽ tay)**; có **Feather** (làm mờ viền), **Invert**, chỉnh vị trí/xoay/kích thước | B18, B19 |
| **Chroma key** | Chọn màu bằng ống hút, chỉnh *Strength*, *Shadow*, *Edge* | B20, B21 |
| Remove BG | Tự động (AI) hoặc thủ công (vẽ) | B22 |

### 1.4 Thời gian
| Tính năng | Mô tả | Nguồn |
|---|---|---|
| Speed thường | Chậm tới **0.1x** (bản Windows ghi tới 100x) | B23, B24 |
| **Speed curve** | Preset **Montage, Hero, Bullet, Jump Cut, Flash In, Flash Out** + Custom (kéo điểm trên đường cong) | B25, B26 |
| **Smooth slow-mo** | Nội suy khung (optical flow) để slow-mo không giật | B25, B27 |
| Freeze frame, Reverse | — | B12, B25 |

### 1.5 Chữ, phụ đề, giọng nói
| Tính năng | Mô tả | Nguồn |
|---|---|---|
| Text + font + style | Font tích hợp, màu, viền, bóng, nền, căn lề | B28 |
| **Text template** | Mẫu chữ động dựng sẵn theo chủ đề | B29 |
| Animation chữ | Vào/ra/lặp; *scrolling text* | B7 |
| **Auto captions** | ASR tự tạo phụ đề; tài liệu mô tả hỗ trợ khoảng 30 ngôn ngữ (có tiếng Việt) | B30, B31 |
| **Auto lyrics** | Nhận diện lời bài hát | B31 |
| Bilingual captions, Highlight keyword | Phụ đề song ngữ; tô nổi từ khóa | B32 |
| **Word-by-word animation** | Hiệu ứng chữ chạy từng từ (người dùng báo là có trên mobile trước) | B33 |
| Text-to-speech | Giọng đọc nhiều ngôn ngữ; đồng bộ speech-to-text | B30, B34 |
| Sticker, emoji, ảnh từ thư viện | — | B31 |

### 1.6 Màu sắc
| Tính năng | Mô tả | Nguồn |
|---|---|---|
| Basic | Exposure, brightness, contrast, saturation, **vibrance**, **highlights, shadows**, temperature, tint, fade | B35, B36 |
| **HSL** | Chỉnh riêng từng dải màu (hue/sat/lightness) | B35, B37 |
| **Curves** (RGB + Luma) | Đường cong tông màu | B35, B38 |
| **Color wheels** | Shadows / midtones / highlights riêng | B35, B38 |
| **LUT** | Nhập `.cube` / `.3dl`, có thanh cường độ | B35, B39 |
| Color match, Auto adjust | Khớp màu giữa clip | B35 |
| Filters | Bộ lọc dựng sẵn có thanh cường độ | B36 |

### 1.7 Hiệu ứng & chuyển cảnh
| Tính năng | Mô tả | Nguồn |
|---|---|---|
| Video effects | Glitch, blur, VHS, chromatic aberration, light leak, distortion, neon, retro… (chỉnh được cường độ/tham số) | B40, B41 |
| Body effects | Hiệu ứng bám người (làm mỏng, stroke, mood…) — cần phân đoạn người | B40, B42 |
| **Transitions theo nhóm** | Trending, Basic, Camera, Overlay, Light, Split, Distortion, Glitch, Blur, Slide, MG, Mask, Social… | B43, B44 |
| Áp dụng cho toàn bộ | Một chuyển cảnh cho mọi điểm nối | B43 |

### 1.8 Âm thanh
| Tính năng | Mô tả | Nguồn |
|---|---|---|
| Volume, fade in/out, pitch, speed | — | B45, B46 |
| **Noise reduction**, **Enhance voice**, **Loudness normalization** | Làm sạch tiếng, chuẩn hóa độ to | B45, B47 |
| **Voice changer / voice effects** | Đổi giọng | B45, B48 |
| **Extract audio / Extract voice** | Tách âm thanh khỏi clip | B46, B49 |
| **Beat detection** | Tự đánh dấu nhịp để snap | B45, B50 |
| Vocal isolation | Tách giọng khỏi nhạc | B47 |
| SFX library, Voiceover (ghi trực tiếp) | — | B46 |
| Audio keyframe | Hạ nhạc nền khi có thoại | B2, B5 |

### 1.9 Công cụ thông minh (Smart tools)
| Tính năng | Mô tả | Nguồn |
|---|---|---|
| **Auto reframe** | Đổi tỉ lệ khung nhưng giữ chủ thể trong khung | B51, B52 |
| **Stabilize** | Chống rung | B53 |
| Retouch / Body reshape | Làm đẹp mặt/thân | B53, B54 |
| Enhance quality / Upscale, Denoise | Tăng chất lượng hình | B55, B56 |
| Relight, Flicker removal | — | B56 |
| **Motion tracking** | Chữ/sticker bám theo đối tượng | B31, B57 |
| Optical flow | Làm mượt chuyển động | B55 |

### 1.10 Xuất bản & quy trình
| Tính năng | Mô tả | Nguồn |
|---|---|---|
| Độ phân giải 1080p / 2K / 4K, fps tới 60, bitrate, H.264 / HEVC | Tùy thiết bị và nguồn | B58, B59 |
| Preset theo nền tảng | TikTok/Reels/Shorts 9:16, YouTube 16:9 / 4K, vuông 1:1 | B58, B60 |
| **Templates** (dựng sẵn, thay clip vào ô trống) | Có cả mẫu tạo bởi cộng đồng | B29, B61 |
| Cover/thumbnail | — | — |

---

## 2. So sánh với NexoTransV hiện tại

**Quy ước:** ✅ có đủ · 🟡 có một phần · ❌ chưa có.
**Ưu tiên:** P0 (nền móng/bắt buộc) · P1 (giá trị cao) · P2 (nên có) · P3 (để sau/tùy chọn).
**Độ khó:** S (1–2 ngày) · M (3–5 ngày) · L (1–2 tuần) · XL (>2 tuần). Ước lượng thô, chưa tính chạy CI/NDK trên máy thật.

### 2.1 Timeline
| Hạng mục | NexoTransV | Gap | Ưu tiên | Khó |
|---|---|---|---|---|
| Multi-track | 🟡 Có lane cố định (chữ / clip / waveform / dub / nhạc / phụ đề); **không** có nhiều track video/overlay | Track động có `trackIndex`/`layer` | P0 | L |
| Main track magnet + ripple delete | 🟡 "Magnetic timeline" cho track chính (`TimelineMapper`, `deleteClip`) | Lớp phụ chưa "dính" vào clip chính | P1 | M |
| Linkage (chữ/sticker bám clip) | ❌ Overlay dùng `startMs/endMs` tuyệt đối | Thêm `anchorClipId` + offset | P1 | M |
| Snapping | ✅ ~8dp + haptic (VideoClipLane) | Mở rộng snap sang marker/overlay/beat | P2 | S |
| Hide / Lock / Mute track | ❌ | Thêm cờ theo track + nút đầu track | P1 | M |
| Marker | ❌ | Model + UI + snap | P1 | S |
| Group / Compound clip | ❌ | Gộp clip → sub-timeline | P3 | XL |
| Split all / In-Out | 🟡 Split tại playhead | Split mọi track | P2 | S |
| Replace clip, Mirror nhanh | ❌ (có `flip`) | Replace giữ keyframe/hiệu ứng | P2 | S |
| Multi-select + thao tác hàng loạt | 🟡 Chỉ ở danh sách segment | Chọn nhiều clip/overlay | P2 | M |

### 2.2 Keyframe & animation
| Hạng mục | NexoTransV | Gap | Ưu tiên | Khó |
|---|---|---|---|---|
| Keyframe | ❌ (`OverlayItem.x/y/scale/rotation/opacity` là hằng số) | Hệ keyframe tổng quát | **P0** | XL |
| Easing | ❌ | Linear / Ease in/out/in-out / Hold / Bezier | P0 | M |
| Preset animation vào/ra/lặp | ❌ | Bộ preset cho overlay & clip | P1 | L |
| Keyframe audio (volume envelope) | ❌ (`volume`, `fadeIn/Out` tĩnh) | Envelope âm lượng | P1 | M |

### 2.3 Overlay/PiP/Mask/Blend/Chroma
| Hạng mục | NexoTransV | Gap | Ưu tiên | Khó |
|---|---|---|---|---|
| Video/ảnh overlay (PiP) | ❌ (`OverlayKind.STICKER/BITMAP` có khai báo, chưa có UI) | Track video phụ + UI | **P0** | XL |
| Gesture kéo/xoay/phóng | 🟡 Chỉ crop 4 góc | Transform bằng 2 ngón trong preview | P0 | M |
| Opacity | 🟡 Có `OverlayItem.opacity` nhưng chưa có UI | UI + keyframe | P1 | S |
| Blend mode | ❌ | Shader blend (Normal/Screen/Multiply/Overlay/Add…) | P1 | L |
| Mask | ❌ | Shape + feather + invert + draw | P1 | L |
| Chroma key | ❌ | Shader keying (strength/shadow/edge) | P2 | M |
| Remove BG (AI) | ❌ | Mô hình phân đoạn ONNX | P3 | XL |

### 2.4 Thời gian
| Hạng mục | NexoTransV | Gap | Ưu tiên | Khó |
|---|---|---|---|---|
| Tốc độ đều | 🟡 **0.25–4x** (`MIN/MAX_SPEED`) | Mở rộng 0.1x → ~10x (ghi rõ giới hạn) | P1 | S |
| **Speed curve** | ❌ | Đường cong điều khiển + preset | **P1** | XL |
| Reverse | ❌ | Giải mã theo GOP rồi đảo | P1 | L |
| Smooth slow-mo (nội suy khung) | ❌ | Blend khung / optical flow nhẹ | P2 | L–XL |
| Freeze frame | ✅ (`freezeFrame`, `freezeAtSrcUs`) | — | — | — |

### 2.5 Chữ & phụ đề
| Hạng mục | NexoTransV | Gap | Ưu tiên | Khó |
|---|---|---|---|---|
| Font | 🟡 1 font Bold (`Typeface.DEFAULT`) | Thư viện font tiếng Việt + chọn font | **P0** | M |
| Style chữ | 🟡 Màu chữ, màu nền, cỡ chữ; 4 swatch | Viền, bóng, gradient, nền bo góc, căn lề, giãn chữ/dòng, HSV picker | P0 | M |
| Animation chữ | ❌ | Vào/ra/lặp + typewriter + scrolling | P1 | L |
| Text template | ❌ | 12–20 mẫu (có hoạt ảnh) | P1 | L |
| **Auto captions** | ✅ **Mạnh hơn CapCut ở lồng tiếng**: ASR (SenseVoice) + dịch + SRT/bilingual | Style động cho phụ đề đã có | P1 | M |
| **Word-by-word / karaoke** | ❌ | Cần timestamp theo từ từ ASR (kiểm tra SenseVoice có cho không; nếu không → ước lượng theo ký tự/âm tiết) | P1 | L |
| Highlight keyword | ❌ | Tô nổi từ trong glossary/NER đơn giản | P3 | M |
| Text-to-speech | ✅ **Mạnh hơn CapCut** (VieNeu Turbo/Nano, Piper, clone giọng) | — | — | — |
| Sticker/emoji | ❌ | Thư viện + ảnh người dùng | P1 | M |

### 2.6 Màu sắc
| Hạng mục | NexoTransV | Gap | Ưu tiên | Khó |
|---|---|---|---|---|
| Filters | 🟡 6 preset cố định + brightness/contrast/saturation | Preset nhiều hơn + **thanh cường độ** | P1 | S |
| Basic mở rộng | ❌ | Exposure, vibrance, highlights, shadows, whites, blacks, temperature, tint, sharpen, vignette, grain, fade | P1 | M |
| HSL | ❌ | 8 dải màu × H/S/L | P2 | M |
| Curves | ❌ | RGB + Luma | P2 | M |
| Color wheels | ❌ | Lift/Gamma/Gain | P2 | M |
| LUT import `.cube`/`.3dl` | 🟡 6 LUT cứng trong shader | Nạp LUT 3D bằng texture | P2 | M |
| Color match, Auto adjust | ❌ | Thống kê histogram | P3 | M |

### 2.7 Hiệu ứng & chuyển cảnh
| Hạng mục | NexoTransV | Gap | Ưu tiên | Khó |
|---|---|---|---|---|
| Transitions | 🟡 4 (`NONE, CROSSFADE, SLIDE_LEFT, WIPE_LEFT`) | Thư viện ≥ 20, **phân nhóm**, áp dụng cho tất cả | P1 | L |
| Video effects | ❌ | Blur, vignette, grain, glitch/RGB split, VHS, pixelate, mirror, light leak, zoom pulse, shake… (mỗi cái có tham số) | P1 | L |
| Track hiệu ứng (đặt theo thời gian) | ❌ | Lane Effects có start/end | P1 | M |
| Body effects | ❌ | Cần phân đoạn người | P3 | XL |

### 2.8 Âm thanh
| Hạng mục | NexoTransV | Gap | Ưu tiên | Khó |
|---|---|---|---|---|
| Volume/fade | ✅ | Thêm envelope | P1 | M |
| Pitch/speed audio | ✅ WSOLA time-stretch (`StreamingAudioEngine`) | Pitch shift riêng | P2 | M |
| **Vocal isolation** | ✅ **Spleeter Direct-ORT** | Đưa thành nút trên clip dựng | P2 | S |
| Extract audio thành track riêng | ❌ | Tách audio ↔ clip | P1 | M |
| Voiceover (ghi âm) | ❌ | `AudioRecord` + track | P1 | M |
| SFX library | ❌ | Bundle gói nhỏ + import | P2 | M |
| Noise reduction / Enhance voice | ❌ | RNNoise/ONNX denoiser (đã có `OnnxDenoiserRunner` cho VieNeu — tái dùng được?) | P2 | L |
| Loudness normalize | 🟡 RMS clip normalization | LUFS toàn cục | P2 | M |
| Voice changer | ❌ | Pitch/formant shift | P3 | M |
| Beat detection | ❌ | Onset/tempo → marker | P2 | M |

### 2.9 Smart tools
| Hạng mục | NexoTransV | Gap | Ưu tiên | Khó |
|---|---|---|---|---|
| Auto reframe | ❌ (có Canvas CONTAIN/COVER + crop thủ công) | Phát hiện chủ thể + đường đi khung (keyframe tự sinh) | P2 | XL |
| Stabilize | ❌ | Ước lượng chuyển động + warp | P3 | XL |
| Motion tracking | ❌ | Theo vết điểm/vùng → keyframe | P3 | XL |
| Denoise/Enhance/Upscale | ❌ | Mô hình ONNX nặng | P3 | XL |

### 2.10 Xuất bản & quy trình
| Hạng mục | NexoTransV | Gap | Ưu tiên | Khó |
|---|---|---|---|---|
| Độ phân giải/fps/codec | ✅ Auto/Fast/Re-encode, Gốc/720p/1080p, Gốc/30/60, H.264/HEVC | Thêm 1440p/4K (theo thiết bị), bitrate | P2 | M |
| Preset nền tảng | 🟡 Có tỉ lệ canvas | Preset 1 chạm (TikTok/Reels/YouTube/Shorts) = tỉ lệ + độ phân giải + fps + bitrate | P1 | S |
| Cover/thumbnail | ❌ | Chọn khung làm ảnh bìa | P3 | S |
| Template dự án (thay clip vào ô) | ❌ | Lưu/dùng lại bố cục | P3 | XL |
| Preview mượt (proxy) | 🟡 ExoPlayer + `graphicsLayer` (xấp xỉ) | Preview bằng cùng compositor GL | **P0** | XL |

---

## 3. Nền móng kỹ thuật cần dựng trước (Giai đoạn 0)

> Đây là phần quan trọng nhất và là lý do bản cũ "sơ sài". Hiện tại mô hình dữ liệu chỉ có **1 track video + danh sách overlay phẳng**. Mọi tính năng CapCut đều giả định *lớp + thuộc tính theo thời gian + chuỗi hiệu ứng*.

### 3.1 Mô hình dữ liệu (`:core:model` – `EditModels.kt`)
Giữ nguyên các lớp hiện có; **thêm** (mọi field có default để đọc project cũ):

```text
Track            { id, kind: VIDEO|OVERLAY|TEXT|STICKER|AUDIO|EFFECT|SUBTITLE,
                   index, hidden, locked, muted }
Layer            // clip/overlay thống nhất
                 { id, trackId, startMs, durationMs,           // vị trí trên timeline
                   source: MediaRef|Text|Sticker|Effect,
                   transform: AnimatedTransform,
                   opacity: Animated<Float>,
                   blend: BlendMode, mask: Mask?, chroma: ChromaKey?,
                   effects: List<EffectInstance>,               // chuỗi hiệu ứng
                   adjustments: ColorAdjustments?, lut: LutRef?,
                   animIn/animOut/animLoop: AnimPreset?,
                   anchor: Anchor? }                            // linkage
Animated<T>      { keyframes: List<Keyframe<T>>, base: T }      // rỗng = hằng số
Keyframe<T>      { tMs (tương đối layer), value: T, easing: Easing }
Easing           { LINEAR, EASE_IN, EASE_OUT, EASE_IN_OUT, HOLD, BEZIER(cp1, cp2) }
SpeedCurve       { points: List<(tNorm, speed)>, smooth: Boolean }  // trên VideoClip
EffectInstance   { effectId, params: Map<String, Animated<Float>> }
Marker           { id, tMs, label }
```
- `VideoClip` hiện có (speed, volume, fade, crop, filter, transitionIn…) **được di cư dần** thành `Layer` loại video; giai đoạn đầu giữ song song, có `ProjectMigration` chuyển đổi một chiều + `schemaVersion`.
- Test: `EditModelsSerializationTest` mở rộng (project cũ → mới, round-trip).

### 3.2 Engine keyframe thuần Kotlin (`:core:common`)
- `AnimationEval.kt`: nội suy `Animated<T>` tại thời điểm `t` (Float, Vec2, Color…) với easing; **không** phụ thuộc Android, test JVM dễ.
- `TimelineMapper` hiện ánh xạ `sourceToTimeline`/`timelineToSource` bằng tốc độ hằng. Với **speed curve** phải tích phân: `timelineT = ∫ 1/speed(s) ds`. Cần hàm hai chiều + bảng tra (LUT mẫu hóa) để tránh sai số, và **bất biến**: `timelineToSource(sourceToTimeline(x)) ≈ x` (± 1 ms). **Đây là chỗ rủi ro nhất** vì `RemapSegments.kt` dùng nó để giữ `DubSegment` đồng bộ (ngưỡng hiện tại: merge ≤ 2 ms, vô hiệu TTS khi đổi > 5 ms).
- `EditOps`: thêm `addKeyframe/moveKeyframe/deleteKeyframe/setEasing`, `setBlend`, `setMask`, `setEffect*`, `setTrackFlags`, `addMarker`, `setSpeedCurve`… (mọi thao tác immutable, đi qua `EditUndoStack`).

### 3.3 `EditPlan` và IPC
- `EditContracts.kt` (`@Serializable`): thêm `EditPlanLayer`, `EditPlanKeyframe`, `EditPlanMask`, `EditPlanEffect`, `EditPlanSpeedCurve`. Phiên bản hóa (`planVersion`), engine native trả `UNSUPPORTED` rõ ràng với plan version lạ.
- `EditPlanBuilder` chuyển model → plan; **tính trước (bake)** keyframe thành mẫu thưa theo thời gian để phía C++ chỉ nội suy tuyến tính/ease (tránh duplicate logic easing phức tạp ở hai nơi; hoặc dùng chung bảng easing định nghĩa một chỗ, kiểm bằng test song song Kotlin ↔ C++ host test).
- IPC `MSG_EDIT_*` (9–12) giữ nguyên; payload to hơn → kiểm tra giới hạn Binder (1 MB) → truyền plan qua **file JSON trong cache** thay vì Parcel khi > 200 KB.

### 3.4 Compositor GL nhiều lớp (`libnexo_edit.so`)
Hiện `frame_compositor.cpp` (≈550 dòng) vẽ clip chính (+ overlay bitmap alpha). Cần:
1. **Render theo lớp từ dưới lên**, mỗi lớp vào **FBO** riêng (ping-pong) để áp được chuỗi effect, mask, blend, chroma.
2. **Effect pass**: mỗi effect là một fragment shader nhỏ với `uniform` tham số; chuỗi effect = nhiều pass. Blur cần 2 pass tách (ngang/dọc).
3. **Blend** bằng shader đọc FBO nền + FBO lớp (không dùng `glBlendFunc` cho Overlay/Soft light).
4. **Mask** = texture alpha (sinh từ shape + feather, hoặc bitmap vẽ tay) nhân vào alpha lớp.
5. **LUT 3D** = texture 3D (hoặc 2D strip) thay cho `applyPreset(...)` cứng.
6. **Giới hạn decoder phần cứng**: nhiều lớp video cùng lúc → nhiều `AMediaCodec`. Máy thường chỉ 2–4 luồng. Chiến lược: số lớp video đồng thời tối đa theo `MediaCodecList` (`getMaxSupportedInstances`), vượt thì **tiền render lớp phụ ra file trung gian** (pre-comp) hoặc hạ độ phân giải lớp phụ.
7. Test: tận dụng `test/host_tests.cpp` cho phần **toán** (nội suy, speed curve, mapping); phần GL kiểm bằng ảnh tham chiếu trên CI máy thật (không chạy được trong container).

### 3.5 Preview cùng compositor (quan trọng cho "giống CapCut")
- Hiện preview = ExoPlayer + `graphicsLayer` Compose (xấp xỉ tint/xoay/lật). Với keyframe/mask/blend/effect nhiều lớp thì Compose **không khớp** bản xuất.
- Đề xuất: dùng `preview_compositor_jni` (đã có trong cây `src/render/`) để **cùng một compositor** render ra `SurfaceView`/`TextureView` ở độ phân giải thấp (proxy 540p) cho preview; Compose chỉ vẽ **khung chọn + tay cầm** (transform handles). Lợi ích: *what you see is what you export*.
- Giai đoạn chuyển tiếp: giữ đường ExoPlayer cho chế độ Lồng tiếng (DUB), GL preview chỉ bật ở Edit Mode.

### 3.6 Tương thích ngược & an toàn
- `schemaVersion` trong `project.json`; project cũ mở vẫn đúng (test fixture).
- `RoutingVideoEditGateway`: tính năng mà fallback Media3 **không** hỗ trợ (blend, mask, nhiều lớp…) → báo `UNSUPPORTED` + thông báo cho người dùng, **không** render sai âm thầm.
- `needsReexportBanner` / `editRevision` vẫn là cơ chế báo "cần xuất lại".

**Ước lượng Giai đoạn 0:** XL (≈ 3–4 tuần công việc có test), nhưng không thấy ngay trên giao diện; nên chia 0a (model + keyframe engine + test) → 0b (compositor nhiều lớp + effect pass) → 0c (preview GL).

---

## 4. Lộ trình theo giai đoạn

> Thứ tự đề xuất, có giải thích. Mỗi giai đoạn: **phạm vi → thiết kế → file chạm → tiêu chí hoàn thành → rủi ro**.

### Giai đoạn 0 — Nền móng (xem mục 3)
Không có thay đổi hiển thị lớn ngoài việc **preview chính xác hơn**; mở khóa mọi giai đoạn sau.

---

### Giai đoạn 1 — Timeline kiểu CapCut + Chữ/Sticker cao cấp
*Lý do làm sớm:* hiệu quả thị giác rất cao, ít đụng shader.

**1A. Timeline thông minh**
- **Track động**: thêm/xóa track overlay/chữ; đầu track có nút **Ẩn / Khóa / Tắt tiếng**.
- **Main track magnet** bật/tắt (mặc định bật): xóa/cắt clip chính → lớp phụ "dính" tự co theo (dựa `anchor`); tắt → nổi tự do.
- **Linkage**: chữ/sticker gắn vào clip; di chuyển clip → chữ đi theo.
- **Marker** (nút `◆` hoặc nhấn giữ playhead) + snap marker.
- **Pinch-zoom timeline**, nút "vừa màn hình".
- **Split all**, **Replace clip**, **Multi-select** kéo-chọn.
- File: `MultiTrackTimeline.kt` (988 dòng — nên tách `TrackHeader`, `MarkerLane`, `TimelineGestures`), `VideoClipLane.kt`, `E3OverlayLanes.kt`, `EditOps.kt`, `DubbingStudioViewModel.kt` (2167 dòng, **nên tách `EditReducer` ra** để dễ test).

**1B. Chữ**
- **Font**: bundle 8–12 font hỗ trợ tiếng Việt đầy đủ dấu (kiểm tra giấy phép OFL; subset để giảm APK), chọn font bằng danh sách xem trước.
- **Style**: màu (HSV picker), viền (màu + độ dày), bóng (màu/offset/mờ), nền bo góc, **gradient chữ**, căn lề, giãn chữ/dòng, in nghiêng/đậm, độ mờ.
- **Animation**: Vào (Fade, Slide 4 hướng, Zoom, Pop/Bounce, Typewriter, Blur-in), Ra (đối xứng), Lặp (Pulse, Shake, Float); chỉnh thời lượng.
- **Text template**: 12–20 mẫu 1 chạm (kiểu tiêu đề, caption, lower-third, trích dẫn).
- **Rasterizer**: `OverlayBitmapRasterizer` mở rộng (Paint STROKE + shadow + `StaticLayout` căn lề). Với animation theo từng ký tự (typewriter/word) → sinh **chuỗi bitmap** hoặc vẽ glyph atlas trong GL (khuyên atlas để tiết kiệm RAM).
- **Sticker/ảnh**: Photo Picker (zero-permission như `AddClipPicker`), bộ emoji/sticker bundle nhỏ, import PNG/WebP/GIF (GIF → khung).

**1C. Phụ đề (cầu nối với lồng tiếng)**
- Style phụ đề dùng chung hệ style chữ; preset phụ đề (TikTok style: chữ to, viền đậm, nền mờ).
- **Từng từ một / karaoke**: cần timestamp theo từ. Kiểm tra `SenseVoice` + `NativeVadAsrEngine` có trả thời gian từ/ký tự không; nếu không → ước lượng đều theo ký tự/âm tiết trong khoảng `DubSegment`, **hoặc** dùng thời gian thực tế của audio TTS theo từ (VieNeu có chunk) cho phụ đề tiếng Việt đã lồng. Ghi rõ đây là phần **chưa chắc khả thi chính xác** cho tới khi xác minh.

**Tiêu chí hoàn thành 1:** preview = bản xuất cho chữ có viền/bóng/font/animation; kéo/xoay/phóng bằng 2 ngón; magnet + linkage hoạt động và hoàn tác được; project cũ mở bình thường.
**Rủi ro:** lệch Compose ↔ Android Canvas ↔ GL khi vẽ chữ → dùng đúng một đường rasterize cho preview và xuất.

---

### Giai đoạn 2 — Keyframe + Overlay/PiP + Mask + Blend + Chroma
*Đây là "linh hồn" của CapCut.*

**2A. Keyframe**
- Nút **◆** trên thanh công cụ: bật keyframe cho thuộc tính đang chọn tại playhead; chạm lại để xóa.
- Thuộc tính: vị trí (x,y), scale (có thể tách X/Y), xoay, opacity, **âm lượng**, tham số effect, tham số mask (vị trí/feather), tham số màu.
- Hiển thị keyframe như **kim cương trên clip** trong timeline; kéo đổi thời điểm; chạm để chọn easing (Linear / Ease in/out / Hold / Bezier đơn giản).
- Tự động tạo keyframe khi đổi giá trị lần 2 ở thời điểm khác (hành vi giống CapCut).

**2B. Overlay/PiP**
- Nút **Lớp phủ (Overlay)** → thêm video/ảnh từ Photo Picker vào track overlay; kéo/phóng/xoay trong preview; kéo mép để đổi thời lượng; mỗi overlay có **volume**, **speed**, **opacity**, **blend**, **mask**, **chroma**.
- Giới hạn số lớp video đồng thời theo thiết bị (xem 3.4.6) + thông báo.

**2C. Mask** (cùng một thành phần cho clip & overlay)
- Hình: Ngang/Linear, Mirror, Tròn, Chữ nhật (có bo góc), Tim, Sao, Split, Filmstrip, **Vẽ tay** (đường cong Bezier tối thiểu); **Feather**, **Invert**, vị trí/xoay/kích thước, **keyframe được**.

**2D. Blend**
- Normal, Screen, Multiply, Overlay, Add, Soft light, Darken, Lighten (+ độ mờ).

**2E. Chroma key**
- Ống hút chọn màu từ preview; **Strength**, **Shadow**, **Edge/Spill**; mặc định xanh lá.

**Tiêu chí hoàn thành 2:** hoàn tất 1 cảnh PiP có mask tròn + viền feather + keyframe vị trí/scale, xuất ra **trùng preview** (sai số vị trí < 1 khung); chroma key sạch viền trên clip mẫu; không crash khi vượt giới hạn decoder (fallback có thông báo).
**Rủi ro lớn:** số decoder phần cứng; RAM FBO ở 1080p nhiều lớp (mỗi FBO RGBA8 1080p ≈ 8 MB, ổn; nhưng hơn 6–8 lớp cần pre-comp).

---

### Giai đoạn 3 — Điều khiển thời gian
- **Speed thường**: mở rộng khoảng (đề xuất 0.1x–10x; cao hơn cần cân nhắc giữ âm thanh).
- **Speed curve**: giao diện đường cong có 3–8 điểm kéo được + preset **Montage, Hero, Bullet, Jump Cut, Flash In, Flash Out** + Custom; âm thanh theo đường cong bằng WSOLA tốc độ biến thiên (hoặc tắt tiếng ở đoạn > 4x/< 0.25x).
- **Reverse**: giải mã theo GOP (từ keyframe), đảo thứ tự khung; **giới hạn độ dài clip** (ví dụ ≤ 30–60 s hoặc theo RAM) và nói rõ cho người dùng; âm thanh đảo hoặc tắt.
- **Smooth slow-mo**: bắt đầu bằng **blend khung** (cross-fade hai khung kề) → nâng cấp optical flow nếu cần (nặng).
- **Ảnh hưởng đến lồng tiếng**: speed curve làm `DubSegment` nằm trong vùng đổi tốc phải **co giãn theo** hoặc đánh dấu `needsReview`. Phải có bộ test `TimelineMapper` + `RemapSegments` cho đường cong.

**Tiêu chí hoàn thành 3:** ánh xạ nguồn↔timeline sai số ≤ 1 ms; phụ đề & lồng tiếng sau clip không lệch (test tự động); preset chạy đúng trên xuất.
**Rủi ro:** cao nhất của toàn dự án (xem 3.2).

---

### Giai đoạn 4 — Màu sắc chuyên sâu
- **Panel Adjust** (như CapCut): Basic (Exposure, Brightness, Contrast, Saturation, Vibrance, Highlights, Shadows, Whites, Blacks, Temperature, Tint, Fade, Sharpen, Vignette, Grain) → **HSL** (8 dải) → **Curves** (RGB + Luma) → **Color wheels** (lift/gamma/gain).
- **Filter** có thanh **cường độ**; gói 20–30 filter dựng sẵn (sinh từ LUT nhỏ).
- **LUT import** `.cube`/`.3dl` qua SAF; kiểm tra kích thước (17/33/65) và cường độ.
- **Áp dụng**: cho clip, overlay, hoặc **lớp điều chỉnh** (adjustment layer) phủ nhiều clip.
- Tất cả tham số **keyframe được** (Giai đoạn 2).
- Shader: gộp các bước vào một pass fragment shader hợp lý (thứ tự: exposure → WB → tone (H/S/W/B) → curves → HSL → wheels → LUT → vignette/grain).

**Tiêu chí:** so sánh ảnh tham chiếu (CPU) với GL: ΔE trung bình thấp trên bộ ảnh test.
**Rủi ro:** thấp–trung bình; chủ yếu UI nhiều.

---

### Giai đoạn 5 — Hiệu ứng & chuyển cảnh
- **Track Effects**: lane riêng, kéo thả hiệu ứng theo thời gian, chỉnh tham số, **áp cho 1 clip hoặc toàn timeline**.
- **Thư viện effect ban đầu (≈ 20):** Blur (Gaussian/Radial/Directional), Zoom pulse, Shake, Glitch (RGB split, scanline), VHS, Pixelate/Mosaic, Mirror/Kaleidoscope, Vignette, Film grain, Flash, Light leak (texture), Neon glow, Sharpen, Duotone.
- **Chuyển cảnh (≈ 24, phân nhóm):** Basic (Fade, Dip to black/white), Slide (4 hướng), Wipe (4 hướng + tròn), Zoom In/Out, Spin, Blur dissolve, Glitch, Split, Mask-reveal (hình tim/tròn), Light flash, Whip pan.
- **"Áp dụng cho tất cả"**; chỉnh thời lượng & hướng.
- **Preview** hiệu ứng thời gian thực bằng GL preview (Giai đoạn 0c).

**Rủi ro:** hiệu ứng kiểu "light leak/overlay" cần **tài nguyên video** → bundle nhỏ hoặc tải gói (kích thước/giấy phép) — nên làm bằng shader thủ tục trước.

---

### Giai đoạn 6 — Âm thanh
- **Voiceover**: ghi trực tiếp (xin `RECORD_AUDIO` khi cần, ghi khi app ở foreground), đặt vào track audio tại playhead.
- **Extract audio**: tách audio của clip thành track riêng (khớp với linkage).
- **SFX**: gói hiệu ứng âm thanh nhỏ (bundle) + import file; kéo thả vào timeline.
- **Envelope âm lượng** (keyframe audio) + **auto-duck** theo thoại (đã có `AUTO_DUCK` — mở rộng thành tham số hiển thị).
- **Noise reduction / Enhance voice**: thử tái dùng pipeline ONNX denoiser (`OnnxDenoiserRunner` của VieNeu) hoặc nhúng RNNoise; kiểm tra giấy phép/chất lượng tiếng Việt.
- **Loudness normalize** theo LUFS khi xuất.
- **Beat detection**: phát hiện onset/tempo → tạo **marker** snap được.
- **Voice changer** (pitch/formant) mức cơ bản.
- **Vocal isolation** (đã có Spleeter) trở thành nút "Tách giọng" trên clip/nhạc.
- Đồng bộ với `MSG_EDIT_RENDER_AUDIO`/`MSG_EDIT_MIX_DUB`: mix nhiều track + envelope.

---

### Giai đoạn 7 — Công cụ thông minh (tùy chọn, nặng, làm sau cùng)
Thứ tự đề xuất theo giá trị/công sức:
1. **Auto reframe** (đổi tỉ lệ giữ chủ thể): nhận diện chủ thể/khuôn mặt bằng model nhẹ + làm mượt đường đi → **tự sinh keyframe** vị trí/scale (tái dùng Giai đoạn 2). Đặc biệt hữu ích cho nội dung ngang → dọc.
2. **Remove background** (người): model phân đoạn nhẹ ONNX (kiểu MODNet/RVM — cần chọn model có giấy phép phù hợp); dùng làm mask động.
3. **Motion tracking** (chữ bám đối tượng): theo vết vùng → keyframe.
4. **Stabilize**: ước lượng chuyển động toàn cục + warp (ít ưu tiên).
5. **Denoise/Enhance/Upscale**: nặng, tùy máy.

> Mỗi mục thêm model ONNX → phải đi qua **Models Hub** hiện có (`ModelCatalogDefaults`, tải/xác minh/giải nén) và ghi rõ dung lượng.

---

### Giai đoạn 8 — Xuất bản & quy trình
- **Preset xuất 1 chạm**: TikTok/Reels/Shorts (9:16, 1080×1920, 30 fps, H.264 ~8–16 Mbps), YouTube 1080p (16:9, 30/60 fps), YouTube 4K (nếu thiết bị hỗ trợ), vuông 1:1.
- Mở rộng `VideoExportConfig`: `maxHeight` thêm 1440/2160, `videoBitrateKbps` có UI, loudness target.
- **Cover/thumbnail** chọn khung.
- **Proxy/cache preview** để mượt khi nhiều lớp.
- **Auto-save + khôi phục sự cố** (đã có checkpoint cho pipeline — mở rộng cho edit).
- **Template dự án** (lưu bố cục + thay clip vào ô) — để cuối.

---

## 5. Điểm khác biệt chiến lược của NexoTransV (nên đẩy mạnh, đừng chỉ bắt chước)

| Lợi thế | Cách tích hợp vào công cụ dựng |
|---|---|
| Lồng tiếng AI offline (VieNeu/Piper), nhân bản giọng | Track "Lồng tiếng" là *công dân hạng nhất* trên timeline; kéo-chỉnh thời lượng đoạn thoại tự tính lại TTS; keyframe âm lượng theo từng đoạn |
| ASR + dịch + `DubSegment` | Phụ đề tự động **luôn đồng bộ** khi cắt/đổi tốc độ; kiểu phụ đề động áp 1 chạm cho cả bài |
| Spleeter 2-stems | Nút "Tách giọng/nhạc nền" ngay trên clip; hạ nhạc nền còn giọng gốc/giọng lồng |
| Từ điển phát âm, glossary | Highlight từ khóa trong phụ đề từ glossary |
| Offline, riêng tư | Không phụ thuộc đám mây — giữ làm điểm bán; AI nặng đều là model tải về |

**Nguyên tắc:** mọi thao tác dựng **phải đi qua `RemapSegments`** để lồng tiếng/phụ đề không lệch; có test cho từng phép mới (speed curve, reverse, ripple, replace clip).

---

## 6. Vấn đề liên ngành

### 6.1 Hiệu năng & bộ nhớ
- Preview proxy 540p, cache khung/thumbnail (đã có `thumb_strip`), hủy tác vụ khi người dùng kéo (debounce).
- Tiền render lớp phụ (pre-comp) khi vượt giới hạn decoder.
- Giới hạn độ dài/độ phân giải cho Reverse, Smooth slow-mo, AI.

### 6.2 Tương thích thiết bị
- Native-first yêu cầu `SDK >= 26`, non-HDR (theo `RoutingVideoEditGateway`); Media3 fallback chỉ hỗ trợ tập con → ma trận "tính năng × engine" + thông báo rõ.
- HEVC gated phần cứng (đã có `HevcEncoderSupport`).
- HDR nguồn: hiện đi đường fallback — ghi rõ giới hạn.

### 6.3 Giấy phép & dung lượng
- Font (OFL/Apache), sticker, SFX, LUT, model AI: kiểm giấy phép *trước* khi bundle; ưu tiên gói tải tùy chọn qua Models Hub.
- Theo dõi kích thước APK; subset font tiếng Việt.

### 6.4 Kiểm thử
- JVM: model/keyframe/easing/speed-curve mapping/remap segments (rẻ và đáng giá nhất).
- Robolectric: UI Edit Mode (đã có nhiều test mẫu: `ClipToolEditRobolectricTest`, `E3OverlayEffectsRobolectricTest`, `StudioUiEditModeRobolectricTest`).
- Host C++: toán nội suy/mapping (`host_tests.cpp`).
- **Cần bạn chạy CI/NDK + máy thật** để xác nhận GL/codec (môi trường làm việc này không build APK, theo `CODEBASE_MAP` mục 9).

### 6.5 Tái cấu trúc cần làm song song
- `DubbingStudioViewModel.kt` (2167 dòng) và `DubbingStudioScreen.kt` (1300), `MultiTrackTimeline.kt` (988): **tách theo tính năng** (Edit reducer riêng, timeline gestures riêng) trước khi thêm nhiều tính năng, kẻo khó bảo trì.
- Tránh để file asset trùng trong `public/assets/aistudio/*` ảnh hưởng tìm kiếm (đây là bản sao từ AI Studio; xác nhận có dùng không).

### 6.6 Ràng buộc từ `CODEBASE_MAP`
- Không đổi `signingConfigs`; không dùng lại `com.example`.
- Robolectric `@Config(sdk=[36])` + `isIncludeAndroidResources = true`.
- Không thêm SHA-256 cho gói VieNeu.
- Cập nhật `docs/CODEBASE_MAP.md`, `update.md`, `version.json` (beta mới) sau **mỗi giai đoạn**.

---

## 7. Mốc phát hành đề xuất (beta)

| Beta | Nội dung | Ghi chú |
|---|---|---|
| beta.12–13 | **GĐ 0a + 0b** (model, keyframe engine, compositor nhiều lớp, effect pass) | Chưa đổi UI nhiều; test dày |
| beta.14 | GĐ 0c (preview GL) + GĐ 1A (timeline thông minh) | Cảm nhận "mượt/chính xác" |
| beta.15 | GĐ 1B/1C (chữ, sticker, phụ đề động) | Thay đổi thấy rõ nhất |
| beta.16 | GĐ 2 (keyframe, overlay/PiP, mask, blend, chroma) | Đạt "giống CapCut" cốt lõi |
| beta.17 | GĐ 3 (speed curve, reverse, slow-mo) | Rủi ro đồng bộ cao |
| beta.18 | GĐ 4 + 5 (màu sắc, effect, transition) | — |
| beta.19 | GĐ 6 (âm thanh) | — |
| beta.20+ | GĐ 7, 8 (smart tools, xuất bản, template) | Tùy ưu tiên |

---

## 8. Backlog "thắng nhanh" (làm được ngay, ít rủi ro, thấy khác biệt)

1. Thanh **cường độ** cho filter + thêm 10 filter (S).
2. **Preset xuất nền tảng** 1 chạm (S).
3. **Marker** + snap marker (S–M).
4. **Opacity** overlay có UI (S).
5. **Hide/Lock/Mute track** (M).
6. **Style chữ**: viền + bóng + chọn font (M).
7. Mở rộng **speed 0.1x–10x** (S, kiểm tra WSOLA ở biên).
8. **Replace clip** giữ hiệu ứng (S).
9. Nút **Tách giọng** trên clip (S, tái dùng Spleeter).
10. **Pinch-zoom timeline** nếu chưa có (S–M).

---

## 9. Câu hỏi cần bạn quyết định

1. Chấp nhận làm **Giai đoạn 0 (nền móng, ≈ 3–4 tuần, ít thấy ngay)** trước hay muốn "thắng nhanh" (mục 8) trước để có cái xem sớm rồi mới làm nền móng?
2. **Mục tiêu thiết bị tối thiểu:** minSdk hiện là 24 nhưng engine native cần SDK ≥ 26. Có chấp nhận tính năng nâng cao (nhiều lớp, mask, blend) **chỉ chạy trên SDK ≥ 26** và máy đủ mạnh?
3. **Dung lượng APK/ gói tải:** có cho phép bundle font/sticker/SFX/LUT (≈ vài chục MB) hay muốn tải tùy chọn qua Models Hub?
4. **AI nặng** (remove BG, auto reframe, upscale): có muốn đưa vào lộ trình hay giữ ngoài phạm vi đến khi lõi dựng ổn định?
5. **Phụ đề từng từ:** bạn có muốn mình xác minh trước SenseVoice/pipeline hiện tại có cho timestamp theo từ không (quyết định độ khả thi của karaoke)?
6. Có thể chạy **CI/NDK + thử trên máy thật** sau mỗi giai đoạn để kiểm GL/codec không?

---

## Phụ lục A — Bảng thuật ngữ nhanh

- **Keyframe:** điểm giá trị tại một thời điểm; engine nội suy giữa các điểm.
- **Easing:** cách nội suy (đều, chậm dần, nhanh dần…).
- **PiP/Overlay:** video/ảnh nhỏ chồng lên video chính.
- **Mask:** vùng hiển thị của một lớp (có feather = viền mờ).
- **Blend mode:** cách trộn màu lớp trên với lớp dưới.
- **Chroma key:** xóa một màu nền (thường xanh lá).
- **Speed curve / speed ramp:** tốc độ thay đổi trong một clip theo đường cong.
- **Optical flow:** nội suy khung dựa trên chuyển động điểm ảnh.
- **LUT:** bảng tra màu 3D để áp "look".
- **Compound clip:** gộp nhiều clip thành một khối.
- **Linkage / Main track magnet:** cơ chế lớp phụ đi theo clip chính.

## Phụ lục B — Nguồn tra cứu (tài liệu & bài viết, tra cứu 20/12/2026)

> Đa số là trang hướng dẫn của CapCut hoặc bài bên thứ ba; tên menu có thể đã đổi. Nên đối chiếu thêm bằng cách dùng thử CapCut bản hiện hành.

- B1–B6 Keyframe: capcut.com/resource/can-you-animate-in-capcut · /how-to-use-ease-out-in-capcut-keyframes · /features/how-to-add-keyframes-in-capcut-capcut-workflow · /tools/keyframe-animation · /resource/how-to-add-keyframes-in-capcut · lilachbullock.com/how-to-use-keyframes-in-capcut
- B7–B8 Animation preset: technobezz.com/how-to-add-animations-in-capcut · capcut.com/resource/how-to-make-animation-videos
- B9–B10, B17 Overlay/PiP/blend: capcut.com/resource/how-to-add-an-overlay-to-a-video · capcut.com/create/blend-modes-creative-video-photo-effects · photography.tutsplus.com (PiP) · itechguides.com (overlay trong suốt)
- B18–B19 Mask: filmora.wondershare.com/video-editing/capcut-mask.html · capcut.com/tools/mask-video-online
- B20–B22 Chroma key/Remove BG: capcut.com/help/chroma-key-feature · capcut.com/resource/how-to-use-green-screen-on-capcut · capcut.com/resource/how-to-remove-background-in-capcut
- B23–B27 Tốc độ: capcut.com/tools/speed-ramp · filmora.wondershare.com/video-editing/capcut-speed-ramp.html · capcut.com/resource/how-to-use-capcut · capcut.com/resource/social-media-viral-video · flexclip.com (velocity edit)
- B28–B34 Chữ/phụ đề/TTS: ads.tiktok.com/help/article/about-capcut · tiktok.fandom.com/wiki/CapCut · capcut.com/desktop/captions-for-video · capcut.com/resource/ai-caption-generator-for-video · apps.apple.com (CapCut) · weandthecolor.com (5 tính năng cốt lõi, ghi nhận auto captions ~30 ngôn ngữ)
- B35–B39 Màu: capcut.com/resource/capcut-color-grading · capcut.com/tools/color-grading · capcut.com/resource/luts-for-color-grading (nhập `.cube`/`.3dl`) · filmora.wondershare.com (color grade in CapCut)
- B40–B44 Hiệu ứng/chuyển cảnh: capcut.com/resource/ai-effect · capcutguide.com/capcut-effects · capcut.com/tools/free-video-transitions · capcut.com/resource/epic-transitions-template-tutorial
- B45–B50 Âm thanh: capcut.com/tools/online-audio-editor · capcut.com/tools/audio · capcut.com/resource/extract-audio-from-video-online · capcut.com/tools/voice-enhancer · capcut.com/tools/audio-mixing
- B51–B57 Smart tools: apps.apple.com/…/story/id1745127492 (5 tính năng thông minh) · capcut.com/resource/capcut-ai · capcut.com/resource/ai-video-stabilizer · capcut.com/resource/ai-enhance-video-guidance · capcut.com/tools/video
- B58–B60 Xuất bản: capcut.com/help/export-videos-in-capcut · capcut.com/help/no-2k-or-4k-option-for-export · cursa.app (preset nền tảng)
- B11–B16 Timeline: capcut.com/resource/capcut-desktop-tutorial · filmora.wondershare.com/advanced-video-editing/capcut-timeline.html · oboe.com (main track magnet) · recapio.com (timeline) · litcommerce.com (cheat sheet)
- B61 Template: capcut.com/help/using-remake-on-capcut
- Tin cập nhật 2026 (AI, EditPilot, credits — ngoài phạm vi): capcut.com/newsroom/capcut-world-la · pixflow.net/blog/capcut-2026-update
