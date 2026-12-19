package com.nexo.tts.core.nativetts

import com.nexo.tts.core.model.VieNeuDialect
import java.io.File
import java.text.Normalizer
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * Pure Kotlin port of `sea-g2p/src/g2p/mod.rs` (`G2PEngine`):
 * - Mixed Vietnamese/English dictionary lookup via `sea_g2p.bin` (`SeapPhonemeDict`)
 * - Bidirectional word-distance language propagation (`propagateLanguage`) for `common` tokens
 * - Dynamic-programming OOV word segmentation (`segmentOov`) weighted by `EnTopWords`
 * - Character-by-character fallback (`charFallback`)
 * - Atomic preservation of VieNeu `<|emotion_k|>` tags and explicit `<en>...</en>` spans
 */
class SeaG2pPhonemizer(
  private val dict: SeapPhonemeDict,
) {
  init {
    SeaViTechnical.initNormDict(dict)
  }

  private data class Token(
    var lang: String,
    val content: String,
    val fixedPhone: String? = null,
    val viPhone: String? = null,
    val enPhone: String? = null,
    val isCommon: Boolean = false,
    val isExplicitEn: Boolean = false,
  )

  private data class SegPath(
    val cost: Int,
    val top: Int,
    val lens: List<Int>,
    val phones: List<String>,
  )

  private val mergedLock = ReentrantReadWriteLock()
  private val mergedCache = HashMap<String, String>(2048)
  private val missingMerged = HashSet<String>()

  private val commonLock = ReentrantReadWriteLock()
  private val commonCache = HashMap<String, Pair<String, String>>(1024)
  private val missingCommon = HashSet<String>()

  private val segLock = ReentrantReadWriteLock()
  private val segmentationCache = HashMap<String, String?>(512)

  /**
   * Sanitizes Unicode, folds non-Vietnamese foreign Latin letters, and runs `sea-g2p` phonemization
   * on a chunk that may contain `<|emotion_k|>` and `<en>...</en>` tags.
   */
  fun phonemizeChunk(chunkText: String, dialect: VieNeuDialect = VieNeuDialect.AUTO): String {
    val prepared = foldForeignLetters(sanitizeUnicode(chunkText))
    if (prepared.isBlank()) return ""
    return phonemize(prepared, dialect)
  }

  /**
   * Direct port of `G2PEngine::phonemize` from `sea-g2p/src/g2p/mod.rs` with optional
   * Vietnamese regional dialect IPA adaptation verified against `tokenizer_v3_turbo.json`.
   */
  fun phonemize(text: String, dialect: VieNeuDialect = VieNeuDialect.AUTO): String {
    if (text.isBlank()) return ""
    val normalizedApos = if (text.indexOf('\u2019') >= 0 || text.indexOf('\u2018') >= 0) {
      text.replace('\u2019', '\'').replace('\u2018', '\'')
    } else {
      text
    }

    val tokens = ArrayList<Token>()
    for (cap in reToken.findAll(normalizedApos)) {
      val emotionTag = cap.groups[1]?.value
      val enTag = cap.groups[2]?.value
      val word = cap.groups[3]?.value
      val punct = cap.groups[4]?.value

      when {
        emotionTag != null -> {
          tokens.add(
            Token(
              lang = LANG_EMOTION,
              content = emotionTag,
              fixedPhone = emotionTag,
            ),
          )
        }

        enTag != null -> {
          val content = reTagStrip.replace(enTag, "").trim()
          for (scall in reTagContent.findAll(content)) {
            val sw = scall.groups[1]?.value
            val sp = scall.groups[2]?.value
            if (sw != null) {
              val lw = sw.lowercase()
              var phoneVal: String? = null
              val merged = cachedLookupMerged(lw)
              if (merged != null) {
                phoneVal = merged.replace("<en>", "").trim()
              } else {
                val common = cachedLookupCommon(lw)
                if (common != null && common.second.isNotEmpty()) {
                  phoneVal = common.second.replace("<en>", "").trim()
                }
              }
              tokens.add(
                Token(
                  lang = LANG_EN,
                  content = sw,
                  fixedPhone = phoneVal,
                  isExplicitEn = true,
                ),
              )
            } else if (sp != null) {
              tokens.add(
                Token(
                  lang = LANG_PUNCT,
                  content = sp,
                  fixedPhone = sp,
                  isExplicitEn = true,
                ),
              )
            }
          }
        }

        word != null -> {
          val lw = word.lowercase()
          val merged = cachedLookupMerged(lw)
          if (merged != null) {
            val lang = if ("<en>" in merged) LANG_EN else LANG_VI
            tokens.add(
              Token(
                lang = lang,
                content = word,
                fixedPhone = merged.replace("<en>", "").trim(),
                isExplicitEn = false,
              ),
            )
          } else {
            val common = cachedLookupCommon(lw)
            if (common != null) {
              tokens.add(
                Token(
                  lang = LANG_COMMON,
                  content = word,
                  viPhone = common.first.trim(),
                  enPhone = common.second.replace("<en>", "").trim(),
                  isCommon = true,
                  isExplicitEn = false,
                ),
              )
            } else {
              val hasViAccent = lw.any { it in viAccentsSet }
              tokens.add(
                Token(
                  lang = if (hasViAccent) LANG_VI else LANG_EN,
                  content = word,
                  isExplicitEn = false,
                ),
              )
            }
          }
        }

        punct != null -> {
          tokens.add(
            Token(
              lang = LANG_PUNCT,
              content = punct,
              fixedPhone = punct,
              isExplicitEn = false,
            ),
          )
        }
      }
    }

    propagateLanguage(tokens)

    val result = ArrayList<String>(tokens.size)
    for (t in tokens) {
      when (t.lang) {
        LANG_EMOTION -> result.add(t.content)
        LANG_PUNCT -> {
          val mapped = mapPunct(t.content)
          if (mapped != null) result.add(mapped)
        }
        else -> {
          val phone = if (t.isCommon) {
            if (t.lang == LANG_EN) {
              if (t.content.lowercase() == "a" && !t.isExplicitEn) {
                "ɐ"
              } else {
                t.enPhone.orEmpty()
              }
            } else {
              t.viPhone.orEmpty()
            }
          } else if (t.fixedPhone != null) {
            if (t.lang == LANG_EN && t.content.lowercase() == "a" && !t.isExplicitEn) {
              "ɐ"
            } else {
              t.fixedPhone
            }
          } else {
            val lw = t.content.lowercase()
            segmentOov(lw, t.lang) ?: charFallback(t.content, t.lang)
          }
          val rawPhone = phone.trim()
          val adapted = if (dialect != VieNeuDialect.AUTO && t.lang == LANG_VI && !t.isExplicitEn) {
            applyVietnameseDialect(t.content.lowercase(), rawPhone, dialect)
          } else {
            rawPhone
          }
          result.add(adapted)
        }
      }
    }

    var joined = result.joinToString(" ")
      .replace(" .", ".")
      .replace(" ,", ",")
      .replace(" !", "!")
      .replace(" ?", "?")
      .replace(" ;", ";")
      .replace(" :", ":")
    while (joined.contains("..")) joined = joined.replace("..", ".")
    while (joined.contains(",,")) joined = joined.replace(",,", ",")
    return joined
  }

  private fun cachedLookupMerged(word: String): String? {
    mergedLock.read {
      mergedCache[word]?.let { return it }
      if (word in missingMerged) return null
    }
    val found = dict.lookupMerged(word)
    mergedLock.write {
      if (found != null) {
        if (mergedCache.size >= 10_000) mergedCache.clear()
        mergedCache[word] = found
      } else if (missingMerged.size < 50_000) {
        missingMerged.add(word)
      }
    }
    return found
  }

  private fun cachedLookupCommon(word: String): Pair<String, String>? {
    commonLock.read {
      commonCache[word]?.let { return it }
      if (word in missingCommon) return null
    }
    val found = dict.lookupCommon(word)
    commonLock.write {
      if (found != null) {
        if (commonCache.size >= 5_000) commonCache.clear()
        commonCache[word] = found
      } else if (missingCommon.size < 50_000) {
        missingCommon.add(word)
      }
    }
    return found
  }

  private fun resolveSegmentPhone(segment: String, lang: String): String? {
    val lw = segment.lowercase()
    cachedLookupMerged(lw)?.let { p ->
      return p.replace("<en>", "").trim()
    }
    cachedLookupCommon(lw)?.let { (vi, en) ->
      return if (lang == LANG_EN && en.isNotEmpty()) {
        en.replace("<en>", "").trim()
      } else if (vi.isNotEmpty()) {
        vi.trim()
      } else {
        en.replace("<en>", "").trim()
      }
    }
    return null
  }

  private fun segmentOov(word: String, lang: String): String? {
    val cacheKey = "${word}_$lang"
    segLock.read {
      if (segmentationCache.containsKey(cacheKey)) {
        return segmentationCache[cacheKey]
      }
    }

    val n = word.length
    val dp = arrayOfNulls<SegPath>(n + 1)
    dp[0] = SegPath(cost = 0, top = 0, lens = emptyList(), phones = emptyList())

    for (i in 0 until n) {
      val base = dp[i] ?: continue
      for (j in (i + 1)..n) {
        val segment = word.substring(i, j)
        val segLen = j - i

        var phone: String? = null
        var cost = 1
        if (hasVowelAndConsonant(segment)) {
          val p = resolveSegmentPhone(segment, lang)
          if (p != null) {
            val primary = p.count { it == 'ˈ' }
            val total = primary + p.count { it == 'ˌ' }
            if ((segLen <= 4 && total >= 2) || primary >= 2) {
              cost = JUNK_COST + segLen
            }
            phone = p
          }
        }
        if (phone == null && segLen <= 3) {
          val spelled = charFallback(segment, lang)
          if (spelled.trim().isNotEmpty()) {
            phone = spelled
            cost = JUNK_COST + segLen
          }
        }
        val resolvedPhone = phone ?: continue

        val cand = SegPath(
          cost = base.cost + cost,
          top = base.top + if (segment in EnTopWords.words) 1 else 0,
          lens = base.lens + segLen,
          phones = base.phones + resolvedPhone,
        )
        val existing = dp[j]
        if (existing == null || isBetterPath(cand, existing)) {
          dp[j] = cand
        }
      }
    }

    val result = dp[n]?.phones?.joinToString(" ")
    segLock.write {
      if (segmentationCache.size >= 5_000) segmentationCache.clear()
      segmentationCache[cacheKey] = result
    }
    return result
  }

  private fun isBetterPath(a: SegPath, b: SegPath): Boolean {
    if (a.cost != b.cost) return a.cost < b.cost
    if (a.top != b.top) return a.top > b.top
    val minLen = minOf(a.lens.size, b.lens.size)
    for (k in 0 until minLen) {
      val ax = a.lens[a.lens.size - 1 - k]
      val bx = b.lens[b.lens.size - 1 - k]
      if (ax != bx) return ax > bx
    }
    return a.lens.size < b.lens.size
  }

  private fun charFallback(content: String, lang: String): String {
    val sb = StringBuilder()
    for (c in content) {
      val cl = c.lowercase()
      val merged = cachedLookupMerged(cl)
      if (merged != null) {
        sb.append(merged.replace("<en>", "").trim())
      } else {
        val common = cachedLookupCommon(cl)
        if (common != null) {
          val (v, e) = common
          val chosen = if (lang == LANG_EN && e.isNotEmpty()) {
            e
          } else if (v.isNotEmpty()) {
            v
          } else {
            e
          }
          sb.append(chosen.replace("<en>", "").trim())
        } else {
          sb.append(cl)
        }
      }
    }
    return sb.toString()
  }

  private fun propagateLanguage(tokens: MutableList<Token>) {
    val n = tokens.size
    val defaultLang = if (tokens.any { it.lang == LANG_VI }) LANG_VI else LANG_EN

    var i = 0
    while (i < n) {
      if (tokens[i].lang == LANG_COMMON) {
        val start = i
        while (i < n && tokens[i].lang == LANG_COMMON) i++
        val end = i - 1

        var leftAnchor: String? = null
        var leftDist = 999
        var dLeft = 0
        for (l in (start - 1) downTo 0) {
          if (isStopPunct(tokens[l])) break
          if (tokens[l].lang == LANG_PUNCT || tokens[l].lang == LANG_EMOTION) continue
          dLeft++
          if (tokens[l].lang == LANG_VI || tokens[l].lang == LANG_EN) {
            leftAnchor = tokens[l].lang
            leftDist = dLeft
            break
          }
        }

        var rightAnchor: String? = null
        var rightDist = 999
        var dRight = 0
        for (r in (end + 1) until n) {
          if (isStopPunct(tokens[r])) break
          if (tokens[r].lang == LANG_PUNCT || tokens[r].lang == LANG_EMOTION) continue
          dRight++
          if (tokens[r].lang == LANG_VI || tokens[r].lang == LANG_EN) {
            rightAnchor = tokens[r].lang
            rightDist = dRight
            break
          }
        }

        val finalLang = when {
          leftAnchor != null && rightAnchor != null -> when {
            rightDist < leftDist -> rightAnchor
            leftDist < rightDist -> leftAnchor
            else -> {
              val runIsBareLetters = (start..end).all { idx ->
                val c = tokens[idx].content
                c.codePointCount(0, c.length) == 1
              }
              if (!runIsBareLetters && (leftAnchor == LANG_EN || rightAnchor == LANG_EN)) {
                LANG_EN
              } else {
                rightAnchor
              }
            }
          }
          leftAnchor != null -> leftAnchor
          rightAnchor != null -> rightAnchor
          else -> defaultLang
        }

        for (idx in start..end) {
          tokens[idx].lang = finalLang
        }
      } else {
        i++
      }
    }
  }

  private fun isStopPunct(t: Token): Boolean {
    if (t.content.length != 1) return false
    return t.content[0] in ".!?;:()[]{}"
  }

  internal fun sanitizeUnicode(text: String): String {
    val out = StringBuilder(text.length)
    for (c in text) {
      when (c) {
        '\u2018', '\u2019' -> out.append('\'')
        '\u2010', '\u2011' -> out.append('-')
        '\u27E8' -> out.append('(')
        '\u27E9' -> out.append(')')
        '\u2103' -> out.append("°C")
        '\u2109' -> out.append("°F")
        '\u2024', '\u2025', '\u2026' -> out.append('.')
        '\u200B', '\u200C', '\u00AD' -> out.append(' ')
        '\u200D', '\u2060', '\uFEFF', '\u034F', '\u180E' -> Unit
        '\n', '\r', '\t' -> out.append(c)
        else -> {
          if (c.isWhitespace()) out.append(' ')
          else if (!c.isISOControl()) out.append(c)
        }
      }
    }
    return Normalizer.normalize(out.toString(), Normalizer.Form.NFC)
  }

  internal fun foldForeignLetters(text: String): String {
    val out = StringBuilder(text.length)
    for (c in text) {
      if (c.code < 128 || !c.isLetter() || c in viLetterSet) {
        out.append(c)
        continue
      }
      val irr = irreducibleLatinFold[c]
      if (irr != null) {
        out.append(irr)
        continue
      }
      val decomposed = Normalizer.normalize(c.toString(), Normalizer.Form.NFD)
        .filter { ch -> ch.code !in 0x0300..0x036F && ch.code !in 0x1AB0..0x1AFF && ch.code !in 0x1DC0..0x1DFF }
      if (decomposed.isNotEmpty() && decomposed.all { it in 'A'..'Z' || it in 'a'..'z' }) {
        out.append(decomposed)
      } else {
        out.append(c)
      }
    }
    return out.toString()
  }

  companion object {
    private const val LANG_VI = "vi"
    private const val LANG_EN = "en"
    private const val LANG_COMMON = "common"
    private const val LANG_PUNCT = "punct"
    private const val LANG_EMOTION = "emotion"
    private const val JUNK_COST = 4

    fun load(dictFile: File): SeaG2pPhonemizer = SeaG2pPhonemizer(SeapPhonemeDict.load(dictFile))

    private val reToken = Regex(
      """(<\|emotion_\d+\|>)|(<en>.*?</en>)|([\p{L}\p{N}_]+(?:['’][\p{L}\p{N}_]+)*)|([^\p{L}\p{N}_\s])""",
      setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val reTagContent = Regex("""([\p{L}\p{N}_]+(?:['’][\p{L}\p{N}_]+)*)|([^\p{L}\p{N}_\s])""")
    private val reTagStrip = Regex("""</?en>""", RegexOption.IGNORE_CASE)

    private val viAccentsSet: Set<Char> =
      "àáảãạăằắẳẵặâầấẩẫậèéẻẽẹêềếểễệìíỉĩịòóỏõọôồốổỗộơờớởỡợùúủũụưừứửữựỳýỷỹỵđ".toSet()

    private val vowelsSet: Set<Char> =
      "aeiouyàáảãạăằắẳẵặâầấẩẫậèéẻẽẹêềếểễệìíỉĩịòóỏõọôồốổỗộơờớởỡợùúủũụưừứửữựỳýỷỹỵ".toSet()

    private fun hasVowelAndConsonant(s: String): Boolean {
      var hasV = false
      var hasC = false
      for (c in s) {
        val lc = c.lowercaseChar()
        if (lc in vowelsSet) {
          hasV = true
        } else if (lc.isLetter()) {
          hasC = true
        }
        if (hasV && hasC) return true
      }
      return false
    }

    private fun mapPunct(s: String): String? {
      if (s.length != 1) return null
      return when (s[0]) {
        ',' -> ","
        '.' -> "."
        '!' -> "!"
        '?' -> "?"
        ';', ':' -> ","
        '\u2026', '\u2025', '\u2024' -> "."
        else -> null
      }
    }

    private val viLetterSet: Set<Char> = (
      "aàảãáạăằẳẵắặâầẩẫấậbcdđeèẻẽéẹêềểễếệfghiìỉĩíịjklmnoòỏõóọôồổỗốộơờởỡớợpqrstuùủũúụưừửữứựvwxyỳỷỹýỵz" +
        "AÀẢÃÁẠĂẰẲẴẮẶÂẦẨẪẤẬBCDĐEÈẺẼÉẸÊỀỂỄẾỆFGHIÌỈĨÍỊJKLMNOÒỎÕÓỌÔỒỔỖỐỘƠỜỞỠỚỢPQRSTUÙỦŨÚỤƯỪỬỮỨỰVWXYỲỶỸÝỴZ"
      ).toSet()

    /**
     * Adapts Northern `sea_g2p.bin` IPA syllables to Southern or Central pronunciation using only
     * IPA symbols verified present in both Nano (`config.json`) and Turbo (`tokenizer_v3_turbo.json`)
     * vocabularies (`j`, `ɹ`, `ɾ`, `ʃ`, `4`).
     *
     * eSpeak-NG / `sea-g2p` Vietnamese tone numbering:
     * `1` = ngang, `2` = huyền, `ɜ` (`3`) = sắc, `4` = hỏi, `5` = ngã, `6` = nặng.
     * Southern and Central dialects merge `ngã` (`5`) into `hỏi` (`4`), while keeping `nặng` (`6`) intact.
     */
    internal fun applyVietnameseDialect(wordLower: String, ipa: String, dialect: VieNeuDialect): String {
      if (dialect == VieNeuDialect.AUTO || dialect == VieNeuDialect.NORTH || ipa.isEmpty()) {
        return ipa
      }
      var adapted = ipa
      if (adapted.startsWith("z")) {
        if ((wordLower.startsWith("d") && !wordLower.startsWith("đ")) || wordLower.startsWith("gi")) {
          adapted = "j" + adapted.substring(1)
        } else if (wordLower.startsWith("r")) {
          val rPhone = if (dialect == VieNeuDialect.CENTRAL) "ɾ" else "ɹ"
          adapted = rPhone + adapted.substring(1)
        }
      } else if (adapted.startsWith("s") && wordLower.startsWith("s")) {
        adapted = "ʃ" + adapted.substring(1)
      }

      if (hasVietnameseNgaTone(wordLower) && adapted.indexOf('5') >= 0) {
        adapted = adapted.replace('5', '4')
      }
      return adapted
    }

    private fun hasVietnameseNgaTone(wordLower: String): Boolean =
      wordLower.any { it in viNgaVowelSet }

    private val viNgaVowelSet: Set<Char> = setOf(
      'ã', 'ẵ', 'ẫ', 'ẽ', 'ễ', 'ĩ', 'õ', 'ỗ', 'ỡ', 'ũ', 'ữ', 'ỹ',
    )

    private val irreducibleLatinFold: Map<Char, String> = mapOf(
      'ß' to "ss", 'ẞ' to "SS",
      'ø' to "o", 'Ø' to "O", 'ǿ' to "o", 'Ǿ' to "O",
      'æ' to "ae", 'Æ' to "AE",
      'œ' to "oe", 'Œ' to "OE",
      'ł' to "l", 'Ł' to "L",
      'þ' to "th", 'Þ' to "TH",
      'ð' to "d", 'Ð' to "D",
      'ħ' to "h", 'Ħ' to "H",
      'ŧ' to "t", 'Ŧ' to "T",
      'ı' to "i", 'ĸ' to "k",
      'ŋ' to "ng", 'Ŋ' to "NG",
      'ĳ' to "ij", 'Ĳ' to "IJ",
      'ŀ' to "l", 'Ŀ' to "L",
      'ŉ' to "n", 'ſ' to "s",
    )
  }
}
