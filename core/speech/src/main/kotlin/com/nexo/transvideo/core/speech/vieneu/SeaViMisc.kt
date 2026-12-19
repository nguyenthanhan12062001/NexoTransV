package com.nexo.transvideo.core.speech.vieneu

/**
 * Symbols, acronyms, Roman numerals, licence plates, weekday abbreviations, and stage 15 cleanup
 * — ported from `sea-g2p/src/lang/vi/misc.rs`.
 */
internal object SeaViMisc {
  private const val VI_UPPER = "ĐĂÂÊÔƠƯ"
  private const val VI_LOWER = "đăâêôơư"
  private const val ROMAN_MARKER_MAX = 30

  private val reRomanNumber = Regex(
    """(?<![\p{L}\p{N}])(?=[IVXLCDM]{2,})(?:M{0,4}(?:CM|CD|D?C{0,3})(?:XC|XL|L?X{0,3})(?:IX|IV|V?I{0,3}))(?<=[IVXLCDM])(?![\p{L}\p{N}])""",
  )

  private val reRomanListMarker = Regex(
    """(?m)^([ \t]*)([IVXLCDM]+)(\.[ \t]+)(?=(\p{Lu}+))""",
  )

  private val reRomanSingle = Regex(
    """(?<![\p{L}\p{N}])[IVX](?![\p{L}\p{N}])(?!['’])""",
  )

  private val reTitleDot = Regex(
    """(?<![\p{L}\p{N}])(TS|GS|BS|ThS|PGS|KS|ĐH)\.\s+(?=\p{Lu})""",
  )

  private val reDistrictDot = Regex("""(?<![\p{L}\p{N}])Q\.\s*(?=\d|\p{Lu}\p{Ll})""")
  private val reWardDot = Regex("""(?<![\p{L}\p{N}])P\.\s*(?=\d|\p{Lu}\p{Ll})""")

  private val reStandaloneLetter = Regex(
    """(?<!['’])(?<![\p{L}\p{N}])([a-zA-Z])(?!['’]\p{L})(?![\p{L}\p{N}])(\.?)""",
  )

  val reAcronym: Regex = Regex(
    """(?<![\p{L}\p{N}])(?=[A-Z${VI_UPPER}a-z${VI_LOWER}0-9]*[A-Z${VI_UPPER}])(?:[A-Z${VI_UPPER}][a-z${VI_LOWER}]?\d*){2,}(?:(?<=\d)[a-z${VI_LOWER}]+)?(?![\p{L}\p{N}])""",
  )

  private val reVersion = Regex("""(?<![-\u2013\u2014])\b(\d+(?:\.\d+){2,})\b""")

  private val rePrime = Regex("""(\b[a-zA-Z0-9])(['\u2019]+)(?![\p{L}\p{N}])""")
  private val reAbs = Regex("""\|(\S(?:[^|]*\S)?)\|""")
  private val rePrimeDigit = Regex("""(?<=\d)(['\u2019]+|["\u201D])""")

  private val reLetter = Regex(
    """(chữ|chữ cái|kí tự|ký tự)\s+(['"]?)([a-z])(['"]?)(?![\p{L}\p{N}])""",
    RegexOption.IGNORE_CASE,
  )

  private val reAlphanumeric = Regex("""\b(\d+)([a-zA-Z])\b""")
  private val reAmpersandAcronym = Regex("""\b([a-z]{1,4})\s*&\s*([a-z]{1,4})\b""", RegexOption.IGNORE_CASE)

  private val reSizeLabel = Regex(
    """(?<![\p{L}\p{N}])(size|cỡ)\s+((?:xxxl|xxl|xl|xs|[sml])(?:\s*/\s*(?:xxxl|xxl|xl|xs|[sml]))*)(?![\p{L}\p{N}])""",
    RegexOption.IGNORE_CASE,
  )

  private val reLetterDigit = Regex("""\b([a-zA-Z])(\d+)\b""")
  private val reBrackets = Regex("""[\(\[\{]\s*(.*?)\s*[\)\]\}]""")
  private val reStripBrackets = Regex("""[\[\]\(\)\{\}]""")

