package com.nexo.tts.core.nativetts

import com.nexo.tts.core.model.CloneTuningPreset
import com.nexo.tts.core.model.ClonedVoiceTuning
import com.nexo.tts.core.model.EngineType
import com.nexo.tts.core.model.VieNeuDialect
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VieNeuComponentsTest {

  @Test
  fun `npzArchive parses NPY v1 float32 and NPY v2 float16 inside ZIP`() {
    val tmpZip = File.createTempFile("vieneu_const_test_", ".npz")
    try {
      val f32Bytes = buildNpyV1Float32(floatArrayOf(0.25f, -1.5f, 3.75f), "(3,)")
      val f16Bytes = buildNpyV2Float16(
        shortArrayOf(0x3C00.toShort(), 0xC000.toShort()), // 1.0f, -2.0f
        "(1, 2)",
      )

      ZipOutputStream(tmpZip.outputStream()).use { zos ->
        zos.putNextEntry(ZipEntry("latent_scale.npy"))
        zos.write(f32Bytes)
        zos.closeEntry()
        zos.putNextEntry(ZipEntry("half_vec.npy"))
        zos.write(f16Bytes)
        zos.closeEntry()
      }

      val arrays = NpzArchive.readFloatArrays(tmpZip)
      assertEquals(2, arrays.size)

      val scale = arrays["latent_scale"]!!
      assertEquals(listOf(3L), scale.shape.toList())
      assertEquals(0.25f, scale.data[0], 1e-6f)
      assertEquals(-1.5f, scale.data[1], 1e-6f)
      assertEquals(3.75f, scale.data[2], 1e-6f)

      val half = arrays["half_vec"]!!
      assertEquals(listOf(1L, 2L), half.shape.toList())
      assertEquals(1.0f, half.data[0], 1e-3f)
      assertEquals(-2.0f, half.data[1], 1e-3f)
    } finally {
      tmpZip.delete()
    }
  }

  @Test
  fun `seapPhonemeDict resolves merged, common, and v2 section entries`() {
    val dictBytes = buildSyntheticSeapV2(
      merged = listOf("cam" to "kˈaːm1", "hello" to "<en>həloʊ"),
      common = listOf("anh" to ("ˈaːɲ1" to "æn")),
      thEntries = listOf("สวัสดี" to "sawaddi"),
    )
    val dict = SeapPhonemeDict.fromBytes(dictBytes)
    assertEquals(2, dict.version)
    assertEquals("kˈaːm1", dict.lookupMerged("cam"))
    assertEquals("<en>həloʊ", dict.lookupMerged("hello"))
    assertNull(dict.lookupMerged("missing"))

    val common = dict.lookupCommon("anh")
    assertNotNull(common)
    assertEquals("ˈaːɲ1" to "æn", common)

    assertEquals("sawaddi", dict.lookupSection(SeapPhonemeDict.SECTION_TH, "สวัสดี"))
    assertTrue(dict.hasEnglish("hello"))
    assertTrue(dict.hasEnglish("anh"))
    assertFalse(dict.hasEnglish("cam"))
  }

  @Test
  fun `vieNeuChunker splits sentences quote-aware and preserves emotion tags and en spans`() {
    val input = "[chuckle] Ông ấy nói: \"Hôm nay trời 25°C, họp lúc 9h30.\" Còn <en>AI Studio</en> hoạt động rất mượt!\n\nĐoạn hai ngắn."
    val plan = VieNeuChunker.normalizeToChunksWithGaps(input, maxChars = 140, minChunkChars = 10)

    assertTrue(plan.chunks.size >= 2)
    assertTrue(plan.chunks.first().contains("<|emotion_1|>"))
    assertTrue(plan.chunks.any { it.contains("<en>AI Studio</en>") })
    assertTrue(plan.chunks.any { it.contains("chín giờ ba mươi phút") })
    assertTrue(plan.gaps.contains(VieNeuGapType.PARA))
    assertEquals(plan.chunks.size - 1, plan.gaps.size)
  }

  @Test
  fun `bluesteinFft roundtrips N=1680 signal accurately`() {
    val n = OnnxDenoiserRunner.N_FFT
    val fft = BluesteinFft(n)
    val input = DoubleArray(n) { k ->
      0.6 * sin(2.0 * PI * 7.0 * k / n) + 0.35 * sin(2.0 * PI * 43.0 * k / n + 0.4)
    }
    val re = DoubleArray(fft.halfBins)
    val im = DoubleArray(fft.halfBins)
    val reconstructed = DoubleArray(n)

    fft.rfft(input, re, im)
    fft.irfft(re, im, reconstructed)

    var maxErr = 0.0
    for (i in 0 until n) {
      val err = abs(input[i] - reconstructed[i])
      if (err > maxErr) maxErr = err
    }
    assertTrue("Expected Bluestein FFT roundtrip maxErr < 1e-8, got $maxErr", maxErr < 1e-8)
  }

  @Test
  fun `kaldiFbank outputs expected 80-mel frames with zero mean normalization`() {
    val sr = KaldiFbank.SAMPLE_RATE
    val wav = FloatArray(sr) { i ->
      (0.25 * sin(2.0 * PI * 220.0 * i / sr)).toFloat()
    }
    val (flat, frames) = KaldiFbank.extractSpeakerFbank(wav, sr, meanNorm = true)
    assertEquals(98, frames)
    assertEquals(98 * KaldiFbank.NUM_MELS, flat.size)
    assertTrue(flat.all { it.isFinite() })

    for (m in 0 until KaldiFbank.NUM_MELS) {
      var sum = 0.0
      for (f in 0 until frames) {
        sum += flat[f * KaldiFbank.NUM_MELS + m]
      }
      assertEquals(0.0, sum / frames, 1e-4)
    }
  }

  @Test
  fun `vieNeuVoiceStore persists, lists, loads, and deletes cloned voices`() {
    val dir = File(System.getProperty("java.io.tmpdir"), "nexo_clone_test_${System.nanoTime()}")
    try {
      val spk = FloatArray(VieNeuVoiceStore.SPEAKER_EMB_DIM) { (it % 7) * 0.1f }
      val style = FloatArray(VieNeuVoiceStore.STYLE_LEN * VieNeuVoiceStore.STYLE_DIM) { (it % 11) * 0.05f }

      val saved = VieNeuVoiceStore.saveClonedVoice(
        cloningDir = dir,
        name = "Giọng Test",
        gender = "Nữ",
        speakerEmb = spk,
        styleTokens = style,
      )
      val listed = VieNeuVoiceStore.listClonedVoices(dir)
      assertEquals(1, listed.size)
      assertEquals(saved.id, listed.first().id)

      val loaded = VieNeuVoiceStore.loadClonedVoice(dir, "clone:${saved.id}")
      assertNotNull(loaded)
      assertEquals("Giọng Test", loaded!!.name)
      assertEquals(spk.size, loaded.speakerEmb.size)
      assertEquals(style.size, loaded.styleTokens.size)
      assertEquals(spk[10], loaded.speakerEmb[10], 1e-5f)

      assertTrue(VieNeuVoiceStore.deleteClonedVoice(dir, "clone_${saved.id}"))
      assertTrue(VieNeuVoiceStore.listClonedVoices(dir).isEmpty())
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun `seaG2pPuncNorm collapses runs and softens short non-final segments`() {
    assertEquals("đi đâu?", SeaG2pPuncNorm.collapsePunctRuns("đi đâu? ,"))
    assertEquals("vâng.", SeaG2pPuncNorm.collapsePunctRuns("vâng, ."))
    assertEquals("3, Xin chào các bạn.", SeaG2pPuncNorm.applyPuncNorm("3. Xin chào các bạn"))
    assertEquals("Một hai.", SeaG2pPuncNorm.applyPuncNorm("Một hai!"))
    assertEquals("<|emotion_1|> Xin chào bạn.", SeaG2pPuncNorm.applyPuncNorm("<|emotion_1|> Xin chào bạn!"))
  }

  @Test
  fun `seaG2pMarkdown strips markdown syntax while keeping math snake_case and comparisons`() {
    val input = "### Tiêu đề\n- **Bảo**đi và *nhanh*\n> Xin chào\n5 * 3 = 15, a_b_c, > 5 triệu [tài liệu](https://example.com)"
    val stripped = SeaG2pMarkdown.stripMarkdown(input)

    assertTrue(stripped.contains("Tiêu đề"))
    assertTrue(stripped.contains("Bảo đi"))
    assertTrue(stripped.contains("nhanh"))
    assertTrue(stripped.contains("Xin chào"))
    assertTrue(stripped.contains("5 * 3 = 15"))
    assertTrue(stripped.contains("a_b_c"))
    assertTrue(stripped.contains("> 5 triệu"))
    assertTrue(stripped.contains("tài liệu"))
    assertFalse(stripped.contains("https://example.com"))
    assertFalse(stripped.contains("###"))
  }

  @Test
  fun `seaG2pPhonemizer handles language propagation, a rule, OOV DP segmentation, and emotion tags`() {
    val dictBytes = buildSyntheticSeapV2(
      merged = listOf(
        "ok" to "<en>oʊkeɪ",
        "thôi" to "tʰo1j",
        "còng" to "kɔŋm2",
        "man" to "<en>mæn",
        "fine" to "<en>faɪn",
        "tune" to "<en>tun",
        "fin" to "<en>fɪn",
        "etune" to "<en>itun",
      ),
      common = listOf(
        "go" to ("ɡo1" to "ɡoʊ"),
        "a" to ("a1" to "eɪ"),
        "i" to ("i1" to "aɪ"),
        "can" to ("kan1" to "kæn"),
        "do" to ("do1" to "du"),
        "it" to ("it3" to "ɪt"),
      ),
      thEntries = emptyList(),
    )
    val g2p = SeaG2pPhonemizer(SeapPhonemeDict.fromBytes(dictBytes))

    // Comma does not block distance; tie on real word beside EN anchor resolves to EN
    assertEquals("oʊkeɪ, ɡoʊ tʰo1j", g2p.phonemize("OK, go thôi"))
    // Bare single letter keeps right VI anchor on tie
    assertEquals("a1 kɔŋm2", g2p.phonemize("a còng"))
    // Sentence of all common words defaults to EN; bare 'a' outside <en> becomes 'ɐ'
    assertEquals("aɪ kæn du ɪt", g2p.phonemize("I can do it"))
    assertEquals("aɪ ɐ mæn", g2p.phonemize("I a man"))
    assertEquals("eɪ mæn", g2p.phonemize("<en>a</en> man"))
    // EnTopWords tie-break prefers fine + tune over fin + etune
    assertTrue(EnTopWords.words.size > 9_900)
    assertTrue("the" in EnTopWords.words)
    assertTrue("harris" in EnTopWords.words)
    assertTrue("vlog" in EnTopWords.words)
    assertEquals("faɪn tun", g2p.phonemize("finetune"))
    // Emotion tags are preserved verbatim through phonemizeChunk
    assertEquals("<|emotion_1|> tʰo1j.", g2p.phonemizeChunk("<|emotion_1|> thôi."))
  }

  @Test
  fun `vieNeuTurboTokenizer encodes Vietnamese IPA, emotion tags, and punctuation without unk`() {
    val tokenizer = VieNeuTurboTokenizer.fromBundledResource()
    val ids = tokenizer.encode("<|emotion_1|> sˈin1 tʃˈaːw2 kˈaːk3 bˈaːn5.")
    assertTrue(ids.isNotEmpty())
    assertEquals(9, ids.first()) // <|emotion_1|> == 9 in tokenizer_v3_turbo.json
    assertFalse(ids.contains(43)) // no <|unk|>
    assertTrue(tokenizer.encode("").isEmpty())
  }

  @Test
  fun `vieNeuTurboUtils validates repetition window, frame cap, babble guard, codec pad, speaker anchor, and sampling`() {
    val hist = RepetitionHistory(nChannels = 2, window = 3)
    hist[0].add(10)
    hist[0].add(20)
    hist[0].add(30)
    assertEquals(setOf(10, 20, 30), hist[0].uniqueCodes())
    hist[0].add(40)
    assertEquals(setOf(20, 30, 40), hist[0].uniqueCodes())

    assertEquals(1, VieNeuTurboUtils.syllableCount("sˈin1"))
    assertEquals(2, VieNeuTurboUtils.syllableCount("sˈin1 tʃˈaːw2"))
    assertEquals(VieNeuTurboUtils.SINGLE_WORD_MAX_FRAMES, VieNeuTurboUtils.maxExpectedFrames("<|emotion_1|>"))
    assertEquals(VieNeuTurboUtils.SINGLE_WORD_MAX_FRAMES, VieNeuTurboUtils.maxExpectedFrames("sˈin1"))
    assertEquals(18, VieNeuTurboUtils.maxExpectedFrames("sˈin1 tʃˈaːw2"))

    val cleanWav = FloatArray(VieNeuTurboUtils.SAMPLE_RATE / 2) { i ->
      (0.3 * sin(2.0 * PI * 180.0 * i / VieNeuTurboUtils.SAMPLE_RATE)).toFloat()
    }
    val singleWordEval = VieNeuTurboUtils.babbleSuspect(
      wav = cleanWav,
      sr = VieNeuTurboUtils.SAMPLE_RATE,
      phonemes = "sˈin1",
      capFrames = VieNeuTurboUtils.SINGLE_WORD_MAX_FRAMES,
      nFrames = 6,
    )
    assertFalse(singleWordEval.suspect)

    val padded = VieNeuTurboUtils.padToCodecFrame(FloatArray(4000), VieNeuTurboUtils.SAMPLE_RATE)
    assertEquals(VieNeuTurboUtils.CODEC_SAMPLES_PER_FRAME * 2, padded.size)

    val codesWithArtifact = listOf(intArrayOf(12, 34), intArrayOf(VieNeuTurboUtils.ENCODER_PAD_CODE, 99))
    val stripped = VieNeuTurboUtils.stripEncoderPadFrame(codesWithArtifact)!!
    assertEquals(1, stripped.size)
    assertEquals(12, stripped[0][0])

    val anchor = VieNeuTurboUtils.speakerAnchor(
      speakerEmb = FloatArray(4) { (it + 1).toFloat() },
      xvecW = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f),
      xvecB = floatArrayOf(0f, 0f),
      lnW = floatArrayOf(1f, 1f),
      lnB = floatArrayOf(0f, 0f),
      lnEps = 1e-5f,
      hiddenSize = 2,
      spkDim = 4,
    )
    assertEquals(2, anchor.size)
    assertEquals(-1.0f, anchor[0], 1e-3f)
    assertEquals(1.0f, anchor[1], 1e-3f)

    val logits = floatArrayOf(1.0f, 5.0f, 2.0f)
    val rng = java.util.Random(42L)
    assertEquals(1, VieNeuTurboUtils.sampleLogits(logits, 0f, 25, 0.95f, 1.0f, null, rng))
    assertEquals(2, VieNeuTurboUtils.sampleLogits(logits, 0f, 25, 0.95f, 3.0f, setOf(1), rng))
  }

  @Test
  fun `vieNeuVoiceStore loads curated Turbo presets and manages Turbo cloned voices`() {
    val loaded = VieNeuVoiceStore.loadTurboPresets(null)
    assertEquals(25, loaded.voices.size)
    assertEquals("Hải Đăng", loaded.defaultVoice)
    assertEquals("Hải Đăng", loaded.resolveName("Minh Quân"))
    val sorted = loaded.sortedEntries()
    assertEquals("Adam bựa", sorted.first().name)
    assertEquals(1, sorted.first().featuredRank)

    val dir = File(System.getProperty("java.io.tmpdir"), "nexo_turbo_clone_test_${System.nanoTime()}")
    try {
      val spk = FloatArray(VieNeuVoiceStore.SPEAKER_EMB_DIM) { (it % 5) * 0.2f }
      val codes = listOf(IntArray(16) { it * 10 }, IntArray(16) { it * 5 + 1 })
      val saved = VieNeuVoiceStore.saveClonedTurboVoice(
        cloningDir = dir,
        name = "Giọng Turbo Test",
        gender = "Nam",
        speakerEmb = spk,
        codes = codes,
      )
      val listed = VieNeuVoiceStore.listClonedTurboVoices(dir)
      assertEquals(1, listed.size)
      assertEquals(saved.id, listed.first().id)

      val voiceData = VieNeuVoiceStore.loadClonedTurboVoice(dir, "clone_turbo:${saved.id}")
      assertNotNull(voiceData)
      assertEquals("Giọng Turbo Test", voiceData!!.name)
      assertEquals(2, voiceData.codes!!.size)
      assertEquals(spk[3], voiceData.speakerEmb[3], 1e-5f)

      assertTrue(VieNeuVoiceStore.deleteClonedVoice(dir, "clone_turbo_${saved.id}"))
      assertTrue(VieNeuVoiceStore.listClonedTurboVoices(dir).isEmpty())
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun `seaG2pPhonemizer applies Southern and Central dialect rules without corrupting nang tone`() {
    // AUTO and NORTH keep Northern IPA unchanged
    assertEquals("zˈaː1", SeaG2pPhonemizer.applyVietnameseDialect("da", "zˈaː1", VieNeuDialect.AUTO))
    assertEquals("zˈaː1", SeaG2pPhonemizer.applyVietnameseDialect("da", "zˈaː1", VieNeuDialect.NORTH))

    // Initial d/gi -> j, r -> ɹ (South) / ɾ (Central), s -> ʃ, x & đ unchanged
    assertEquals("jˈaː1", SeaG2pPhonemizer.applyVietnameseDialect("da", "zˈaː1", VieNeuDialect.SOUTH))
    assertEquals("jˈɔɜ", SeaG2pPhonemizer.applyVietnameseDialect("gió", "zˈɔɜ", VieNeuDialect.SOUTH))
    assertEquals("ɹˈaː1", SeaG2pPhonemizer.applyVietnameseDialect("ra", "zˈaː1", VieNeuDialect.SOUTH))
    assertEquals("ɾˈaː1", SeaG2pPhonemizer.applyVietnameseDialect("ra", "zˈaː1", VieNeuDialect.CENTRAL))
    assertEquals("ʃˈaːɜŋ", SeaG2pPhonemizer.applyVietnameseDialect("sáng", "sˈaːɜŋ", VieNeuDialect.SOUTH))
    assertEquals("sˈaː1", SeaG2pPhonemizer.applyVietnameseDialect("xa", "sˈaː1", VieNeuDialect.SOUTH))
    assertEquals("ɗˈaː1", SeaG2pPhonemizer.applyVietnameseDialect("đa", "ɗˈaː1", VieNeuDialect.SOUTH))

    // Tone ngã (5) merges into hỏi (4) in Southern/Central, while tone nặng (6) MUST remain 6
    assertEquals("kˈu4", SeaG2pPhonemizer.applyVietnameseDialect("cũ", "kˈu5", VieNeuDialect.SOUTH))
    assertEquals("ŋˈaː4", SeaG2pPhonemizer.applyVietnameseDialect("ngã", "ŋˈaː5", VieNeuDialect.CENTRAL))
    assertEquals("nˈiɛ6m", SeaG2pPhonemizer.applyVietnameseDialect("niệm", "nˈiɛ6m", VieNeuDialect.SOUTH))
    assertEquals("bˈaː6n", SeaG2pPhonemizer.applyVietnameseDialect("bạn", "bˈaː6n", VieNeuDialect.CENTRAL))
  }

  @Test
  fun `vieNeuVoiceStore parses preset regions and persists dialect for Nano and Turbo clones`() {
    assertEquals(VieNeuDialect.SOUTH, VieNeuVoiceStore.parseDialect("Nam"))
    assertEquals(VieNeuDialect.SOUTH, VieNeuVoiceStore.parseDialect("Miền Nam"))
    assertEquals(VieNeuDialect.CENTRAL, VieNeuVoiceStore.parseDialect("Trung"))
    assertEquals(VieNeuDialect.NORTH, VieNeuVoiceStore.parseDialect("Bắc"))
    assertEquals(VieNeuDialect.AUTO, VieNeuVoiceStore.parseDialect(""))

    val loaded = VieNeuVoiceStore.loadTurboPresets(null)
    assertTrue(loaded.voices.values.any { it.region == "Nam" && it.dialect == VieNeuDialect.SOUTH })
    assertTrue(loaded.voices.values.any { it.region == "Trung" && it.dialect == VieNeuDialect.CENTRAL })
    assertTrue(loaded.voices.values.any { it.region == "Bắc" && it.dialect == VieNeuDialect.NORTH })

    val dir = File(System.getProperty("java.io.tmpdir"), "nexo_dialect_store_${System.nanoTime()}")
    try {
      val spk = FloatArray(VieNeuVoiceStore.SPEAKER_EMB_DIM) { 0.1f }
      val style = FloatArray(VieNeuVoiceStore.STYLE_LEN * VieNeuVoiceStore.STYLE_DIM) { 0.05f }
      val nanoSaved = VieNeuVoiceStore.saveClonedVoice(
        cloningDir = dir,
        name = "Giọng Nam Nano",
        gender = "Nữ",
        speakerEmb = spk,
        styleTokens = style,
        dialect = VieNeuDialect.SOUTH,
      )
      val nanoLoaded = VieNeuVoiceStore.loadClonedVoice(dir, "clone:${nanoSaved.id}")
      assertNotNull(nanoLoaded)
      assertEquals(VieNeuDialect.SOUTH, nanoLoaded!!.dialect)

      val turboSaved = VieNeuVoiceStore.saveClonedTurboVoice(
        cloningDir = dir,
        name = "Giọng Trung Turbo",
        gender = "Nam",
        speakerEmb = spk,
        codes = listOf(IntArray(16) { it }),
        refText = "Xin chào miền Trung",
        dialect = VieNeuDialect.CENTRAL,
      )
      val turboLoaded = VieNeuVoiceStore.loadClonedTurboVoice(dir, "clone_turbo:${turboSaved.id}")
      assertNotNull(turboLoaded)
      assertEquals(VieNeuDialect.CENTRAL, turboLoaded!!.dialect)
      assertEquals("Xin chào miền Trung", turboLoaded.refText)
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun `vieNeuAudioDsp timeStretch scales duration proportionally without NaN`() {
    val sr = 24_000
    val wav = FloatArray(sr) { i -> (0.4 * sin(2.0 * PI * 220.0 * i / sr)).toFloat() }

    val unchanged = VieNeuAudioDsp.timeStretch(wav, sr, speed = 1.0f)
    assertEquals(wav.size, unchanged.size)

    val faster = VieNeuAudioDsp.timeStretch(wav, sr, speed = 1.5f)
    assertTrue(faster.all { it.isFinite() })
    assertTrue("Expected faster output shorter than input, got ${faster.size}", faster.size < (wav.size * 0.8f).toInt())

    val slower = VieNeuAudioDsp.timeStretch(wav, sr, speed = 0.75f)
    assertTrue(slower.all { it.isFinite() })
    assertTrue("Expected slower output longer than input, got ${slower.size}", slower.size > (wav.size * 1.15f).toInt())
  }

  @Test
  fun `clonedVoiceTuning presets and updateClonedVoiceTuning persist per voice for Nano and Turbo`() {
    val nanoOrig = ClonedVoiceTuning.forPreset(
      preset = CloneTuningPreset.ORIGINAL_PROSODY,
      engine = EngineType.VIENEU_NANO,
      dialect = VieNeuDialect.AUTO,
    )
    assertEquals(CloneTuningPreset.ORIGINAL_PROSODY, nanoOrig.preset)
    assertEquals(24, nanoOrig.steps)
    assertEquals(3.5f, nanoOrig.cfg, 1e-4f)
    assertEquals(0.0f, nanoOrig.sway, 1e-4f)
    assertEquals(1.0f, nanoOrig.speed, 1e-4f)

    val turboClear = ClonedVoiceTuning.forPreset(
      preset = CloneTuningPreset.CLEAR_STABLE,
      engine = EngineType.VIENEU_TURBO_ONNX,
      dialect = VieNeuDialect.SOUTH,
    )
    assertEquals(CloneTuningPreset.CLEAR_STABLE, turboClear.preset)
    assertEquals(0.45f, turboClear.noiseScale, 1e-4f)
    assertEquals(VieNeuDialect.SOUTH, turboClear.dialect)

    val dir = File(System.getProperty("java.io.tmpdir"), "nexo_tuning_store_${System.nanoTime()}")
    try {
      val spk = FloatArray(VieNeuVoiceStore.SPEAKER_EMB_DIM) { 0.12f }
      val style = FloatArray(VieNeuVoiceStore.STYLE_LEN * VieNeuVoiceStore.STYLE_DIM) { 0.04f }

      val nanoSaved = VieNeuVoiceStore.saveClonedVoice(
        cloningDir = dir,
        name = "Giọng Gốc Nano",
        gender = "Nữ",
        speakerEmb = spk,
        styleTokens = style,
        dialect = VieNeuDialect.AUTO,
        tuning = nanoOrig,
      )
      val nanoUpdated = ClonedVoiceTuning(
        preset = CloneTuningPreset.CUSTOM,
        speed = 1.1f,
        steps = 16,
        cfg = 2.5f,
        sway = -0.25f,
        noiseScale = 0.65f,
        dialect = VieNeuDialect.SOUTH,
      )
      assertTrue(VieNeuVoiceStore.updateClonedVoiceTuning(dir, "clone_${nanoSaved.id}", nanoUpdated))

      val nanoListed = VieNeuVoiceStore.listClonedVoices(dir).first { it.id == nanoSaved.id }
      assertEquals(nanoUpdated, nanoListed.tuning)
      assertEquals("SOUTH", nanoListed.dialect)

      val turboSaved = VieNeuVoiceStore.saveClonedTurboVoice(
        cloningDir = dir,
        name = "Giọng Turbo",
        gender = "Nam",
        speakerEmb = spk,
        codes = listOf(IntArray(16) { it + 1 }),
        dialect = VieNeuDialect.NORTH,
      )
      assertTrue(VieNeuVoiceStore.updateClonedVoiceTuning(dir, "clone_turbo_${turboSaved.id}", turboClear))

      val turboListed = VieNeuVoiceStore.listClonedTurboVoices(dir).first { it.id == turboSaved.id }
      assertEquals(turboClear, turboListed.tuning)
      assertEquals("SOUTH", turboListed.dialect)
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun `vieNeuVoiceStore renames Nano and Turbo cloned voices and rejects blank names`() {
    val dir = File(System.getProperty("java.io.tmpdir"), "nexo_rename_store_${System.nanoTime()}")
    try {
      val spk = FloatArray(VieNeuVoiceStore.SPEAKER_EMB_DIM) { 0.1f }
      val style = FloatArray(VieNeuVoiceStore.STYLE_LEN * VieNeuVoiceStore.STYLE_DIM) { 0.05f }

      val nanoSaved = VieNeuVoiceStore.saveClonedVoice(
        cloningDir = dir,
        name = "Giọng Cũ Nano",
        gender = "Nữ",
        speakerEmb = spk,
        styleTokens = style,
      )
      val turboSaved = VieNeuVoiceStore.saveClonedTurboVoice(
        cloningDir = dir,
        name = "Giọng Cũ Turbo",
        gender = "Nam",
        speakerEmb = spk,
        codes = listOf(IntArray(16) { it }),
      )

      assertFalse(VieNeuVoiceStore.renameClonedVoice(dir, "clone_${nanoSaved.id}", "   "))
      assertTrue(VieNeuVoiceStore.renameClonedVoice(dir, "clone_${nanoSaved.id}", "  MC Thảo Vy  "))
      assertEquals("MC Thảo Vy", VieNeuVoiceStore.loadClonedVoice(dir, "clone:${nanoSaved.id}")!!.name)

      assertTrue(VieNeuVoiceStore.renameClonedVoice(dir, "clone_turbo_${turboSaved.id}", "Podcast Minh Khôi"))
      assertEquals("Podcast Minh Khôi", VieNeuVoiceStore.loadClonedTurboVoice(dir, "clone_turbo:${turboSaved.id}")!!.name)
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun `decodedMonoAudio sliceSeconds trims accurately and ignores invalid windows`() {
    val sr = 1000
    val samples = FloatArray(5000) { it.toFloat() }
    val audio = DecodedMonoAudio(samples = samples, sampleRate = sr)

    val sliced = audio.sliceSeconds(startSec = 1.0f, endSec = 3.5f)
    assertEquals(2500, sliced.samples.size)
    assertEquals(1000f, sliced.samples.first(), 1e-4f)
    assertEquals(3499f, sliced.samples.last(), 1e-4f)

    // Invalid range (end <= start) returns original audio untouched
    val untouched = audio.sliceSeconds(startSec = 3.0f, endSec = 2.0f)
    assertEquals(5000, untouched.samples.size)

    // Out-of-bounds clamp
    val clamped = audio.sliceSeconds(startSec = -1.0f, endSec = 9.0f)
    assertEquals(5000, clamped.samples.size)
  }

  @Test
  fun `clonedVoiceTuning preserves default Turbo sampling and seed when loading legacy JSON`() {
    val legacyJson = """
      {"preset":"BALANCED","speed":1.05,"steps":12,"cfg":2.2,"sway":-0.4,"noiseScale":0.6,"dialect":"SOUTH"}
    """.trimIndent()
    val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
    val decoded = json.decodeFromString(ClonedVoiceTuning.serializer(), legacyJson)

    assertEquals(CloneTuningPreset.BALANCED, decoded.preset)
    assertEquals(1.05f, decoded.speed, 1e-4f)
    assertEquals(VieNeuDialect.SOUTH, decoded.dialect)
    assertEquals(25, decoded.topK)
    assertEquals(0.95f, decoded.topP, 1e-4f)
    assertEquals(1.2f, decoded.repetitionPenalty, 1e-4f)
    assertTrue(decoded.useRefCodes)
    assertEquals(1234L, decoded.seed)
  }

  private fun buildNpyV1Float32(values: FloatArray, shapeTuple: String): ByteArray {
    val rawHeader = "{'descr': '<f4', 'fortran_order': False, 'shape': $shapeTuple, }"
    val padLen = (16 - ((10 + rawHeader.length + 1) % 16)) % 16
    val header = rawHeader + " ".repeat(padLen) + "\n"
    val headerBytes = header.toByteArray(Charsets.ISO_8859_1)
    val bb = ByteBuffer.allocate(10 + headerBytes.size + values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
    bb.put(0x93.toByte())
    bb.put("NUMPY".toByteArray(Charsets.US_ASCII))
    bb.put(1)
    bb.put(0)
    bb.putShort(headerBytes.size.toShort())
    bb.put(headerBytes)
    for (v in values) bb.putFloat(v)
    return bb.array()
  }

  private fun buildNpyV2Float16(halfBits: ShortArray, shapeTuple: String): ByteArray {
    val rawHeader = "{'descr': '<f2', 'fortran_order': False, 'shape': $shapeTuple, }"
    val padLen = (16 - ((12 + rawHeader.length + 1) % 16)) % 16
    val header = rawHeader + " ".repeat(padLen) + "\n"
    val headerBytes = header.toByteArray(Charsets.ISO_8859_1)
    val bb = ByteBuffer.allocate(12 + headerBytes.size + halfBits.size * 2).order(ByteOrder.LITTLE_ENDIAN)
    bb.put(0x93.toByte())
    bb.put("NUMPY".toByteArray(Charsets.US_ASCII))
    bb.put(2)
    bb.put(0)
    bb.putInt(headerBytes.size)
    bb.put(headerBytes)
    for (h in halfBits) bb.putShort(h)
    return bb.array()
  }

  private fun buildSyntheticSeapV2(
    merged: List<Pair<String, String>>,
    common: List<Pair<String, Pair<String, String>>>,
    thEntries: List<Pair<String, String>>,
  ): ByteArray {
    val strings = ArrayList<String>()
    val idOf = LinkedHashMap<String, Int>()
    fun intern(s: String): Int = idOf.getOrPut(s) { strings.size.also { strings.add(s) } }

    val sortedMerged = merged.sortedWith { a, b -> compareUtf8(a.first, b.first) }
      .map { intern(it.first) to intern(it.second) }
    val sortedCommon = common.sortedWith { a, b -> compareUtf8(a.first, b.first) }
      .map { Triple(intern(it.first), intern(it.second.first), intern(it.second.second)) }
    val sortedTh = thEntries.sortedWith { a, b -> compareUtf8(a.first, b.first) }
      .map { intern(it.first) to intern(it.second) }

    val stringTable = ByteArrayOutputStream()
    val offsets = IntArray(strings.size)
    for ((i, s) in strings.withIndex()) {
      offsets[i] = stringTable.size()
      stringTable.write(s.toByteArray(Charsets.UTF_8))
      stringTable.write(0)
    }

    val headerSize = 48
    val stringBase = headerSize
    val stringTableBytes = stringTable.toByteArray()
    val stringOffsetsPos = stringBase + stringTableBytes.size
    val mergedPos = stringOffsetsPos + strings.size * 4
    val commonPos = mergedPos + sortedMerged.size * 8
    val thPos = commonPos + sortedCommon.size * 12
    val sectionsPos = thPos + sortedTh.size * 8
    val totalSize = sectionsPos + 12

    val bb = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
    bb.put("SEAP".toByteArray(Charsets.US_ASCII))
    bb.putInt(2)
    bb.putInt(strings.size)
    bb.putInt(sortedMerged.size)
    bb.putInt(sortedCommon.size)
    bb.putInt(stringOffsetsPos)
    bb.putInt(mergedPos)
    bb.putInt(commonPos)
    bb.putInt(1) // section_count
    bb.putInt(sectionsPos)
    bb.putInt(0)
    bb.putInt(0)

    bb.put(stringTableBytes)
    for (off in offsets) bb.putInt(off)
    for ((w, p) in sortedMerged) {
      bb.putInt(w)
      bb.putInt(p)
    }
    for ((w, vi, en) in sortedCommon) {
      bb.putInt(w)
      bb.putInt(vi)
      bb.putInt(en)
    }
    for ((w, p) in sortedTh) {
      bb.putInt(w)
      bb.putInt(p)
    }
    bb.putInt(SeapPhonemeDict.SECTION_TH)
    bb.putInt(sortedTh.size)
    bb.putInt(thPos)

    return bb.array()
  }

  private fun compareUtf8(a: String, b: String): Int {
    val ab = a.toByteArray(Charsets.UTF_8)
    val bb = b.toByteArray(Charsets.UTF_8)
    val min = minOf(ab.size, bb.size)
    for (i in 0 until min) {
      val d = (ab[i].toInt() and 0xFF) - (bb[i].toInt() and 0xFF)
      if (d != 0) return d
    }
    return ab.size - bb.size
  }
}
