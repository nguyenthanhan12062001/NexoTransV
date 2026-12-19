package com.nexo.transvideo.core.speech.vieneu

import java.io.File
import java.util.UUID
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlin.math.roundToLong

data class VieNeuVoiceData(
  val name: String,
  val gender: String,
  val description: String,
  val speakerEmb: FloatArray, // [192]
  val styleTokens: FloatArray, // [50 * 256]
  val dialect: VieNeuDialect = VieNeuDialect.AUTO,
)

data class VieNeuTurboVoiceData(
  val name: String,
  val gender: String,
  val description: String,
  val region: String = "",
  val featuredRank: Int? = null,
  val aliases: List<String> = emptyList(),
  val speakerEmb: FloatArray, // [192]
  val codes: List<IntArray>?, // [T, 16]
  val refText: String = "",
  val dialect: VieNeuDialect = VieNeuDialect.AUTO,
)

@Serializable
data class ClonedVoiceRecord(
  val id: String,
  val name: String,
  val gender: String,
  val description: String = "",
  val createdAtEpochMs: Long = 0L,
  val speakerEmb: List<Float>,
  val styleTokens: List<Float>,
  val dialect: String = "AUTO",
  val tuning: ClonedVoiceTuning? = null,
)

@Serializable
data class ClonedTurboVoiceRecord(
  val id: String,
  val name: String,
  val gender: String,
  val description: String = "",
  val createdAtEpochMs: Long = 0L,
  val speakerEmb: List<Float>,
  val codes: List<List<Int>> = emptyList(),
  @SerialName("ref_text") val refText: String = "",
  val dialect: String = "AUTO",
  val tuning: ClonedVoiceTuning? = null,
)

@Serializable
private data class VoicesJsonRoot(
  @SerialName("default_voice") val defaultVoice: String? = null,
  val presets: Map<String, VoicesJsonPreset> = emptyMap(),
)

@Serializable
private data class VoicesJsonPreset(
  val description: String = "",
  val gender: String = "",
  val region: String? = null,
  val featured: Int? = null,
  val aliases: List<String> = emptyList(),
  @SerialName("ref_seconds") val refSeconds: Float = 5.0f,
  @SerialName("speaker_emb") val speakerEmb: List<Float> = emptyList(),
  val style: List<List<Float>> = emptyList(),
  val codes: List<List<Int>>? = null,
)

@Serializable
private data class TurboVoicesJsonRoot(
  @SerialName("default_voice") val defaultVoice: String? = null,
  val presets: Map<String, TurboVoicesJsonPreset> = emptyMap(),
)

@Serializable
private data class TurboVoicesJsonPreset(
  val description: String = "",
  val gender: String = "",
  val region: String = "",
  val featured: Int? = null,
  val aliases: List<String> = emptyList(),
  @SerialName("ref_seconds") val refSeconds: Float = 5.0f,
  @SerialName("speaker_emb") val speakerEmb: List<Float> = emptyList(),
  val style: JsonElement? = null,
  val codes: List<List<Int>>? = null,
)

data class LoadedTurboVoices(
  val defaultVoice: String?,
  val voices: Map<String, VieNeuTurboVoiceData>,
  val aliases: Map<String, String>,
) {
  fun resolveName(name: String?): String? {
    if (name.isNullOrBlank()) return null
    if (voices.containsKey(name)) return name
    val target = aliases[name]
    if (target != null && voices.containsKey(target)) return target
    val trimmed = name.trim()
    if (voices.containsKey(trimmed)) return trimmed
    val trimmedAlias = aliases[trimmed]
    if (trimmedAlias != null && voices.containsKey(trimmedAlias)) return trimmedAlias
    voices.keys.firstOrNull { it.equals(trimmed, ignoreCase = true) }?.let { return it }
    val ciAlias = aliases.entries.firstOrNull { it.key.equals(trimmed, ignoreCase = true) }?.value
    return if (ciAlias != null && voices.containsKey(ciAlias)) ciAlias else null
  }

  fun sortedEntries(): List<VieNeuTurboVoiceData> =
    voices.values.sortedWith(
      compareBy<VieNeuTurboVoiceData> { it.featuredRank == null }
        .thenBy { it.featuredRank ?: 0 },
    )
}