  private val reTempCNeg = Regex("""-(\d+(?:[.,]\d+)?)\s*°\s*c\b""", RegexOption.IGNORE_CASE)
  private val reTempFNeg = Regex("""-(\d+(?:[.,]\d+)?)\s*°\s*f\b""", RegexOption.IGNORE_CASE)
  private val reTempC = Regex("""(\d+(?:[.,]\d+)?)\s*°\s*c\b""", RegexOption.IGNORE_CASE)
  private val reTempF = Regex("""(\d+(?:[.,]\d+)?)\s*°\s*f\b""", RegexOption.IGNORE_CASE)
  private val reDegree = Regex("""°""")

  private val reStandardColon = Regex("""(?<![.,\d])\b(\d+):(\d+(?:\.\d+)?)\b(?!\d)(?![.,]\d)""")
  private val reRatioMulti = Regex("""(?<![.,\d:])\d+(?::\d+){2,}(?![\d:])(?![.,]\d)""")

  private val reCleanOthers = Regex(
    """[^a-zA-Z0-9\s${ViNormalizerResources.VI_LETTERS}.,!?_'-]""",
  )

  private val reCleanQuotes = Regex("""[“”„]""")
  private val reCleanQuotesEdges = Regex("""(^|[\s.,!?;:])[\u2018\u2019']+|[\u2018\u2019']+($|[\s.,!?;:])""")
  private val reColonSemicolon = Regex("""[:;]""")
  private val reUnitPowers = Regex("""\b([a-zA-Z]+)\^([-+]?\d+)\b""")

  val reAcronymsExceptions: Regex by lazy {
    val keys = ViNormalizerResources.combinedExceptions.keys.sortedByDescending { it.length }
    val pattern = keys.joinToString("|") { k ->
      """(?<![\p{L}\p{N}])${Regex.escape(k)}(?![\p{L}\p{N}])"""
    }
    Regex(pattern)
  }

  private val domainSuffixesRe = Regex(
    """\.(com|vn|net|org|edu|gov|io|biz|info)\b""",
    RegexOption.IGNORE_CASE,
  )

  private val reAcronymsSplit = Regex("""([.!?]+(?:\s+|$)|\n+)""")

  private val viVowelsSet =
    "aáàảãạăắằẳẵặâấầẩẫậeéèẻẽẹêếềểễệiíìỉĩịoóòỏõọôốồổỗộơớờởỡợuúùủũụưứừửữựyýỳỷỹỵ".toSet()

  private val viSylOnsets = arrayOf(
    "ngh", "ng", "nh", "ch", "gh", "gi", "kh", "ph", "th", "tr", "qu",
    "b", "c", "d", "đ", "g", "h", "k", "l", "m", "n", "p", "q", "r", "s", "t", "v", "x",
  )

  private val viSylCodas = setOf("", "c", "ch", "m", "n", "ng", "nh", "p", "t")

  private fun isVietnameseSyllable(s: String): Boolean {
    val lower = s.lowercase()
    val n = lower.length
    if (n == 0 || lower.any { !it.isLetter() }) return false
    var i = 0
    for (cand in viSylOnsets) {
      val cl = cand.length
      if (i + cl < n && lower.startsWith(cand, i) && lower[i + cl] in viVowelsSet) {
        i += cl
        break
      }
    }
    val vStart = i
    while (i < n && lower[i] in viVowelsSet) {
      i++
    }
    if (i == vStart) return false
    val coda = lower.substring(i)
    return coda in viSylCodas
  }

  private fun hasRomanContext(preceding: String): Boolean {
    val trimmed = preceding.trimEnd()
    if (trimmed.isEmpty()) return false
    val idx = trimmed.lastIndexOfAny(charArrayOf(' ', '\t', '\n', '\r'))
    val token = (if (idx >= 0) trimmed.substring(idx + 1) else trimmed)
      .trim { !it.isLetterOrDigit() }
      .lowercase()
    return token.isNotEmpty() && token in ViNormalizerResources.romanKeywords
  }

  private val rePlate = Regex(
    """(?<![\p{L}\p{N}])(\d{2})([A-Z]{1,2}\d?)\s*[-–]\s*(\d{3}\.\d{2}|\d{2,5})(?![\p{L}\p{N}])""",
  )
  private val rePlateLead = Regex(
    """(?<![\p{L}\p{N}])([Bb]iển(?:\s+số|\s+kiểm\s+soát)?|BKS)\s+(\d{2})([A-Z]{1,2}\d?)(?![\p{L}\p{N}])""",
  )
  private val reCodeDigits = Regex("""\b([A-Z]{2,6})-(\d{3,6})\b""")
  private val reHashId = Regex("""#(\d{3,8})\b""")
  private val reHotline = Regex(
    """(?<![\p{L}\p{N}])(tổng đài|hotline|đầu số)\s+(\d{3,8}(?:\.\d{2,6})*)(?![\p{L}\p{N}])""",
    RegexOption.IGNORE_CASE,
  )

