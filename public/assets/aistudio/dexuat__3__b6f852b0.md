# Đề xuất nâng cấp VieNeu-TTS v3 Turbo cho Motorola Edge 2021 (Snapdragon 778G)

> Tài liệu tổng hợp phân tích kỹ thuật trên mã nguồn `NexoTransV` (`core/speech`, `feature/models`, `CMakeLists.txt`, CI workflow) và lộ trình tối ưu **VieNeu-TTS v3 Turbo (48 kHz)** để khai thác tối đa phần cứng **Motorola Edge 2021 (Snapdragon 778G / SM7325)**.

---

## 1. Hồ sơ phần cứng mục tiêu & kiến trúc model

### Motorola Edge 2021 — Snapdragon 778G (SM7325, 6nm)
| Thành phần | Thông số chính | Ý nghĩa với TTS on-device |
| --- | --- | --- |
| **CPU (Kryo 670)** | `1× Cortex-A78 Prime @ 2.4 GHz` + `3× Cortex-A78 Gold @ 2.2 GHz` + `4× Cortex-A55 @ 1.8 GHz` | Chỉ có **4 nhân mạnh (big)**. Hỗ trợ **ARMv8.2-A + `dotprod` + `fp16`** (không có `i8mm` / `BF16`). |
| **GPU** | **Adreno 642L** (Vulkan 1.1+, OpenCL, FP16) | Phù hợp cho workload song song/fixed-shape (như codec decoder hoặc prefill). |
| **NPU / DSP** | **Hexagon 770 (HTP v68)** | Hỗ trợ suy luận lượng tử hóa (`INT8` / `A16W8`) qua **Qualcomm QNN EP**. |
| **RAM** | **6 GB / 8 GB** | Băng thông DRAM là nút thắt chính khi decode autoregressive từng frame với trọng số FP32. |

### Kiến trúc hiện tại của VieNeu-TTS v3 Turbo trong NexoTransV
- **Backbone + Acoustic Head:** 12 layer transformer (`hidden_size = 768`, `num_kv_heads = 4`, `head_dim = 64`), `n_vq = 16`, `audio_vocab = 1024`, `text_vocab = 419`.
- **Các phiên ONNX đang nạp:** `vieneu_prefill.onnx`, `vieneu_decode_step.onnx`, `vieneu_acoustic_cached.onnx` (+ `vieneu_backbone_shared.data`), `moss_audio_tokenizer_decode_step.onnx` (+ `moss_audio_tokenizer_decode_shared.data`).
- **Tài nguyên embedding rời (`vieneu_v3_heads.npz`):** `text_emb` (`419 × 768` FP32 ≈ **1.28 MB**), `audio_emb` (`16 × 1024 × 768` FP32 ≈ **50.3 MB**).
- **Chạy hiện tại:** Kotlin + `onnxruntime-android:1.22.0` (CPU + XNNPACK), `preferNnapi = false`, toàn bộ model tải về ở định dạng **FP32**.

---

## 2. Tóm tắt các điểm nghẽn hiện tại

| Mức | Vấn đề | Tệp / vị trí mã nguồn | Tác động trên SD778G |
| --- | --- | --- | --- |
| **P0** | Xung đột thread (tới 8 thread spin-wait trên 4 nhân A78) | `VieNeuTurboOnnxEngine.kt` (dòng 89–95, 199–202, 369–415) | Tranh chấp CPU, tràn xuống A55, stall barrier, nóng máy nhanh |
| **P0** | Copy toàn bộ KV cache qua JNI & cấp phát `OnnxTensor`/`FloatArray` mỗi frame | `VieNeuTurboOnnxEngine.kt` (695–741, 829–879, 918–926); `MossCodecRunner.kt` (263–290) | ~17 MB copy hai chiều/frame ở `seqLen=350` (>2 GB/câu dài), GC giật |
| **P0** | `ThermalExecutionMonitor` không có hiệu lực sau câu đầu; `nativePinBigCores(4)` chỉ pin thread gọi | `VieNeuTurboSynthesizer.kt` (151–161); `VieNeuTurboOnnxEngine.kt` (328–330); `native_dsp_simd.cpp` (175–211) | Không hạ tải thực tế khi ấm/nóng; worker ORT vẫn có thể trôi sang A55 |
| **P0** | Boxing & cấp phát heap liên tục trong `RepetitionHistory` và `sampleLogits` | `VieNeuTurboUtils.kt` (15–53, 297–412) | Hàng nghìn allocation mỗi câu (16 channel/frame) |
| **P1** | Catalog chỉ tải model **FP32** dù đã có resolver hỗ trợ `.ort`/`.int8.onnx`/`.fp16.onnx` | `ModelCatalogDefaults.kt` (312–348); `VieNeuModelFiles.kt` (13–27) | Tốn gấp ~2–4× băng thông RAM trong pha decode vốn bị memory-bound |
| **P1** | Quét `audioEmb` (~50.3 MB FP32) qua 16 lần gọi JNI/frame | `VieNeuTurboOnnxEngine.kt` (895–903); `VieNeuFastMath.kt` (40–58); `native_dsp_simd.cpp` (90–129) | Vượt cache L3 của SD778G, chi phí JNI + DRAM lớn |
| **P1** | `NEXO_ARM64_DOTPROD` đang `OFF`, NEON chỉ có FP32 ARMv8.0 | `CMakeLists.txt` (14, 226–228); `core/speech/build.gradle.kts` (19); `_reusable-android-build.yml` (114–117); `native_dsp_simd.cpp` (22–67) | Chưa tận dụng tập lệnh `dotprod` + `fp16` của Cortex-A78 |
| **P2** | Chưa phân tải QNN HTP v68 / Adreno 642L; lệch phiên bản ORT (`1.22.0` vs `1.17.1`) | `VieNeuOrtSessionConfig.kt` (19–55); `gradle/libs.versions.toml` (47); `CMakeLists.txt` (17) | Bỏ trống NPU Hexagon 770 & GPU Adreno 642L |
| **P3** | Hậu kỳ DSP chạy nhiều pass tách rời bằng Kotlin `Double` | `VieNeuTurboOnnxEngine.kt` (462–467); `VieNeuTurboSynthesizer.kt` (98–107); `VieNeuAudioDsp.kt` (190–250) | Tốn CPU và bộ nhớ không cần thiết cho `timeStretch` + `pitchShift` + `polish` |