object VieNeuVoiceStore {
  private val json = Json { ignoreUnknownKeys = true }
  const val SPEAKER_EMB_DIM = 192
  const val STYLE_LEN = 50
  const val STYLE_DIM = 256
  const val CLONE_FILE_SUFFIX = ".nexo_voice.json"
  const val TURBO_CLONE_FILE_SUFFIX = ".nexo_turbo_voice.json"
  private const val BUNDLED_TURBO_VOICES_RESOURCE = "vieneu/voices_v3_turbo.json"
  private const val BUNDLED_NANO_VOICES_RESOURCE = "vieneu/voices_v3_nano.json"

  fun loadPresets(voicesJsonFile: File): Pair<String?, Map<String, VieNeuVoiceData>> {
    if (!voicesJsonFile.isFile) return null to emptyMap()
    val parsed = json.decodeFromString<VoicesJsonRoot>(voicesJsonFile.readText(Charsets.UTF_8))
    val out = linkedMapOf<String, VieNeuVoiceData>()
    ingestNanoRoot(parsed, out)
    return parsed.defaultVoice to out
  }

  /**
   * Loads curated v3 Nano preset voices from [voicesJsonFile] overlaid on the bundled
   * `voices_v3_nano.json` resource (11 presets with 192-d speaker embeddings and 50x256 style tokens).
   */
  fun loadNanoPresets(voicesJsonFile: File? = null): Pair<String?, Map<String, VieNeuVoiceData>> {
    val merged = linkedMapOf<String, VieNeuVoiceData>()
    var defaultVoice: String? = null

    val stream = openBundledResource(BUNDLED_NANO_VOICES_RESOURCE)
    stream?.use { s ->
      val raw = s.bufferedReader(Charsets.UTF_8).readText()
      runCatching { json.decodeFromString<VoicesJsonRoot>(raw) }.getOrNull()?.let { root ->
        ingestNanoRoot(root, merged)
        if (!root.defaultVoice.isNullOrBlank() && merged.containsKey(root.defaultVoice)) {
          defaultVoice = root.defaultVoice
        }
      }
    }

    if (voicesJsonFile != null && voicesJsonFile.isFile && voicesJsonFile.length() > 0L) {
      runCatching {
        json.decodeFromString<VoicesJsonRoot>(voicesJsonFile.readText(Charsets.UTF_8))
      }.getOrNull()?.let { root ->
        ingestNanoRoot(root, merged)
        if (!root.defaultVoice.isNullOrBlank() && merged.containsKey(root.defaultVoice)) {
          defaultVoice = root.defaultVoice
        }
      }
    }

    if (defaultVoice == null) {
      defaultVoice = merged.keys.firstOrNull()
    }
    return defaultVoice to merged
  }

  fun resolveNanoVoiceName(voices: Map<String, VieNeuVoiceData>, name: String?): String? {
    if (name.isNullOrBlank()) return null
    if (voices.containsKey(name)) return name
    val trimmed = name.trim()
    if (voices.containsKey(trimmed)) return trimmed
    return voices.keys.firstOrNull { it.equals(trimmed, ignoreCase = true) }
  }

  /**
   * Extracts region token from Nano descriptions like `"Nam · Bắc · Phong cách tự nhiên"`
   * without confusing gender `"Nam"` (first token) with Southern region `"Nam"` (second token).
   */
  fun extractRegionFromDescription(description: String): String {
    val parts = description.split("·").map { it.trim() }.filter { it.isNotEmpty() }
    if (parts.size < 2) return ""
    val candidate = parts[1].lowercase()
    return when {
      candidate.contains("bắc") || candidate.contains("bac") || candidate.contains("north") -> "Bắc"
      candidate.contains("trung") || candidate.contains("central") -> "Trung"
      candidate.contains("nam") || candidate.contains("south") -> "Nam"
      else -> ""
    }
  }