  private fun spellPlateSerie(serie: String): String =
    serie.map { c ->
      if (c in '0'..'9') {
        ViNumberWords.n2wSingle(c.toString())
      } else {
        val cl = c.lowercaseChar().toString()
        ViNormalizerResources.viLetterNames[cl] ?: cl
      }
    }.joinToString(" ")

  private fun spellPlateTail(tail: String): String =
    tail.map { c ->
      if (c == '.') "chấm" else ViNumberWords.n2wSingle(c.toString())
    }.joinToString(" ")

  fun expandCodesAndPlates(text: String): String {
    var res = rePlate.replace(text) { m ->
      "${ViNumberWords.n2w(m.groupValues[1])} ${spellPlateSerie(m.groupValues[2])} ${spellPlateTail(m.groupValues[3])}"
    }
    res = rePlateLead.replace(res) { m ->
      "${m.groupValues[1]} ${ViNumberWords.n2w(m.groupValues[2])} ${spellPlateSerie(m.groupValues[3])}"
    }
    res = reCodeDigits.replace(res) { m ->
      "${m.groupValues[1]} ${ViNumberWords.n2wSingle(m.groupValues[2])}"
    }
    res = reHashId.replace(res) { m ->
      ViNumberWords.n2wSingle(m.groupValues[1])
    }
    res = reHotline.replace(res) { m ->
      "${m.groupValues[1]} ${ViNumberWords.n2wSingle(m.groupValues[2])}"
    }
    return res
  }

  fun romanToInt(matchStr: String): Int {
    val num = matchStr.uppercase()
    var result = 0
    for (i in num.indices) {
      val value = ViNormalizerResources.romanNumerals[num[i]] ?: 0
      if (i + 1 < num.length && value < (ViNormalizerResources.romanNumerals[num[i + 1]] ?: 0)) {
        result -= value
      } else {
        result += value
      }
    }
    return result
  }

  fun expandRoman(matchStr: String): String {
    if (matchStr.isEmpty()) return ""
    val value = romanToInt(matchStr)
    if (value == 0) return matchStr
    return " ${ViNumberWords.n2w(value.toString())} "
  }

  fun expandUnitPowers(text: String): String {
    return reUnitPowers.replace(text) { m ->
      val base = m.groupValues[1]
      val power = m.groupValues[2]
      val powerNorm = if (power.startsWith('-')) {
        "trừ ${ViNumberWords.n2w(power.substring(1))}"
      } else {
        ViNumberWords.n2w(power.replace("+", ""))
      }
      val baseLower = base.lowercase()
      val fullBase = ViNormalizerResources.measurementKeyVi[baseLower]
        ?: ViNormalizerResources.currencyKey[baseLower]
        ?: base
      " $fullBase mũ $powerNorm "
    }
  }

  fun expandLetter(text: String): String {
    return reLetter.replace(text) { m ->
      val prefix = m.groupValues[1]
      val ch = m.groupValues[3]
      val name = ViNormalizerResources.viLetterNames[ch.lowercase()]
      if (name != null) "$prefix $name " else m.value
    }
  }

  fun expandAbbreviations(text: String): String {
    var result = text
    for ((k, v) in ViNormalizerResources.abbrs) {
      result = result.replace(k, v)
    }
    return result
  }

  fun expandStandaloneLetters(text: String): String {
    val endPos = text.trimEnd().length
    return reStandaloneLetter.replace(text) { m ->
      val charRaw = m.groupValues[1]
      val charLower = charRaw.lowercase()
      val dot = m.groupValues[2]
      val name = ViNormalizerResources.viLetterNames[charLower] ?: return@replace m.value
      val atEnd = (m.range.last + 1) >= endPos
      if (charRaw[0].isUpperCase() && dot == "." && !atEnd) {
        " $name "
      } else {
        " $name$dot "
      }
    }
  }

  private val reWeekdayLead = Regex(
    """(?<![\p{L}\p{N}])(sáng|trưa|chiều|tối|đêm|hôm|ngày|từ|đến|tới|vào|mỗi|hằng|nghỉ)\s+(?:T([2-7])|CN)(?![\p{L}\p{N}])""",
    RegexOption.IGNORE_CASE,
  )

