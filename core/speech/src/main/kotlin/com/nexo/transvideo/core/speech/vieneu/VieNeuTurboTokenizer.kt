package com.nexo.transvideo.core.speech.vieneu

import java.io.File
import java.io.InputStream
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Torch-free Kotlin implementation of the HuggingFace `tokenizers` BPE + ByteLevel + NFC +
 * Isolated Split pipeline used by `VieNeu-TTS-v3-Turbo` (`tokenizer.json`).
 */
class VieNeuTurboTokenizer private constructor(
  private val vocab: Map<String, Int>,
  private val bpeRanks: Map<Pair<String, String>, Int>,
  private val addedTokens: Map<String, Int>,
  private val splitPattern: Pattern,
  private val unkId: Int,
) {
  private val addedTokenPattern: Pattern? = if (addedTokens.isEmpty()) {
    null
  } else {
    val alts = addedTokens.keys
      .sortedByDescending { it.length }
      .joinToString("|") { Pattern.quote(it) }
    Pattern.compile(alts)
  }

  private val bpeCache = ConcurrentHashMap<String, List<String>>()

  /**
   * Encodes [text] into token IDs (`add_special_tokens = false` behavior).
   */
  fun encode(text: String): IntArray {
    if (text.isEmpty()) return IntArray(0)
    val out = ArrayList<Int>(text.length)

    val pat = addedTokenPattern
    if (pat == null) {
      encodeUnmatchedSpan(text, out)
      return out.toIntArray()
    }

    val m = pat.matcher(text)
    var pos = 0
    while (m.find()) {
      if (m.start() > pos) {
        encodeUnmatchedSpan(text.substring(pos, m.start()), out)
      }
      val tok = m.group()
      val addedId = addedTokens[tok]
      if (addedId != null) {
        out.add(addedId)
      } else {
        encodeUnmatchedSpan(tok, out)
      }
      pos = m.end()
    }
    if (pos < text.length) {
      encodeUnmatchedSpan(text.substring(pos), out)
    }
    return out.toIntArray()
  }

  private fun encodeUnmatchedSpan(rawSpan: String, out: MutableList<Int>) {
    if (rawSpan.isEmpty()) return
    val normalized = Normalizer.normalize(rawSpan, Normalizer.Form.NFC)
    val matcher = splitPattern.matcher(normalized)
    var lastEnd = 0
    while (matcher.find()) {
      if (matcher.start() > lastEnd) {
        encodePiece(normalized.substring(lastEnd, matcher.start()), out)
      }
      encodePiece(matcher.group(), out)
      lastEnd = matcher.end()
    }
    if (lastEnd < normalized.length) {
      encodePiece(normalized.substring(lastEnd), out)
    }
  }

  private fun encodePiece(piece: String, out: MutableList<Int>) {
    if (piece.isEmpty()) return
    val byteEncoded = toByteLevel(piece)
    val bpeTokens = bpe(byteEncoded)
    for (tok in bpeTokens) {
      out.add(vocab[tok] ?: unkId)
    }
  }

  private fun bpe(token: String): List<String> {
    if (token.isEmpty()) return emptyList()
    bpeCache[token]?.let { return it }

    val word = ArrayList<String>(token.length)
    for (i in token.indices) {
      word.add(token[i].toString())
    }
    if (word.size <= 1) {
      val single = word.toList()
      if (bpeCache.size < MAX_CACHE_SIZE) bpeCache[token] = single
      return single
    }

    var current: List<String> = word
    while (current.size > 1) {
      var bestRank = Int.MAX_VALUE
      var bestFirst = ""
      var bestSecond = ""
      for (i in 0 until current.size - 1) {
        val rank = bpeRanks[current[i] to current[i + 1]]
        if (rank != null && rank < bestRank) {
          bestRank = rank
          bestFirst = current[i]
          bestSecond = current[i + 1]
        }
      }
      if (bestRank == Int.MAX_VALUE) break

      val next = ArrayList<String>(current.size)
      var i = 0
      while (i < current.size) {
        if (i < current.size - 1 && current[i] == bestFirst && current[i + 1] == bestSecond) {
          next.add(bestFirst + bestSecond)
          i += 2
        } else {
          next.add(current[i])
          i += 1
        }
      }
      current = next
    }

    if (bpeCache.size < MAX_CACHE_SIZE) bpeCache[token] = current
    return current
  }

  companion object {
    private const val MAX_CACHE_SIZE = 4096
    private const val DEFAULT_SPLIT_REGEX =
      "(?i:'s|'t|'re|'ve|'m|'ll|'d)|[^\\r\\n\\p{L}\\p{N}]?\\p{L}+|\\p{N}| ?[^\\s\\p{L}\\p{N}]+[\\r\\n]*|\\s*[\\r\\n]+|\\s+(?!\\S)|\\s+"
    private const val BUNDLED_RESOURCE = "vieneu/tokenizer_v3_turbo.json"

    private val json = Json { ignoreUnknownKeys = true }

    // GPT-2 bytes_to_unicode() mapping used by HuggingFace ByteLevel pre-tokenizer
    private val BYTE_TO_CHAR: CharArray = CharArray(256).also { table ->
      val direct = BooleanArray(256)
      for (b in 33..126) direct[b] = true
      for (b in 161..172) direct[b] = true
      for (b in 174..255) direct[b] = true
      var extra = 0
      for (b in 0..255) {
        if (direct[b]) {
          table[b] = b.toChar()
        } else {
          table[b] = (256 + extra).toChar()
          extra++
        }
      }
    }

    internal fun toByteLevel(text: String): String {
      val bytes = text.toByteArray(Charsets.UTF_8)
      val sb = StringBuilder(bytes.size)
      for (b in bytes) {
        sb.append(BYTE_TO_CHAR[b.toInt() and 0xFF])
      }
      return sb.toString()
    }

    fun fromFileOrBundled(tokenizerFile: File?): VieNeuTurboTokenizer {
      if (tokenizerFile != null && tokenizerFile.isFile && tokenizerFile.length() > 0L) {
        return fromJsonString(tokenizerFile.readText(Charsets.UTF_8))
      }
      return fromBundledResource()
    }

    fun fromBundledResource(): VieNeuTurboTokenizer {
      val stream = VieNeuTurboTokenizer::class.java.classLoader?.getResourceAsStream(BUNDLED_RESOURCE)
        ?: error("Missing bundled resource: $BUNDLED_RESOURCE")
      return stream.use { fromStream(it) }
    }

    fun fromStream(stream: InputStream): VieNeuTurboTokenizer =
      fromJsonString(stream.bufferedReader(Charsets.UTF_8).readText())

    fun fromJsonString(rawJson: String): VieNeuTurboTokenizer {
      val root = json.parseToJsonElement(rawJson).jsonObject
      val addedMap = LinkedHashMap<String, Int>()
      root["added_tokens"]?.jsonArray?.forEach { elem ->
        val obj = elem.jsonObject
        val content = obj["content"]?.jsonPrimitive?.contentOrNull
        val id = obj["id"]?.jsonPrimitive?.intOrNull
        if (!content.isNullOrEmpty() && id != null) {
          addedMap[content] = id
        }
      }

      val modelObj = root["model"]?.jsonObject ?: error("tokenizer.json missing 'model' object.")
      val vocab = LinkedHashMap<String, Int>()
      modelObj["vocab"]?.jsonObject?.forEach { (k, v) ->
        v.jsonPrimitive.intOrNull?.let { id -> vocab[k] = id }
      }
      for ((content, id) in addedMap) {
        vocab.putIfAbsent(content, id)
      }

      val unkToken = modelObj["unk_token"]?.jsonPrimitive?.contentOrNull ?: "<|unk|>"
      val unkId = vocab[unkToken] ?: addedMap[unkToken] ?: 43

      val bpeRanks = LinkedHashMap<Pair<String, String>, Int>()
      modelObj["merges"]?.jsonArray?.forEachIndexed { idx, entry ->
        val pair = parseMergeEntry(entry)
        if (pair != null) {
          bpeRanks[pair] = idx
        }
      }

      val regexStr = extractSplitRegex(root["pre_tokenizer"]) ?: DEFAULT_SPLIT_REGEX
      val pattern = runCatching { Pattern.compile(regexStr) }
        .getOrElse { Pattern.compile(DEFAULT_SPLIT_REGEX) }

      return VieNeuTurboTokenizer(
        vocab = vocab,
        bpeRanks = bpeRanks,
        addedTokens = addedMap,
        splitPattern = pattern,
        unkId = unkId,
      )
    }

    private fun parseMergeEntry(elem: JsonElement): Pair<String, String>? = when (elem) {
      is JsonArray -> {
        if (elem.size >= 2) {
          val a = elem[0].jsonPrimitive.contentOrNull
          val b = elem[1].jsonPrimitive.contentOrNull
          if (a != null && b != null) a to b else null
        } else {
          null
        }
      }
      is JsonPrimitive -> {
        val raw = elem.contentOrNull ?: return null
        val sp = raw.indexOf(' ')
        if (sp > 0 && sp < raw.length - 1) {
          raw.substring(0, sp) to raw.substring(sp + 1)
        } else {
          null
        }
      }
      is JsonObject -> null
    }

    private fun extractSplitRegex(preTokElem: JsonElement?): String? {
      val obj = preTokElem as? JsonObject ?: return null
      val type = obj["type"]?.jsonPrimitive?.contentOrNull
      if (type == "Split") {
        return obj["pattern"]?.jsonObject?.get("Regex")?.jsonPrimitive?.contentOrNull
      }
      if (type == "Sequence") {
        obj["pretokenizers"]?.jsonArray?.forEach { child ->
          extractSplitRegex(child)?.let { return it }
        }
      }
      return null
    }
  }
}