---

## 3. Chi tiết đề xuất nâng cấp theo mức ưu tiên

### P0 — Tối ưu runtime, luồng và bộ nhớ (ưu tiên làm trước, không đổi model)

#### 3.1. Tách `SessionOptions` cho AR backbone và MOSS decoder
- **Hiện trạng:** `sessPre`, `sessDec`, `sessAc` và `moss` dùng chung 1 `OrtSession.SessionOptions` với `numThreads = 4`, `allowSpinning = true`. Khi pipeline producer–consumer chạy song song, AR backbone (4T spin) và MOSS `decode_step` (4T spin) cùng chiếm **4 nhân A78**.
- **Đề xuất:**
  - Tách 2 cấu hình `SessionOptions`:
    - **AR Backbone (`sessPre`, `sessDec`, `sessAc`):** `3` thread khi chạy song song với MOSS (hoặc `4` thread khi chạy tuần tự); chỉ bật `allowSpinning` khi máy ở trạng thái mát (`STATUS_NONE` / `STATUS_LIGHT`).
    - **MOSS Decoder (`decode_step`):** `1–2` thread và **bắt buộc `allow_spinning = 0`** để nhường chu kỳ cho vòng lặp AR decode chính.
  - Bổ sung benchmark nhanh trên thiết bị thật để so sánh cấu hình `(AR=3T, MOSS=1T, parallel=on)` vs `(AR=4T, MOSS=4T, sequential)` trên SD778G.

#### 3.2. Zero-copy KV cache (`OnnxTensor` handoff / double buffer)
- **Hiện trạng:** Mỗi bước `sessDec.run()`, `sessAc.run()` và mỗi cửa sổ 25 frame của `MossCodecRunner` đều copy dữ liệu từ `tensor.floatBuffer` sang `FloatArray` mới rồi bọc lại thành `OnnxTensor` ở bước kế tiếp.
- **Đề xuất:**
  - **Bước ngắn hạn (Kotlin ORT):** Giữ trực tiếp `OnnxTensor` (hoặc `OrtValue`) từ kết quả `present_k_i` / `present_v_i` làm feed `past_k_i` / `past_v_i` cho frame tiếp theo; chỉ `close()` bộ tensor của frame `t-1` sau khi frame `t` hoàn tất (và không dùng `.use {}` làm đóng sớm các tensor đang giữ làm cache). Tương tự áp dụng cho `state.intStates` / `state.floatStates` của `MossCodecRunner`.
  - **Bước nâng cao (C++ ORT):** Chuyển vòng lặp AR (`sessDec` + `sessAc` + `sampleLogits` + `isEosSpeech`) xuống C++ bằng `onnxruntime_c_api.h` với `Ort::IoBinding` và bộ đệm off-heap cố định, loại bỏ hoàn toàn áp lực GC trên JVM.

#### 3.3. Làm cho `ThermalExecutionMonitor` hoạt động thật và cache CPU topology
- **Hiện trạng:**
  - `VieNeuTurboSynthesizer.getOrInitLocked()` chỉ tái tạo engine khi đổi `modelDir`, nên khi nhiệt độ tăng và `NativeWorkerService` hạ `threads` từ `4 → 3 → 2`, engine đã cache vẫn giữ nguyên `4T` + `allowSpinning = true`.
  - `nativePinBigCores(4)` bị hardcode số `4`, đọc lại `/sys/devices/system/cpu/` ở mỗi câu, và chỉ gọi `sched_setaffinity(0, ...)` lên thread Kotlin gọi hàm.