  private fun ingestNanoRoot(root: VoicesJsonRoot, out: MutableMap<String, VieNeuVoiceData>) {
    for ((name, p) in root.presets) {
      if (p.speakerEmb.size != SPEAKER_EMB_DIM || p.style.size != STYLE_LEN) continue
      val flatStyle = FloatArray(STYLE_LEN * STYLE_DIM)
      var ok = true
      for (r in 0 until STYLE_LEN) {
        val row = p.style[r]
        if (row.size != STYLE_DIM) {
          ok = false
          break
        }
        val base = r * STYLE_DIM
        for (c in 0 until STYLE_DIM) {
          flatStyle[base + c] = row[c]
        }
      }
      if (!ok) continue
      val resolvedRegion = p.region?.takeIf { it.isNotBlank() }
        ?: extractRegionFromDescription(p.description)
      out[name] = VieNeuVoiceData(
        name = name,
        gender = p.gender,
        description = p.description,
        speakerEmb = p.speakerEmb.toFloatArray(),
        styleTokens = flatStyle,
        dialect = parseDialect(resolvedRegion),
      )
    }
  }

  private fun openBundledResource(resourcePath: String) =
    VieNeuVoiceStore::class.java.classLoader
      ?.getResourceAsStream(resourcePath)
      ?: listOf(
        File("src/main/resources/$resourcePath"),
        File("core/speech/src/main/resources/$resourcePath"),
        File("/app/applet/core/speech/src/main/resources/$resourcePath"),
        File("src/test/resources/$resourcePath"),
        File("core/speech/src/test/resources/$resourcePath"),
        File(resourcePath),
      ).firstOrNull { it.isFile }?.inputStream()

  /**
   * Loads curated v3 Turbo preset voices from [voicesJsonFile] overlaid on the bundled
   * `voices_v3_turbo.json` resource (so all 25 presets work out of the box, and any custom
   * model-shipped `voices_v3_turbo.json` adds/overrides entries and default voice).
   */
  fun loadTurboPresets(voicesJsonFile: File? = null): LoadedTurboVoices {
    val merged = linkedMapOf<String, VieNeuTurboVoiceData>()
    val aliasMap = linkedMapOf<String, String>()
    var defaultVoice: String? = null

    fun ingest(root: TurboVoicesJsonRoot) {
      for ((name, p) in root.presets) {
        if (p.speakerEmb.size != SPEAKER_EMB_DIM) continue
        val rawCodes = p.codes?.map { row -> row.toIntArray() }
        val cleanCodes = VieNeuTurboUtils.stripEncoderPadFrame(rawCodes)
        val featuredRank = p.featured?.takeIf { it > 0 }
        merged[name] = VieNeuTurboVoiceData(
          name = name,
          gender = p.gender,
          description = p.description,
          region = p.region,
          featuredRank = featuredRank,
          aliases = p.aliases,
          speakerEmb = p.speakerEmb.toFloatArray(),
          codes = cleanCodes,
          dialect = parseDialect(p.region),
        )
        for (alias in p.aliases) {
          if (alias.isNotBlank() && alias != name) {
            aliasMap[alias] = name
          }
        }
      }
      if (!root.defaultVoice.isNullOrBlank() && merged.containsKey(root.defaultVoice)) {
        defaultVoice = root.defaultVoice
      }
    }

    val stream = VieNeuVoiceStore::class.java.classLoader
      ?.getResourceAsStream(BUNDLED_TURBO_VOICES_RESOURCE)
      ?: run {
        listOf(
          File("src/main/resources/$BUNDLED_TURBO_VOICES_RESOURCE"),
          File("core/speech/src/main/resources/$BUNDLED_TURBO_VOICES_RESOURCE"),
          File("/app/applet/core/speech/src/main/resources/$BUNDLED_TURBO_VOICES_RESOURCE"),
          File("src/test/resources/$BUNDLED_TURBO_VOICES_RESOURCE"),
          File("core/speech/src/test/resources/$BUNDLED_TURBO_VOICES_RESOURCE"),
          File("$BUNDLED_TURBO_VOICES_RESOURCE"),
        ).firstOrNull { it.isFile }?.inputStream()
      }

    stream?.use { s ->
      val raw = s.bufferedReader(Charsets.UTF_8).readText()
      runCatching { json.decodeFromString<TurboVoicesJsonRoot>(raw) }.getOrNull()?.let(::ingest)
    }

    if (voicesJsonFile != null && voicesJsonFile.isFile && voicesJsonFile.length() > 0L) {
      runCatching {
        json.decodeFromString<TurboVoicesJsonRoot>(voicesJsonFile.readText(Charsets.UTF_8))
      }.getOrNull()?.let(::ingest)
    }

    if (defaultVoice == null) {
      defaultVoice = merged.keys.firstOrNull()
    }
    return LoadedTurboVoices(
      defaultVoice = defaultVoice,
      voices = merged,
      aliases = aliasMap,
    )
  }