  private val reWeekdayChain = Regex(
    """(thứ (?:hai|ba|tư|năm|sáu|bảy))(\s*(?:,|và|-|–|đến|tới)\s*)(?:T([2-7])|CN)(?![\p{L}\p{N}])""",
  )

  private fun weekdayName(d: String): String = when (d) {
    "2" -> "thứ hai"
    "3" -> "thứ ba"
    "4" -> "thứ tư"
    "5" -> "thứ năm"
    "6" -> "thứ sáu"
    "7" -> "thứ bảy"
    else -> "chủ nhật"
  }

  fun expandWeekdayAbbr(text: String): String {
    if ('T' !in text && 't' !in text && "CN" !in text && "cn" !in text) return text
    var res = reWeekdayLead.replace(text) { m ->
      val lead = m.groupValues[1]
      val day = m.groupValues[2].ifEmpty { "cn" }
      "$lead ${weekdayName(day)}"
    }
    for (iter in 0 until 6) {
      val next = reWeekdayChain.replace(res) { m ->
        val day = m.groupValues[3].ifEmpty { "cn" }
        "${m.groupValues[1]}${m.groupValues[2]}${weekdayName(day)}"
      }
      if (next == res) break
      res = next
    }
    return res
  }

  private fun spellVi(word: String): String =
    word.filter { it.isLetterOrDigit() }.map { c ->
      if (c in '0'..'9') {
        ViNumberWords.n2wSingle(c.toString())
      } else {
        val cl = c.lowercaseChar().toString()
        ViNormalizerResources.viLetterNames[cl] ?: cl
      }
    }.joinToString(" ")

  fun expandSizeLabels(text: String, enCtx: Boolean): String {
    return reSizeLabel.replace(text) { m ->
      val prefix = m.groupValues[1]
      val spelled = m.groupValues[2].split('/').map { s ->
        val size = s.trim()
        if (enCtx) {
          val letters = size.lowercase().map { it.toString() }.joinToString(" ")
          "__start_en__${letters}__end_en__"
        } else {
          spellVi(size)
        }
      }
      "$prefix ${spelled.joinToString(" ")}"
    }
  }