- **Đề xuất:**
  - Cache topology CPU (danh sách core ID theo xung nhịp giảm dần) 1 lần duy nhất (`std::once_flag` / static init) trong `native_dsp_simd.cpp`.
  - Truyền `ThermalExecutionPolicy` (`threads`, `allowSpinning`) xuống `VieNeuTurboSynthesizer` và `VieNeuTurboOnnxEngine`.
  - **Chiến lược nhân riêng cho SD778G (1+3+4):**
    - `Mát / Bình thường`: pin tối đa `4` nhân A78 (1 Prime + 3 Gold).
    - `Ấm / Nhiệt cao`: ưu tiên pin **3 nhân A78 Gold (2.2 GHz)** và tránh nhân Prime 2.4 GHz (nhân Prime tiêu thụ điện & sinh nhiệt đột biến lớn nhất), tắt `allow_spinning`.
    - `Quá nhiệt`: hạ về `2` nhân A78 Gold + `cooldownMs` như hiện tại.
  - Khi cần cập nhật `numThreads` do đổi mức nhiệt đáng kể (ví dụ chênh lệch `>= 1` bậc và giữ ổn định), thực hiện rebuild session giữa các câu thay vì giữ cứng cấu hình ban đầu; tránh thrashing nếu nhiệt dao động sát ngưỡng (thêm hysteresis).
  - Trong trường hợp chuyển phần chạy ORT sang C++ hoặc custom threadpool, cân nhắc gắn affinity cho cả worker thread nội bộ.

#### 3.4. Zero-allocation cho `RepetitionHistory` và `sampleLogits`
- **Hiện trạng:** Mỗi frame chạy 16 kênh acoustic:
  - `RepetitionHistory` dùng `LinkedHashMap<Int, Int>` và `ArrayDeque<Int>` (boxing `Int`).
  - `sampleLogits` tạo mới `rawLogits.copyOf()`, `IntArray(k)`, `FloatArray(k)`, boxed `Array(k) { it }`, `DoubleArray(k)` ở mỗi kênh.
- **Đề xuất:**
  - Đổi `RepetitionHistory.ChannelWindow` sang `counts = IntArray(audioVocab)` + `ring = IntArray(window)` + chỉ số `head`/`size` (hoặc lưu danh sách token đang active để áp phạt nhanh trong `O(window)` mà không quét cả 1024).
  - Trong `sampleLogits`, cấp phát sẵn 1 bộ scratch buffer tái sử dụng (`logitsScratch`, `candIdx`, `candVal`, `order: IntArray`, `probs: FloatArray`/`DoubleArray`) và dùng insertion sort trên `k <= 25` (primitive `IntArray`, không box `Integer`).

---

### P1 — Giảm băng thông bộ nhớ & khai thác ARMv8.2-A (`dotprod` + `fp16`)

#### 3.5. Hỗ trợ model lượng tử hóa INT8 và graph gộp 1-frame (`frame_q8`)
- **Hiện trạng:** `ModelCatalogDefaults.kt` chỉ tải trọng số FP32 (`vieneu_backbone_shared.data`, `moss_audio_tokenizer_decode_shared.data`).
- **Đề xuất 2 nấc:**
  1. **Gói INT8 chuẩn (an toàn, tương thích ngược):**
     - Upstream `pnnbao-ump/VieNeu-TTS-v3-Turbo` đã hỗ trợ đường chạy CPU `INT8` (tài liệu upstream ghi nhận nhanh hơn ~**2×**, first audio ~140 ms so với ~300 ms FP32).
     - `VieNeuModelFiles.kt` đã ưu tiên `.ort` → `.int8.onnx` → `.fp16.onnx` → `.onnx`, chỉ cần bổ sung gói tùy chọn INT8 (kèm SHA-256 kiểm tra toàn vẹn) hoặc script lượng tử hóa trong CI/công cụ nội bộ.
  2. **Hỗ trợ fused single-frame graph (`MatMulNBits` 8-bit, block 32):**
     - Tham khảo gói cộng đồng **`khanhphan/sonabooks-vieneu-onnx`** (`turbo/frame_q8.onnx` + external data ~**178 MB**): gộp cả backbone 12 layer (`GroupQueryAttention` + KV cache + RoPE) + unroll 16 bước local acoustic decoder + output heads + sampling + EOS check vào **1 graph duy nhất**.
     - **Lợi ích:** Giảm từ **~34 lần gọi ORT/JNI mỗi frame 80 ms xuống còn 1 lần**, đồng thời giảm ~4× băng thông đọc trọng số.
     - **Lưu ý kỹ thuật cần kiểm chứng:** Gói cộng đồng có thể bake sẵn các tham số sampling (`temperature = 0.8`, `top_k = 25`, `top_p = 0.95`, `rep_pen = 1.2`). Do đó nên thiết kế nó như backend tùy chọn (`Fused Fast Mode`) hoặc tự xuất lại graph fused có input động cho `temperature`/`top_k`/`top_p` nếu muốn giữ nguyên slider chỉnh giọng trong UI.