  fun saveClonedVoice(
    cloningDir: File,
    name: String,
    gender: String,
    speakerEmb: FloatArray,
    styleTokens: FloatArray,
    description: String = "Voice Cloning · Offline",
    dialect: VieNeuDialect = VieNeuDialect.AUTO,
    tuning: ClonedVoiceTuning? = null,
  ): ClonedVoiceRecord {
    require(speakerEmb.size == SPEAKER_EMB_DIM) { "Expected 192 speaker embedding floats" }
    require(styleTokens.size == STYLE_LEN * STYLE_DIM) { "Expected 50x256 style tokens" }
    cloningDir.mkdirs()
    val id = UUID.randomUUID().toString().replace("-", "").take(10)
    val effectiveDialect = tuning?.dialect ?: dialect
    val record = ClonedVoiceRecord(
      id = id,
      name = name.trim(),
      gender = gender.ifBlank { "Đa dạng" },
      description = description,
      createdAtEpochMs = System.currentTimeMillis(),
      speakerEmb = speakerEmb.map { ((it * 1_000_000.0).roundToLong() / 1_000_000.0).toFloat() },
      styleTokens = styleTokens.map { ((it * 100_000.0).roundToLong() / 100_000.0).toFloat() },
      dialect = effectiveDialect.name,
      tuning = tuning?.copy(dialect = effectiveDialect),
    )
    val file = File(cloningDir, "$id$CLONE_FILE_SUFFIX")
    file.writeText(json.encodeToString(record), Charsets.UTF_8)
    return record
  }

  fun saveClonedTurboVoice(
    cloningDir: File,
    name: String,
    gender: String,
    speakerEmb: FloatArray,
    codes: List<IntArray>,
    description: String = "Turbo 48kHz · Voice Cloning",
    refText: String = "",
    dialect: VieNeuDialect = VieNeuDialect.AUTO,
    tuning: ClonedVoiceTuning? = null,
  ): ClonedTurboVoiceRecord {
    require(speakerEmb.size == SPEAKER_EMB_DIM) { "Expected 192 speaker embedding floats" }
    cloningDir.mkdirs()
    val id = UUID.randomUUID().toString().replace("-", "").take(10)
    val effectiveDialect = tuning?.dialect ?: dialect
    val record = ClonedTurboVoiceRecord(
      id = id,
      name = name.trim(),
      gender = gender.ifBlank { "Đa dạng" },
      description = description,
      createdAtEpochMs = System.currentTimeMillis(),
      speakerEmb = speakerEmb.map { ((it * 1_000_000.0).roundToLong() / 1_000_000.0).toFloat() },
      codes = codes.map { it.toList() },
      refText = refText.trim(),
      dialect = effectiveDialect.name,
      tuning = tuning?.copy(dialect = effectiveDialect),
    )
    val file = File(cloningDir, "$id$TURBO_CLONE_FILE_SUFFIX")
    file.writeText(json.encodeToString(record), Charsets.UTF_8)
    return record
  }

  fun parseDialect(raw: String?): VieNeuDialect {
    val clean = raw?.trim()?.uppercase().orEmpty()
    return VieNeuDialect.entries.firstOrNull { it.name == clean } ?: when {
      clean == "BẮC" || clean == "BAC" || clean == "NORTHERN" || clean.contains("MIỀN BẮC") || clean.contains("MIEN BAC") -> VieNeuDialect.NORTH
      clean == "TRUNG" || clean == "CENTRAL" || clean.contains("MIỀN TRUNG") || clean.contains("MIEN TRUNG") -> VieNeuDialect.CENTRAL
      clean == "NAM" || clean == "SOUTHERN" || clean.contains("MIỀN NAM") || clean.contains("MIEN NAM") -> VieNeuDialect.SOUTH
      else -> VieNeuDialect.AUTO
    }
  }

