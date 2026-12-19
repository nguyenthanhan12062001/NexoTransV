package com.nexo.tts.core.data

import com.nexo.tts.core.model.EngineType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogTest {

  @Test
  fun `kokoro v1_0 exposes all 53 verified speakers 0 to 52`() {
    val kokoro = ModelCatalog.offlineModels.first { it.engine == EngineType.KOKORO }
    assertEquals(52, kokoro.maxSpeakerId)
    assertEquals(53, kokoro.defaultVoices.size)
    assertEquals((0..52).toList(), kokoro.defaultVoices.map { it.speakerId }.sorted())
    assertEquals(53, kokoro.defaultVoices.map { it.id }.distinct().size)
  }

  @Test
  fun `piper vivos provides expanded quick presets across 0 to 64`() {
    val piper = ModelCatalog.offlineModels.first { it.id == "piper-vi-vivos-x-low" }
    assertEquals(64, piper.maxSpeakerId)
    assertTrue(piper.defaultVoices.size >= 12)
    assertTrue(piper.defaultVoices.all { it.speakerId in 0..64 })
  }

  @Test
  fun `vieneu gguf and turbo models advertise voice cloning support`() {
    val ggufModels = ModelCatalog.offlineModels.filter { it.engine == EngineType.VIENEU_TURBO }
    assertTrue(ggufModels.isNotEmpty())
    assertTrue(ggufModels.all { it.supportsVoiceCloning })
    val turboOnnx = ModelCatalog.offlineModels.first { it.engine == EngineType.VIENEU_TURBO_ONNX }
    assertTrue(turboOnnx.supportsVoiceCloning)
  }

  @Test
  fun `online voices are marked as Beta`() {
    assertTrue(ModelCatalog.onlineVoices.isNotEmpty())
    assertTrue(
      ModelCatalog.onlineVoices.all { voice ->
        voice.styleTag.contains("Beta", ignoreCase = true) ||
          voice.languageLabel.contains("Beta", ignoreCase = true)
      },
    )
  }
}