#### 3.6. Chuyển `audioEmb` (~50.3 MB) sang FP16/INT8 trong native C++
- **Hiện trạng:** `audioEmb` chiếm ~50.3 MB FP32 trên JVM heap, được truy cập 16 lần/frame qua JNI `nativeMatVecFloat` (mỗi lần gọi `GetFloatArrayElements` trên mảng lớn).
- **Đề xuất:**
  - Khi load `vieneu_v3_heads.npz`, đưa `audioEmb` (và `textEmb`) xuống native buffer C++ một lần duy nhất (tạo handle hoặc singleton cache theo `modelDir`).
  - Lưu trữ `audioEmb` ở định dạng **FP16** (`uint16_t` / `__fp16`, còn ~**25 MB**) hoặc **INT8 symmetric per-row + float scale** (còn ~**12.6 MB**).
  - Với Cortex-A78 trên SD778G:
    - Kernel **FP16 NEON (`vfmaq_f16`)**: giảm 2× DRAM read và tăng 2× thông lượng vector.
    - Kernel **INT8 `SDOT` (`vdotq_s32`)**: giảm ~4× DRAM read và tăng mạnh thông lượng dot-product.
  - Cần có **runtime CPU feature dispatch** (`getauxval(AT_HWCAP)` kiểm tra `HWCAP_FPHP`, `HWCAP_ASIMDHP`, `HWCAP_ASIMDDP`) + fallback FP32 NEON để APK vẫn chạy an toàn trên mọi máy `arm64-v8a` đời cũ hơn.

#### 3.7. Bật tối ưu `dotprod` + `fp16` cho native build
- **Hiện trạng:** `CMakeLists.txt` đã khai báo sẵn `option(NEXO_ARM64_DOTPROD "Tune GGML CPU kernels for ARMv8.2-A dotprod+fp16 devices (e.g. SD778G+)" OFF)` nhưng chưa được bật ở `core/speech/build.gradle.kts` hay GitHub Actions workflow.
- **Đề xuất:**
  - **Không bật cứng toàn cục** trên APK universal nếu vẫn cần hỗ trợ máy ARMv8.0-A cũ (sẽ crash `SIGILL`).
  - **Hai phương án sạch:**
    1. Dùng **runtime dispatch** (`__attribute__((target("arch=armv8.2-a+dotprod+fp16")))`) cho các kernel tự viết trong `native_dsp_simd.cpp`, giữ GGML/KleidiAI tự chọn kernel lúc runtime.
    2. Hoặc xuất thêm APK flavor riêng (`arm64-v8a-v82`) build với `-DNEXO_ARM64_DOTPROD=ON` dành cho thiết bị từ SD778G trở lên.

---

### P2 — Phân tải không đồng nhất (CPU + Hexagon 770 NPU + Adreno 642L GPU)

Không nên đẩy toàn bộ pipeline VieNeu Turbo lên NNAPI/NPU vì mỗi phần có đặc tính tính toán khác nhau:

| Thành phần | Đặc tính workload | Backend đề xuất trên SD778G | Lý do |
| --- | --- | --- | --- |
| **AR Decode (`decode_step` + `acoustic_cached`)** | Batch=1, KV cache tăng dần theo từng bước, memory-bound | **CPU INT8 / Q8_0 (A78 + DotProd/FP16)** | Tránh overhead partition/recompile khi dynamic shape; độ trễ từng bước thấp nhất |
| **MOSS Codec `decode_step`** | Conv + Transformer theo cửa sổ cố định 25 frame, compute nặng | **QNN HTP v68 (INT8 / A16W8)** hoặc **QNN GPU (Adreno 642L FP16)** | Cửa sổ cố định, tính toán song song tốt, giảm tải CPU và nhiệt |
| **Prefill / `speaker_encoder` / `denoiser`** | Batch/sequence dài, compute-bound | **CPU XNNPACK (INT8)** hoặc **QNN GPU/HTP** | Tận dụng băng thông compute của GPU/NPU nếu shape tĩnh |