  fun resolveTurboCloneFile(cloningDir: File, idOrPath: String): File {
    if (idOrPath.endsWith(TURBO_CLONE_FILE_SUFFIX) && File(idOrPath).isFile) {
      return File(idOrPath)
    }
    val cleanId = idOrPath
      .removePrefix("clone_turbo:")
      .removePrefix("clone_turbo_")
      .removePrefix("clone:")
      .removePrefix("clone_")
    return File(cloningDir, "$cleanId$TURBO_CLONE_FILE_SUFFIX")
  }

  fun listClonedVoices(cloningDir: File): List<ClonedVoiceRecord> {
    if (!cloningDir.isDirectory) return emptyList()
    return cloningDir.listFiles()
      ?.filter { it.isFile && it.name.endsWith(CLONE_FILE_SUFFIX) }
      ?.mapNotNull { file ->
        runCatching { json.decodeFromString<ClonedVoiceRecord>(file.readText(Charsets.UTF_8)) }.getOrNull()
      }
      ?.filter { it.speakerEmb.size == SPEAKER_EMB_DIM && it.styleTokens.size == STYLE_LEN * STYLE_DIM }
      ?.sortedByDescending { it.createdAtEpochMs }
      ?: emptyList()
  }

  fun listClonedTurboVoices(cloningDir: File): List<ClonedTurboVoiceRecord> {
    if (!cloningDir.isDirectory) return emptyList()
    return cloningDir.listFiles()
      ?.filter { it.isFile && it.name.endsWith(TURBO_CLONE_FILE_SUFFIX) }
      ?.mapNotNull { file ->
        runCatching { json.decodeFromString<ClonedTurboVoiceRecord>(file.readText(Charsets.UTF_8)) }.getOrNull()
      }
      ?.filter { it.speakerEmb.size == SPEAKER_EMB_DIM }
      ?.sortedByDescending { it.createdAtEpochMs }
      ?: emptyList()
  }

  fun loadClonedVoice(cloningDir: File, idOrPath: String): VieNeuVoiceData? {
    val file = if (idOrPath.endsWith(CLONE_FILE_SUFFIX) && File(idOrPath).isFile) {
      File(idOrPath)
    } else {
      val cleanId = idOrPath.removePrefix("clone:").removePrefix("clone_")
      File(cloningDir, "$cleanId$CLONE_FILE_SUFFIX")
    }
    if (!file.isFile) return null
    val rec = runCatching { json.decodeFromString<ClonedVoiceRecord>(file.readText(Charsets.UTF_8)) }.getOrNull()
      ?: return null
    if (rec.speakerEmb.size != SPEAKER_EMB_DIM || rec.styleTokens.size != STYLE_LEN * STYLE_DIM) return null
    return VieNeuVoiceData(
      name = rec.name,
      gender = rec.gender,
      description = rec.description,
      speakerEmb = rec.speakerEmb.toFloatArray(),
      styleTokens = rec.styleTokens.toFloatArray(),
      dialect = parseDialect(rec.dialect),
    )
  }

  fun loadClonedTurboVoice(cloningDir: File, idOrPath: String): VieNeuTurboVoiceData? {
    val file = resolveTurboCloneFile(cloningDir, idOrPath)
    if (!file.isFile) return null
    val rec = runCatching { json.decodeFromString<ClonedTurboVoiceRecord>(file.readText(Charsets.UTF_8)) }.getOrNull()
      ?: return null
    if (rec.speakerEmb.size != SPEAKER_EMB_DIM) return null
    val codes = rec.codes.takeIf { it.isNotEmpty() }?.map { it.toIntArray() }
    val parsedDialect = parseDialect(rec.dialect)
    return VieNeuTurboVoiceData(
      name = rec.name,
      gender = rec.gender,
      description = rec.description,
      region = when (parsedDialect) {
        VieNeuDialect.NORTH -> "Bắc"
        VieNeuDialect.CENTRAL -> "Trung"
        VieNeuDialect.SOUTH -> "Nam"
        VieNeuDialect.AUTO -> ""
      },
      speakerEmb = rec.speakerEmb.toFloatArray(),
      codes = VieNeuTurboUtils.stripEncoderPadFrame(codes),
      refText = rec.refText,
      dialect = parsedDialect,
    )
  }