  fun normalizeAcronyms(text: String, enCtx: Boolean): String {
    val result = ArrayList<String>()
    val finalParts = ArrayList<String>()
    var last = 0
    for (mat in reAcronymsSplit.findAll(text)) {
      finalParts.add(text.substring(last, mat.range.first))
      finalParts.add(mat.value)
      last = mat.range.last + 1
    }
    finalParts.add(text.substring(last))

    val wsRegex = Regex("""\s+""")
    for (i in finalParts.indices step 2) {
      val s = finalParts[i]
      val sep = if (i + 1 < finalParts.size) finalParts[i + 1] else ""
      if (s.isEmpty()) {
        result.add(sep)
        continue
      }

      val trimmedS = s.trim()
      val words = if (trimmedS.isEmpty()) emptyList() else wsRegex.split(trimmedS)
      val letterTokens = words.filter { w -> w.any { it.isLetter() } }
      val isAllCaps = letterTokens.isNotEmpty() && letterTokens.all { w ->
        !w.any { it.isDigit() } && w.filter { it.isLetter() }.all { it.isUpperCase() }
      }

      var processed = s
      if (!isAllCaps) {
        processed = reAcronym.replace(processed) { m ->
          val word = m.value
          if (word.all { it in '0'..'9' }) return@replace word

          when (ViNormalizerResources.viAbbrev[word]) {
            is AbbrevReading.WordEn -> {
              return@replace SeaViTechnical.enMarked(word.lowercase())
            }
            is AbbrevReading.LettersNative -> {
              if (enCtx) {
                val spaced = word.map { it.lowercaseChar().toString() }.joinToString(" ")
                return@replace "__start_en__${spaced}__end_en__"
              }
              return@replace word.mapNotNull { c ->
                ViNormalizerResources.viLetterNames[c.lowercaseChar().toString()]
              }.joinToString(" ")
            }
            is AbbrevReading.LettersEn -> {
              val spaced = word.map { it.lowercaseChar().toString() }.joinToString(" ")
              return@replace "__start_en__${spaced}__end_en__"
            }
            is AbbrevReading.Expand, is AbbrevReading.Fixed, null -> Unit
          }

          val hasViLetter = word.any { it.code >= 128 && it.isLetter() }
          val isMixedCase = word.any { it.isLowerCase() } && word.any { it.isUpperCase() }
          val hasSubscript = word.any { it in '₀'..'₉' }

          if (hasViLetter && isVietnameseSyllable(word)) {
            return@replace word.lowercase()
          }

          if (!hasViLetter && !isMixedCase && !word.any { it.isDigit() } &&
            isVietnameseSyllable(word) && SeaViTechnical.dictHasVi(word.lowercase())
          ) {
            return@replace word.lowercase()
          }

          if (hasViLetter || isMixedCase || hasSubscript) {
            val parts = ArrayList<String>(word.length)
            for (c in word) {
              val cl = c.lowercaseChar().toString()
              when {
                c in '0'..'9' -> parts.add(ViNumberWords.n2wSingle(c.toString()))
                cl in ViNormalizerResources.viLetterNames -> parts.add(ViNormalizerResources.viLetterNames.getValue(cl))
                c in ViNormalizerResources.subscriptsMap -> parts.add(ViNormalizerResources.subscriptsMap.getValue(c).trim())
                c.isLetter() -> parts.add(cl)
              }
            }
            return@replace parts.joinToString(" ")
          }

          if (word.any { (it in '0'..'9') || (it in '₀'..'₉') }) {
            return@replace word.map { c ->
              when {
                c in '0'..'9' -> ViNumberWords.n2wSingle(c.toString())
                c in ViNormalizerResources.subscriptsMap -> ViNormalizerResources.subscriptsMap.getValue(c).trim()
                else -> {
                  val cl = c.lowercaseChar().toString()
                  ViNormalizerResources.viLetterNames[cl] ?: cl
                }
              }
            }.joinToString(" ")
          }

          if (!enCtx) {
            val spelled = spellVi(word)
            return@replace spelled.ifEmpty { word }
          }

          val lower = word.lowercase()
          if (SeaViTechnical.dictHasEn(lower)) {
            return@replace lower
          }
          val spacedWord = word.filter { it.isLetterOrDigit() }.map { it.lowercaseChar().toString() }.joinToString(" ")
          if (spacedWord.isNotEmpty()) "__start_en__${spacedWord}__end_en__" else word
        }
      }
      result.add(processed + sep)
    }
    return result.joinToString("")
  }

  fun expandAlphanumeric(text: String): String {
    val textLower = text.lowercase()
    val hasRoadHint = "quốc lộ" in textLower || "ql" in textLower
    return reAlphanumeric.replace(text) { m ->
      val num = m.groupValues[1]
      val ch = m.groupValues[2].lowercase()
      val name = ViNormalizerResources.viLetterNames[ch]
      if (name != null) {
        val pron = if (ch == "d" && hasRoadHint) "đê" else name
        "$num $pron"
      } else {
        m.value
      }
    }
  }

  fun expandEnglishAmpersand(text: String): String {
    return reAmpersandAcronym.replace(text) { m ->
      val l = m.groupValues[1]
      val r = m.groupValues[2]
      val key = "${l.uppercase()}${r.uppercase()}"
      if (key in ViNormalizerResources.englishAmpersand) {
        fun spell(s: String) = s.map { it.lowercaseChar().toString() }.joinToString(" ")
        val marked = SeaViTechnical.enMarked("${spell(l)} and ${spell(r)}")
        " $marked "
      } else {
        m.value
      }
    }
  }

  fun expandSymbols(text: String): String {
    val res = text.replace("<>", " khác ")
    val out = StringBuilder(res.length)
    for (c in res) {
      val mapped = ViNormalizerResources.symbolsMap[c]
        ?: ViNormalizerResources.superscriptsMap[c]
        ?: ViNormalizerResources.subscriptsMap[c]
      if (mapped != null) {
        out.append(mapped)
      } else {
        out.append(c)
      }
    }
    return out.toString()
  }

  fun expandPrime(text: String): String {
    val res = rePrime.replace(text) { m ->
      val valStr = m.groupValues[1].lowercase()
      val name = if (valStr[0] in '0'..'9') {
        ViNumberWords.n2wSingle(valStr)
      } else {
        ViNormalizerResources.viLetterNames[valStr] ?: valStr
      }
      val count = m.groupValues[2].length
      val phay = List(count) { "phẩy" }.joinToString(" ")
      "$name $phay"
    }

    return rePrimeDigit.replace(res) { m ->
      val q = m.groupValues[1]
      if (q == "\"" || q == "\u201D" || q.length > 1) " phẩy phẩy " else " phẩy "
    }
  }