#### Lưu ý kỹ thuật khi tích hợp QNN EP
- Gói Maven hiện tại (`com.microsoft.onnxruntime:onnxruntime-android:1.22.0`) **không kèm QNN EP**. Để chạy Hexagon 770 (HTP v68) hoặc Adreno 642L GPU qua QNN EP cần chuyển sang `com.microsoft.onnxruntime:onnxruntime-android-qnn:1.22.0` (hoặc plugin EP tương ứng).
- Bật **`ep.context_enable=1`** để lưu context binary đã compile trên thiết bị, tránh tốn thời gian compile lại graph ở những lần mở app sau.
- Luôn giữ fallback tự động về **CPU (XNNPACK)** nếu thiết bị không có QNN/driver phù hợp hoặc op không hỗ trợ.
- Đồng bộ lại phiên bản ORT giữa Kotlin (`1.22.0` trong `gradle/libs.versions.toml`) và native C++ (`NEXO_ORT_VERSION = "1.17.1"` trong `CMakeLists.txt`) trước khi xây thêm bridge C++ dùng chung.

---

### P3 — Tối ưu hậu kỳ DSP, prefill và hướng kiến trúc dài hạn

#### 3.8. Gộp pass hậu kỳ âm thanh (`timeStretch` + `pitchShift` + `polish`)
- **Hiện trạng:**
  - `VieNeuTurboOnnxEngine.infer()` gọi `VieNeuAudioDsp.trimAndFade()` → `VieNeuAudioDsp.timeStretch()` (48 kHz WSOLA dùng `Double` thuần Kotlin).
  - Sau đó `VieNeuTurboSynthesizer.synthesizeToWave()` lại gọi tiếp `VieNeuAudioDsp.pitchShift()` rồi `SpeechAudioPolish.polish()` (tạo thêm nhiều bản sao `FloatArray` 48 kHz).
- **Đề xuất:**
  - Gộp `speed` + `pitch` thành **1 bước xử lý duy nhất** (WSOLA + resample/pitch) và ưu tiên tái sử dụng kernel WSOLA C++/NEON sẵn có trong `core/media/src/main/cpp/src/dsp/wsola.cpp`.
  - Xử lý **in-place** trong `SpeechAudioPolish.polish()` cho các bước high-pass, fade, normalize, soft limiter để bỏ bớt 3–4 lần cấp phát `FloatArray` 48 kHz.

#### 3.9. Bổ sung preset tốc độ cao `useRefCodes = false` (chỉ Speaker Anchor)
- **Hiện trạng:** `promptEmbeds` ghép theo thứ tự `[textEmbeds, refEmbeds]` nên mỗi chunk/câu đều phải prefill lại toàn bộ mã tham chiếu âm thanh (có thể lên tới ~100 frame). Do `refEmbeds` nằm sau `textEmbeds`, KV cache của `refEmbeds` không thể tái sử dụng chéo giữa các câu khác văn bản.
- **Đề xuất:** Thêm chế độ **"Nhanh (Speaker Anchor)"** đặt `useRefCodes = false` cho nhu cầu lồng tiếng số lượng lớn (giảm mạnh chi phí prefill mỗi câu; vẫn giữ chế độ đầy đủ `useRefCodes = true` khi cần độ giống sắc thái cao nhất).

#### 3.10. Hướng dài hạn: Port runtime C++ GGUF (`audio.cpp` / `Q8_0`)
- File `core/speech/src/main/cpp/src/vieneu_engine.cpp` hiện chạy `llama.cpp` theo prompt format GGUF cũ, chưa khớp với kiến trúc **VieNeu-TTS v3 Turbo** (`audio_emb` 16-VQ + local acoustic decoder).
- Dự án mở **`0xShug0/audio.cpp`** đã triển khai backend C++ thuần (torch-free) cho VieNeu-TTS v3 Turbo (`Q8_0`/`BF16`, đạt RTF ~0.29 trên CPU desktop Intel i5-12400F). Về dài hạn, tích hợp hoặc port runtime C++ này kết hợp `NEXO_ARM64_DOTPROD=ON` + `GGML_CPU_KLEIDIAI=ON` sẽ là phương án gọn nhẹ, ít RAM và nhanh nhất trên CPU Snapdragon 778G (đặc biệt khi kết hợp GPU/NPU cho MOSS codec).

---

## 4. Lộ trình triển khai & kế hoạch kiểm chứng

### Đợt 1 — Quick Wins (rủi ro thấp, kiểm thử JVM ngay được)
1. Tách `SessionOptions` cho AR backbone và MOSS decoder; tắt `allow_spinning` trên MOSS worker.
2. Tối ưu `RepetitionHistory` và `sampleLogits` sang primitive arrays / scratch buffer (zero-allocation).
3. Sửa `VieNeuTurboSynthesizer` để phản hồi thay đổi `ThermalExecutionPolicy` (kèm hysteresis) và cache CPU topology trong `native_dsp_simd.cpp`.
4. Chuyển KV cache của `VieNeuTurboOnnxEngine` và `MossCodecRunner` sang `OnnxTensor` handoff / double buffer (bỏ copy `FloatArray` thừa).
5. Gộp in-place các bước DSP trong `SpeechAudioPolish.polish()`.