  fun updateClonedVoiceTuning(
    cloningDir: File,
    id: String,
    tuning: ClonedVoiceTuning,
  ): Boolean {
    val cleanId = id
      .removePrefix("clone_turbo:")
      .removePrefix("clone_turbo_")
      .removePrefix("clone:")
      .removePrefix("clone_")

    val nanoFile = File(cloningDir, "$cleanId$CLONE_FILE_SUFFIX")
    if (nanoFile.isFile) {
      val rec = runCatching { json.decodeFromString<ClonedVoiceRecord>(nanoFile.readText(Charsets.UTF_8)) }.getOrNull()
        ?: return false
      val updated = rec.copy(
        dialect = tuning.dialect.name,
        tuning = tuning,
      )
      nanoFile.writeText(json.encodeToString(updated), Charsets.UTF_8)
      return true
    }

    val turboFile = File(cloningDir, "$cleanId$TURBO_CLONE_FILE_SUFFIX")
    if (turboFile.isFile) {
      val rec = runCatching { json.decodeFromString<ClonedTurboVoiceRecord>(turboFile.readText(Charsets.UTF_8)) }.getOrNull()
        ?: return false
      val updated = rec.copy(
        dialect = tuning.dialect.name,
        tuning = tuning,
      )
      turboFile.writeText(json.encodeToString(updated), Charsets.UTF_8)
      return true
    }

    return false
  }

  fun renameClonedVoice(
    cloningDir: File,
    id: String,
    newName: String,
  ): Boolean {
    val trimmed = newName.trim()
    if (trimmed.isEmpty()) return false
    val cleanId = id
      .removePrefix("clone_turbo:")
      .removePrefix("clone_turbo_")
      .removePrefix("clone:")
      .removePrefix("clone_")

    val nanoFile = File(cloningDir, "$cleanId$CLONE_FILE_SUFFIX")
    if (nanoFile.isFile) {
      val rec = runCatching { json.decodeFromString<ClonedVoiceRecord>(nanoFile.readText(Charsets.UTF_8)) }.getOrNull()
        ?: return false
      val updated = rec.copy(name = trimmed)
      nanoFile.writeText(json.encodeToString(updated), Charsets.UTF_8)
      return true
    }

    val turboFile = File(cloningDir, "$cleanId$TURBO_CLONE_FILE_SUFFIX")
    if (turboFile.isFile) {
      val rec = runCatching { json.decodeFromString<ClonedTurboVoiceRecord>(turboFile.readText(Charsets.UTF_8)) }.getOrNull()
        ?: return false
      val updated = rec.copy(name = trimmed)
      turboFile.writeText(json.encodeToString(updated), Charsets.UTF_8)
      return true
    }

    return false
  }

  fun findClonedVoiceFile(cloningDir: File, id: String): File? {
    val cleanId = id
      .removePrefix("clone_turbo:")
      .removePrefix("clone_turbo_")
      .removePrefix("clone:")
      .removePrefix("clone_")
    val nanoFile = File(cloningDir, "$cleanId$CLONE_FILE_SUFFIX")
    if (nanoFile.isFile) return nanoFile
    val turboFile = File(cloningDir, "$cleanId$TURBO_CLONE_FILE_SUFFIX")
    if (turboFile.isFile) return turboFile
    return null
  }