  fun expandTemperatures(text: String): String {
    var res = reTempCNeg.replace(text) { m -> "âm ${m.groupValues[1]} độ xê" }
    res = reTempFNeg.replace(res) { m -> "âm ${m.groupValues[1]} độ ép" }
    res = reTempC.replace(res) { m -> "${m.groupValues[1]} độ xê" }
    res = reTempF.replace(res) { m -> "${m.groupValues[1]} độ ép" }
    return reDegree.replace(res, " độ ")
  }

  fun normalizeOthers(text: String, enCtx: Boolean): String {
    var work = reTitleDot.replace(text) { m -> "${m.groupValues[1]} " }
    if (!enCtx) {
      work = reDistrictDot.replace(work, "quận ")
      work = reWardDot.replace(work, "phường ")
    }
    work = reAbs.replace(work) { m -> " giá trị tuyệt đối của ${m.groupValues[1]} " }

    var res = if (enCtx) {
      work
    } else {
      reAcronymsExceptions.replace(work) { m ->
        ViNormalizerResources.combinedExceptions[m.value] ?: m.value
      }
    }

    res = SeaViTechnical.normalizeSlashes(res)
    res = domainSuffixesRe.replace(res) { m ->
      val raw = m.groupValues[1]
      val suffix = ViNormalizerResources.domainSuffixMap[raw.lowercase()].orEmpty()
      " chấm ${suffix.ifEmpty { raw }} "
    }

    res = reRomanListMarker.replace(res) { m ->
      val lead = m.groupValues[1]
      val roman = m.groupValues[2]
      val tail = m.groupValues[3]
      val headUpper = m.groupValues[4]
      val value = romanToInt(roman)
      val single = roman.length == 1
      if (value <= 0 || value > ROMAN_MARKER_MAX || (single && headUpper.length < 2)) {
        m.value
      } else {
        "$lead${ViNumberWords.n2w(value.toString())}$tail"
      }
    }

    val romanSrc = res
    res = reRomanNumber.replace(romanSrc) { m ->
      if (hasRomanContext(romanSrc.substring(0, m.range.first))) {
        expandRoman(m.value)
      } else {
        m.value
      }
    }

    val roman1Src = res
    res = reRomanSingle.replace(roman1Src) { m ->
      if (hasRomanContext(roman1Src.substring(0, m.range.first))) {
        ViNumberWords.n2w(romanToInt(m.value).toString())
      } else {
        m.value
      }
    }

    res = expandLetter(res)
    res = expandAlphanumeric(res)
    res = reLetterDigit.replace(res) { m ->
      val l = m.groupValues[1].lowercase()
      val d = m.groupValues[2]
      val name = ViNormalizerResources.viLetterNames[l]
      if (name != null) "$name ${ViNumberWords.n2w(d)}" else m.value
    }
    res = expandPrime(res)
    res = expandUnitPowers(res)
    res = reCleanQuotes.replace(res, "")
    res = reCleanQuotesEdges.replace(res) { m -> "${m.groupValues[1]} ${m.groupValues[2]}" }
    res = expandEnglishAmpersand(res)
    res = expandSymbols(res)
    res = reBrackets.replace(res) { m -> ", ${m.groupValues[1]}, " }
    res = reStripBrackets.replace(res, " ")
    res = expandTemperatures(res)
    res = normalizeAcronyms(res, enCtx)

    res = reVersion.replace(res) { m ->
      m.groupValues[1].split('.').joinToString(" chấm ") { seg ->
        seg.map { c -> ViNumberWords.n2wSingle(c.toString()) }.joinToString(" ")
      }
    }

    res = reRatioMulti.replace(res) { m ->
      " ${m.value.split(':').joinToString(" trên ") { ViNumberWords.n2w(it) }} "
    }

    res = reStandardColon.replace(res) { m ->
      val n1 = m.groupValues[1]
      val n2 = m.groupValues[2]
      val n1Val = n1.toLongOrNull() ?: 0L
      if (n1Val < 1000L && '.' !in n2) {
        " $n1 trên $n2 "
      } else {
        "$n1, $n2"
      }
    }

    res = reColonSemicolon.replace(res, ", ")
    return reCleanOthers.replace(res, " ")
  }
}