### Đợt 2 — Tăng tốc sâu cho SD778G
1. Đưa `audioEmb` / `textEmb` xuống C++ ở dạng **FP16** hoặc **INT8 per-row** với runtime dispatch ARMv8.2-A (`HWCAP_ASIMDHP` / `HWCAP_ASIMDDP`).
2. Hỗ trợ tùy chọn model **INT8** hoặc **fused single-frame graph (`frame_q8`)** trong `ModelCatalogDefaults` & engine mới (`VieNeuTurboFusedOnnxEngine`).
3. Thêm flavor hoặc build flag riêng cho `NEXO_ARM64_DOTPROD=ON` nếu dùng GGML/GGUF.
4. Thử nghiệm **QNN EP (`onnxruntime-android-qnn:1.22.0`)** cho `moss_audio_tokenizer_decode_step` trên Hexagon 770 (HTP v68) hoặc Adreno 642L GPU, có cache context binary và fallback CPU.

### Bộ chỉ số cần đo trước/sau trên Motorola Edge 2021
- **TTFA** (Time To First Audio, ms) cho câu ngắn (10–15 từ) và câu dài (40–60 từ).
- **RTF** (Real-Time Factor = thời gian sinh / độ dài audio) khi đọc liên tục 10–20 câu (kiểm chứng ảnh hưởng thermal throttling).
- **Thời gian mỗi phase:** Prefill / AR Backbone Decode / Acoustic 16-VQ + Sampling / MOSS Decode / Post-DSP.
- **Peak PSS / Java Heap Allocation & số lần GC pause** trong Android Profiler / Perfetto.
- **Nhiệt độ máy & mức tiêu thụ pin** (`PowerManager.currentThermalStatus`) sau 5 phút lồng tiếng liên tục.
- **Chất lượng âm thanh:** Kiểm tra nghe mù (A/B) và SNR / WER đối chiếu với bản FP32 chuẩn khi bật INT8 hoặc FP16 `audioEmb`.

---

## 5. Nâng cấp bổ sung dành riêng cho app cá nhân (không phát hành, tối đa hóa Motorola Edge 2021)

Vì đây là **app cá nhân chạy cố định trên Motorola Edge 2021 (Snapdragon 778G / SM7325)**, bạn có thể bỏ toàn bộ ràng buộc tương thích ARMv8.0 cũ, giới hạn dung lượng APK Play Store và overhead phân phối đại trà để ép tối đa hiệu năng:

### 5.1. Compile native chuyên biệt cho nhân Cortex-A78 + R8 + `arm64-v8a` only
- **Hiện trạng:** `app/build.gradle.kts` (dòng 53) đang tắt R8 (`isMinifyEnabled = false`), chưa giới hạn `abiFilters`, và `CMakeLists.txt` chỉ biên dịch `nexo_tts` với `-O3` baseline ARMv8.0-A.
- **Đề xuất:**
  - Chỉ build **`abiFilters += "arm64-v8a"`** (giảm thời gian build và kích thước gói, không cần `x86_64`/ABI khác).
  - Bật **`-mcpu=cortex-a78`** (tức ARMv8.2-A + `dotprod` + `fp16` + `rcpc` + `lse` + `crypto`, tối ưu lịch lệnh riêng cho pipeline Kryo 670) + **`-DNEXO_ARM64_DOTPROD=ON`** + **`-flto=thin`** trong `core/speech/build.gradle.kts` / `CMakeLists.txt`. *(Với kernel DSP/dot-product không cần NaN/Inf strict, có thể thêm cờ tối ưu FP riêng thay vì bật `-ffast-math` toàn cục.)*
  - Bật `isMinifyEnabled = true` cho release build (tối ưu ART bytecode & giảm thời gian khởi động) và giữ `extractNativeLibs = false` / `useLegacyPackaging = false` để Android `mmap` trực tiếp `.so` từ APK.
  - **Không ngại dung lượng APK:** Đóng gói thẳng `onnxruntime-android-qnn:1.22.0` + thư viện Qualcomm QAIRT / Hexagon **HTP v68** stub & skel ngay trong APK mà không lo giới hạn 150 MB của Play Store.