  /**
   * Imports a backed-up `.nexo_voice.json` (Nano) or `.nexo_turbo_voice.json` (Turbo) file.
   * Returns Pair(importedVoiceName, isTurbo).
   */
  fun importClonedVoiceJson(cloningDir: File, rawJson: String): Result<Pair<String, Boolean>> = runCatching {
    val text = rawJson.trim()
    require(text.isNotEmpty()) { "Tệp sao lưu giọng trống." }
    cloningDir.mkdirs()

    val nanoCandidate = runCatching { json.decodeFromString<ClonedVoiceRecord>(text) }.getOrNull()
    if (
      nanoCandidate != null &&
      nanoCandidate.speakerEmb.size == SPEAKER_EMB_DIM &&
      nanoCandidate.styleTokens.size == STYLE_LEN * STYLE_DIM
    ) {
      val cleanId = nanoCandidate.id.trim().takeIf {
        it.isNotEmpty() && !File(cloningDir, "$it$CLONE_FILE_SUFFIX").exists()
      } ?: UUID.randomUUID().toString().replace("-", "").take(10)
      val cleanName = nanoCandidate.name.trim().ifBlank { "Giọng nhập ($cleanId)" }
      val saved = nanoCandidate.copy(
        id = cleanId,
        name = cleanName,
        createdAtEpochMs = System.currentTimeMillis(),
      )
      File(cloningDir, "$cleanId$CLONE_FILE_SUFFIX").writeText(json.encodeToString(saved), Charsets.UTF_8)
      return@runCatching cleanName to false
    }

    val turboCandidate = runCatching { json.decodeFromString<ClonedTurboVoiceRecord>(text) }.getOrNull()
    if (turboCandidate != null && turboCandidate.speakerEmb.size == SPEAKER_EMB_DIM) {
      val cleanId = turboCandidate.id.trim().takeIf {
        it.isNotEmpty() && !File(cloningDir, "$it$TURBO_CLONE_FILE_SUFFIX").exists()
      } ?: UUID.randomUUID().toString().replace("-", "").take(10)
      val cleanName = turboCandidate.name.trim().ifBlank { "Giọng Turbo nhập ($cleanId)" }
      val saved = turboCandidate.copy(
        id = cleanId,
        name = cleanName,
        createdAtEpochMs = System.currentTimeMillis(),
      )
      File(cloningDir, "$cleanId$TURBO_CLONE_FILE_SUFFIX").writeText(json.encodeToString(saved), Charsets.UTF_8)
      return@runCatching cleanName to true
    }

    error("Tệp không đúng định dạng sao lưu giọng NexoTTS (.nexo_voice.json / .nexo_turbo_voice.json).")
  }

  /**
   * Computes an L2-normalized centroid embedding across multiple voice reference samples
   * for improved speaker stability and timbre fidelity.
   */
  fun averageEmbeddings(embeddings: List<FloatArray>): FloatArray {
    require(embeddings.isNotEmpty()) { "At least one speaker embedding is required." }
    if (embeddings.size == 1) return embeddings.first().copyOf()
    val dim = embeddings.first().size
    val acc = DoubleArray(dim)
    var validCount = 0
    for (emb in embeddings) {
      if (emb.size != dim) continue
      var normSq = 0.0
      for (v in emb) normSq += v.toDouble() * v.toDouble()
      val norm = kotlin.math.sqrt(normSq).takeIf { it > 1e-8 } ?: 1.0
      for (i in 0 until dim) {
        acc[i] += emb[i].toDouble() / norm
      }
      validCount++
    }
    if (validCount == 0) return embeddings.first().copyOf()
    var outNormSq = 0.0
    for (i in 0 until dim) {
      acc[i] /= validCount.toDouble()
      outNormSq += acc[i] * acc[i]
    }
    val outNorm = kotlin.math.sqrt(outNormSq).takeIf { it > 1e-8 } ?: 1.0
    return FloatArray(dim) { i -> (acc[i] / outNorm).toFloat() }
  }

  fun deleteClonedVoice(cloningDir: File, id: String): Boolean {
    val cleanId = id
      .removePrefix("clone_turbo:")
      .removePrefix("clone_turbo_")
      .removePrefix("clone:")
      .removePrefix("clone_")
    val nanoDeleted = File(cloningDir, "$cleanId$CLONE_FILE_SUFFIX").delete()
    val turboDeleted = File(cloningDir, "$cleanId$TURBO_CLONE_FILE_SUFFIX").delete()
    return nanoDeleted || turboDeleted
  }
}