### 5.2. Cache đồ thị `.ort` đã tối ưu riêng cho SD778G + tinh chỉnh cờ ORT nâng cao
- **Hiện trạng:** `VieNeuOrtSessionConfig.kt` (dòng 28) đặt `OptLevel.ALL_OPT`, nhưng không đặt `setOptimizedModelFilePath(...)` nên mỗi lần nạp session ORT đều phải chạy lại graph optimization & fusion. Ngoài ra cờ `session.use_ort_model_bytes_directly = "1"` hiện không có tác dụng khi nạp qua `env.createSession(file.absolutePath, ...)` (`VieNeuTurboOnnxEngine.kt`, dòng 199).
- **Đề xuất:**
  - Dùng **`setOptimizedModelFilePath(...)`** để lưu graph đã fuse/optimize thẳng ra bộ nhớ trong sau lần nạp đầu tiên — hoặc chuyển sẵn model sang định dạng **`.ort`** (tối ưu sẵn cho đúng phiên bản ORT & XNNPACK đang dùng) để mở engine gần như tức thì.
  - Bật **`session.set_denormal_as_zero = "1"`** (cùng bit `FZ` trong FPCR nếu chạy loop C++) để triệt tiêu sụt tốc do số float subnormal (denormal) trên ARM64.
  - Cấu hình `memory.enable_memory_arena_shrinkage` hoặc **dùng chung arena/allocator** có giới hạn cho `sessPre`, `sessDec`, `sessAc`, `moss` — cực kỳ quan trọng trên bản **6 GB RAM** để tránh RSS phình to dẫn đến Android LMK giết process `:native`.

### 5.3. Pipeline đa câu & tận dụng song song cụm **big.LITTLE (4× A78 + 4× A55)**
- **Hiện trạng:** `Phase2DubRemuxRunner.kt` (dòng 241–393) xử lý **tuần tự tuyệt đối từng câu**: `prepareTextForTts` → IPC Binder sang `:native` → `G2P` + `AR` + `MOSS` + `pitchShift` + `polish` + ghi WAV → IPC trả về → cập nhật UI → mới sang câu tiếp.
- **Đề xuất:**
  - Thêm lệnh **`MSG_TTS_SYNTHESIZE_BATCH`** trong `NativeWorkerProtocol.kt` để gửi cả cụm câu cùng `(engineKind, packId)` trong **1 lần gọi Binder duy nhất** (bỏ chi phí serialization/IPC lặp lại từng câu và giữ `ThermalExecutionPolicy` nóng ngay trong `:native`).
  - **Khai thác trọn 8 nhân SD778G (không tranh giành):**
    - **4 nhân Cortex-A78 (big):** Dành riêng cho vòng lặp suy luận neural (`AR Backbone` + `Acoustic` + `MOSS`, hoặc đẩy `MOSS` sang HTP v68/Adreno 642L).
    - **4 nhân Cortex-A55 (little):** Chạy song song **G2P (`SeaG2pPhonemizer`) của câu `N+1`** và **hậu kỳ (`polish`/`timeStretch`/ghi WAV) của câu `N-1`** qua 2 queue producer–consumer. Như vậy CPU A78 không bao giờ phải chờ I/O hay xử lý chuỗi Kotlin.

### 5.4. Báo trực tiếp cho scheduler Android bằng `ADPF` (`PerformanceHintManager`) & ưu tiên thread
- Motorola Edge 2021 hỗ trợ **Android 12/13**, có sẵn **`PerformanceHintManager` (ADPF — Android Dynamic Performance Framework)**.
- **Đề xuất:**
  - Tạo `HintSession` trong tiến trình `:native` cho thread tổng hợp TTS, báo thời gian thực tế của mỗi frame so với mục tiêu (`targetWorkDurationNanos = 80_000_000L` hoặc thấp hơn khi muốn export nhanh). Kernel governor của Snapdragon 778G sẽ chủ động đẩy xung A78 lên ngay lập tức thay vì phản ứng trễ.
  - Đặt ưu tiên thread bằng `Process.setThreadPriority(-10)` (hoặc `THREAD_PRIORITY_URGENT_DISPLAY` / `nice` phù hợp) cho luồng chạy inference, kết hợp `PARTIAL_WAKE_LOCK` (đã có trong Manifest) để lồng tiếng video dài khi tắt màn hình không bị hạ xung.

### 5.5. Giảm công thừa ở `babbleSuspect` & tinh chỉnh `MOSS DECODE_WINDOW`
- **Bỏ MOSS decode cho lượt sinh lỗi (`VieNeuTurboOnnxEngine.kt`, dòng 349–457):** Hiện tại khi `babbleSuspect` phát hiện câu ngắn 1–3 âm tiết có dấu hiệu lảm nhảm, engine chạy lại tối đa 2 lần (`BABBLE_MAX_RETRIES = 2`), nhưng **đã decode MOSS 48 kHz xong rồi mới kiểm tra và vứt bỏ**. Nên kiểm tra điều kiện nghi ngờ trực tiếp trên chuỗi mã 16-VQ (`nFrames >= capFrames - 1`, lặp mã liên tiếp) **trước khi** gọi MOSS; chỉ decode MOSS cho bản tốt nhất (hoặc thêm tùy chọn giảm retry xuống `1` khi lồng tiếng hàng loạt).
- **Tune `MossCodecRunner.DECODE_WINDOW` (dòng 64):** Giá trị `25` frame (= 2.0 s) tối ưu cho streaming TTFA thấp. Khi **lồng tiếng offline** (chỉ quan tâm tổng thời gian xuất xong), nên benchmark `DECODE_WINDOW = 50`, `75`, `100` (hoặc `decode_full.onnx` cho câu ngắn) để giảm overhead chuyển tiếp cache giữa các cửa sổ trên SD778G.

### 5.6. Cache nhị phân `anchor` + `refEmbeds` trên ổ đĩa cho giọng hay dùng
- Hiện `VoicePrefixCache` chỉ giữ trong RAM (tối đa 8 giọng) và mất khi tắt app/kill `:native`.
- Với app cá nhân thường dùng cố định vài giọng tủ, nên lưu sẵn **`anchor` (768-d)** và **`refEmbeds`** (có thể nén FP16) thành file cache trên máy, bỏ qua bước tính `xvec` projection + `LayerNorm` + `embedRows` (và tránh mở lại `speaker_encoder.onnx`/`denoiser.onnx` khi clone giọng cũ).

### 5.7. Checklist tinh chỉnh trực tiếp trên máy Motorola Edge 2021 (không cần root)
1. **Tắt Tối ưu hóa pin** cho `NexoTransV` (*Pin → Không hạn chế*) để Android không bóp xung tiến trình `:native` khi chạy nền / tắt màn hình.
2. **Tắt RAM Boost / Mở rộng RAM ảo** trong *Cài đặt Motorola* (nếu đang bật): swap KV cache hoặc trọng số model xuống bộ nhớ UFS làm chậm AR decode nghiêm trọng.
3. **Không vừa sạc nhanh vừa lồng tiếng video dài:** Nhiệt lượng khi sạc trên SD778G khiến CPU nhanh chóng throttle sớm từ 2.4 GHz xuống ~1.6 GHz. Có thể dùng quạt sò lạnh nhỏ nếu hay xuất video dài.
4. **Dùng `Moto Gametime` / chế độ Hiệu năng** khi xuất các dự án dài để nới lỏng giới hạn xung ngắn hạn (vẫn theo dõi nhiệt độ pin qua `ThermalExecutionMonitor`).
5. **Đo kiểm thực tế không cần root:** Dùng `adb shell dumpsys thermalservice` để theo dõi mức throttle thật khi chạy 20 câu liên tiếp, và Android Studio **Perfetto / Simpleperf** để soi chính xác thời gian từng hàm trên A78 vs A55.

---

## 6. Thứ tự thực hiện đề xuất cho máy cá nhân

Vì không cần giữ tính tương thích rộng hay tối ưu dung lượng APK, lộ trình gọn và hiệu quả nhất cho Motorola Edge 2021 là:

1. **Áp dụng ngay trong codebase (không cần model mới):**
   - Tách `SessionOptions` (AR vs MOSS, tắt spin trên MOSS) + cache CPU topology + nối thật `ThermalExecutionPolicy` (ưu tiên 3 nhân A78 Gold khi ấm).
   - Zero-copy KV cache (`OnnxTensor` handoff) + zero-allocation `RepetitionHistory` / `sampleLogits`.
   - `CMakeLists.txt` / `app/build.gradle.kts`: `arm64-v8a` only, **`-mcpu=cortex-a78`**, **`NEXO_ARM64_DOTPROD=ON`**, `-flto=thin`, `isMinifyEnabled = true`.
   - ORT flags: `setOptimizedModelFilePath`, `session.set_denormal_as_zero = "1"`, arena shrinkage.
   - Tránh MOSS decode thừa trong `babbleSuspect` + `ADPF` (`PerformanceHintManager`) + `MSG_TTS_SYNTHESIZE_BATCH` + tận dụng cụm A55 cho G2P/DSP.
2. **Bước nhảy lớn tiếp theo (đổi/tối ưu model & phần cứng chuyên biệt):**
   - Chuyển `audioEmb` (~50.3 MB) xuống C++ dạng **FP16 (`vfmaq_f16`) / INT8 (`vdotq_s32`)**.
   - Tích hợp gói **INT8 / fused 1-frame graph (`frame_q8`, ~178 MB)** làm backend tốc độ cao.
   - Đóng gói sẵn **`onnxruntime-android-qnn:1.22.0`** để thử nghiệm offload **`moss_audio_tokenizer_decode_step`** lên **Hexagon 770 (HTP v68)** hoặc **Adreno 642L GPU** kèm `ep.context_enable=1`.
   - Cân nhắc dài hạn: port backend C++ GGUF (`0xShug0/audio.cpp`, `Q8_0`) build bằng `-mcpu=cortex-a78` + `GGML_CPU_KLEIDIAI=ON`.

