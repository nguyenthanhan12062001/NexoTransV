package com.nexo.transvideo.core.speech.vieneu

import java.text.Normalizer
import kotlin.math.abs

/**
 * Full 17-stage Vietnamese text normalizer ported from `sea-g2p/src/lang/vi/mod.rs`.
 *
 * Stages:
 * 0. `detectContext` -> `viCtx`, `enCtx`
 * 1. `protectSpans` -> mask `<en>` placeholders, emails, URLs/paths, camelCase exceptions, brands
 * 2. `earlyLexical` -> weekday abbreviations, sandwich digits, English pre-normalization
 * 3. `superscripts` -> area/volume unit folds (`m²` -> `m2`), signed & unsigned superscript exponents
 * 4. `math` -> bare formula splitting, inline factorials, unary/binary minus
 * 5. `splitTerms` -> camelCase splitting (preserving chemical formulas and known camelCase units)
 * 6. `codes` -> licence plates, hotlines, chemical coefficients
 * 7. `arithmetic` -> powers of ten, multiplication, context-dependent minus/range dashes
 * 8. `abbreviations` -> abbreviations, address prefixes (`P.`, `Q.`, `Đ.`), money slang (`tr`), scientific notation
 * 9. `percentScores` -> percentage ranges, negative percentages, sport scores
 * 10. `datetime` -> dates and clock times
 * 11. `phones` -> phone numbers, landlines, hotlines, dash-separated digit runs
 * 12. `rangesSigns` -> implicit powers, numeric ranges, negative signs, dash -> comma, arrow -> `sang`
 * 13. `units` -> measurement units, currencies, height/weight, size labels, long numeric IDs, English numbers
 * 14. `decimals` -> decimal marks and thousand dot-separators
 * 15. `residual` -> symbols, acronyms, Roman numerals, residual cardinals, double-`âm` collapse
 * 16. `letters` -> standalone single letters -> Vietnamese letter names (when `!enCtx`)
 * 17. `finalize` -> unmask spans, restore `<en>...</en>` tags, collapse punctuation & whitespace
 */
object SeaViNormalizer {
  private val reExtraSpaces = Regex("""[ \t\u00A0]+""")
  private val reExtraCommas = Regex(""",\s*,""")
  private val reEllipsis = Regex("""[\u2024\u2025\u2026]""")
  private val reMultiDot = Regex("""\.[\s.]*\.""")
  private val reMultiBang = Regex("""([!?])[!?\s]*[!?]""")
  private val reCommaBeforePunct = Regex(""",\s*([.!?;])""")
  private val reSpaceBeforePunct = Regex("""\s+([,.!?;:])""")
  private val reMissingSpaceAfterPunct = Regex("""([.,!?;:])([^\s\d<])""")
  private val reInternalEnTag = Regex(
    """(__start_en__.*?__end_en__|<en>.*?</en>)""",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
  )
  private val reDotBetweenDigits = Regex("""(\d+)\.(\d+)""")
  private val reDoubleAm = Regex(
    """(?<![\p{L}\p{N}])âm\s+âm\s+(\S+)""",
    RegexOption.IGNORE_CASE,
  )
  private val reEntoken = Regex("""ENTOKEN\d+""", RegexOption.IGNORE_CASE)
  private val reEnTag = Regex("""<en>.*?</en>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
  private val reMathTag = Regex("""<math>(.*?)</math>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
  private val reMathWord = Regex("""[a-zA-Z]+""")
  private val reLeadNeg = Regex("""^[-–—]\s*([a-zA-Z0-9])""")
  private val reMathFactorial = Regex("""(?<=[0-9A-Za-z)])!""")
  private val reMathBinMinus = Regex("""(?<=[0-9A-Za-z)])\s*[-–—]\s*(?=[0-9A-Za-z(∫√])""")
  private val reLn = Regex("""\bln\b""")

  private val mathFuncs = setOf(
    "sin", "cos", "tan", "cot", "sec", "csc", "sinh", "cosh", "tanh", "coth",
    "arcsin", "arccos", "arctan", "asin", "acos", "atan", "log", "ln", "lg",
    "exp", "lim", "max", "min", "sup", "inf", "det", "dim", "deg", "gcd",
    "lcm", "mod", "arg", "sgn", "rank", "tr",
  )

  private val mathDiffs = setOf("dx", "dy", "dz", "du", "dv", "dt")

  private fun splitMathLetters(content: String): String {
    return reMathWord.replace(content) { m ->
      val w = m.value
      if (w.length == 1 || w.lowercase() in mathFuncs) {
        w
      } else {
        w.map { it.toString() }.joinToString(" ")
      }
    }
  }

  private fun isStrongMathChar(c: Char): Boolean =
    c in "=\u221A\u222B±≤≥≠" ||
      c in ViNormalizerResources.superscriptsMap ||
      c in ViNormalizerResources.subscriptsMap

  private fun hasOperatorChar(tok: String): Boolean =
    tok.any { it in "=+-\u2013\u2014±*×÷" }

  private fun classifyMathToken(tok: String): Pair<Boolean, Boolean> {
    if (tok.isEmpty()) return false to false
    fun isAllowed(c: Char): Boolean =
      (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9') ||
        c in "()[]{}+-\u2013\u2014*/=±≤≥≠≈×÷√∫|!'^.,;:°½¼¾⅓⅔∆∑" ||
        c in 'α'..'ω' || c in 'Α'..'Ω' ||
        c in ViNormalizerResources.superscriptsMap ||
        c in ViNormalizerResources.subscriptsMap

    if (!tok.all(::isAllowed)) return false to false

    val runs = ArrayList<String>()
    val run = StringBuilder()
    for (c in tok) {
      if (c in 'a'..'z' || c in 'A'..'Z') {
        run.append(c)
      } else if (run.isNotEmpty()) {
        runs.add(run.toString())
        run.clear()
      }
    }
    if (run.isNotEmpty()) runs.add(run.toString())

    for (r in runs) {
      if (r.length > 3 && r.lowercase() !in mathFuncs) {
        return false to false
      }
    }

    val hasMathEvidence = tok.any { c ->
      (c in '0'..'9') ||
        c in "+-\u2013\u2014*/=±≤≥≠≈×÷√∫^'!½¼¾⅓⅔∆∑" ||
        c in 'α'..'ω' || c in 'Α'..'Ω' ||
        c in ViNormalizerResources.superscriptsMap ||
        c in ViNormalizerResources.subscriptsMap
    }
    val pureAlphaMulti = runs.size == 1 &&
      runs[0].length >= 2 &&
      !hasMathEvidence &&
      runs[0].lowercase().let { it !in mathFuncs && it !in mathDiffs }

    return true to pureAlphaMulti
  }

  private fun splitMathToken(tok: String, protectUnits: Boolean): String {
    return reMathWord.replace(tok) { m ->
      val w = m.value
      val lower = w.lowercase()
      if (w.length == 1 ||
        lower in mathFuncs ||
        (protectUnits && lower in ViNormalizerResources.measurementKeyVi)
      ) {
        w
      } else {
        w.map { it.toString() }.joinToString(" ")
      }
    }
  }

  private fun expandInlineMath(text: String): String {
    val wsRegex = Regex("""\s+""")
    return text.split('\n').joinToString("\n") { line ->
      val trimmed = line.trim()
      val toks = if (trimmed.isEmpty()) emptyList() else wsRegex.split(trimmed)
      if (toks.size < 2) return@joinToString line

      val classes = toks.map { classifyMathToken(it) }
      val mathy = BooleanArray(toks.size) { i ->
        val (base, conditional) = classes[i]
        if (!base) {
          false
        } else if (!conditional) {
          true
        } else {
          val prevOp = i > 0 && classes[i - 1].first && hasOperatorChar(toks[i - 1])
          val nextOp = i + 1 < toks.size && classes[i + 1].first && hasOperatorChar(toks[i + 1])
          prevOp || nextOp
        }
      }

      val out = ArrayList<String>(toks.size)
      var i = 0
      while (i < toks.size) {
        if (!mathy[i]) {
          out.add(toks[i])
          i++
          continue
        }
        var j = i
        while (j < toks.size && mathy[j]) j++
        val span = toks.subList(i, j).joinToString(" ")
        val strong = span.any(::isStrongMathChar)
        val strongNonEq = span.any { it != '=' && isStrongMathChar(it) }
        if ((j - i >= 2 && strong) || (j - i == 1 && strongNonEq)) {
          val parts = ArrayList<String>(j - i)
          for (k in 0 until (j - i)) {
            val prevNumeric = k == 0 || toks[i + k - 1].any { it in '0'..'9' }
            parts.add(splitMathToken(toks[i + k], prevNumeric))
          }
          var s = parts.joinToString(" ")
          s = reMathFactorial.replace(s, " giai thừa ")
          s = reMathBinMinus.replace(s, " trừ ")
          out.add(s)
        } else {
          out.add(span)
        }
        i = j
      }
      out.joinToString(" ")
    }
  }

  private val reContextTru = Regex(
    """(?<![\p{L}\p{N}])(bằng|tính|kết quả)\s+(\d+(?:[.,]\d+)?)\s*[-\u2013\u2014]\s*(\d+(?:[.,]\d+)?)(?![\p{L}\p{N}])""",
    RegexOption.IGNORE_CASE,
  )
  private val reContextTruPost = Regex(
    """(?<![\p{L}\p{N}])(\d+(?:[.,]\d+)?)\s*[-\u2013\u2014]\s*(\d+(?:[.,]\d+)?)\s+(bằng|tính|kết quả)(?![\p{L}\p{N}])""",
    RegexOption.IGNORE_CASE,
  )
  private val reContextDen = Regex(
    """(?<![\p{L}\p{N}])(từ|khoảng|trong)\s+(\d+(?:[.,]\d+)?)\s*[-\u2013\u2014]\s*(\d+(?:[.,]\d+)?)(?![\p{L}\p{N}])""",
    RegexOption.IGNORE_CASE,
  )
  private val reEqMinus = Regex("""([\d./]+)\s*[-\u2013\u2014]\s*([\d./]+)\s*=""")
  private val reEqNeg = Regex("""=\s*[-\u2013\u2014](\d+(?:[./]\d+)?)""")
  private val rePhoneWithDash = Regex("""\b(0\d{2,3})[\u2013\-\u2014](\d{3,4})[\u2013\-\u2014](\d{4})\b""")
  private val rePowerOfTenImplicit = Regex("""\b10\^([-+]?\d+)\b""")
  private val reToSang = Regex("""\s*(?:->|=>)\s*""")
  private val reMultiComma = Regex("""\b(\d+(?:,\d+){2,})\b""")
  private val reNumericDashGroups = Regex("""\b\d+(?:[\u2013\-\u2014]\d+){2,}\b""")
  private val rePhoneSpace = Regex("""\b0\d{2,3}(?:\s\d{3}){2}\b""")
  private val reRangePct = Regex("""(\d+(?:[.,]\d+)?)\s*[-–—]\s*(\d+(?:[.,]\d+)?)\s*%""")
  private val rePctNeg = Regex("""(?<![\d.,])[-–—]\s?(\d+(?:[.,]\d+)?)\s*%""")
  private val reAddrAbbr = Regex("""(?<![\p{L}\p{N}])([PQĐ])\.\s*(?=\d)""")
  private val reScoreKw = Regex(
    """(?<![\p{L}\p{N}])(thắng|thua|hòa|hoà|tỉ số|tỷ số|chung cuộc|đánh bại|cầm hòa|cầm hoà)\s+(\d{1,2})\s*[-–—]\s*(\d{1,2})(?![\p{L}\p{N}])""",
    RegexOption.IGNORE_CASE,
  )
  private val reScoreTeams = Regex(
    """(\p{Lu}\p{L}+(?:\s\p{Lu}\p{L}+)?)\s(\d{1,2})\s*[-–—]\s*(\d{1,2})\s(\p{Lu}\p{L}+)""",
  )
  private val scoreExclude = setOf(
    "điều", "khoản", "chương", "mục", "phần", "điểm", "tiết", "tập", "quyển",
    "hồi", "kỳ", "kì", "quý", "tháng", "ngày", "năm", "tuần", "từ", "khoảng",
    "trong", "bài", "câu", "trang", "dòng", "khóa", "khoá",
  )

  private val reHotline = Regex("""\b(1800|1900)[\s.\-–—]?(\d{3,6})\b""")
  private val reLandline = Regex("""(?<![\d.,])\(?(?:\+84\s?|0)\d{1,3}\)?\s\d{3,4}\s\d{3,4}(?!\d)""")
  private val reMoneyTr = Regex("""\b(\d{1,4})tr(\d)?(?![\p{L}\p{N}_])""")

  private val reRange = Regex(
    """(?<!\d)(?<!\d[,.])(?<![a-zA-Z])(\d{1,15}(?:[,.]\d{1,15})?)(\s*)[\u2013\-\u2014](\s*)(\d{1,15}(?:[,.]\d{1,15})?)(?!\d)(?![.,]\d)(?![a-zA-Z])""",
  )
  private val reDashToComma = Regex("""(?<=\s)[\u2013\-\u2014](?=\s)""")
  private val reMathMinusSup = Regex("""(?<=[\u00b2\u00b3\u2074\u2075\u2076\u2077\u2078\u2079\u207f\u2071])\s*[-\u2013\u2014]\s*""")
  private val reMathMinusCoef = Regex("""\s[-\u2013\u2014]\s(?=\d+[a-zA-Z])""")
  private val reMathMinusCoefL = Regex("""(?<=\d[a-zA-Z])\s[-\u2013\u2014]\s(?=\d)""")
  private val reNegVar1 = Regex("""(?<=[(\[{=\u00b1+*/\u00d7\u00f7])[-\u2013\u2014]((?:sin|cos|tan|cot|log|ln|lim)\b|[a-zA-Z]\b)""")
  private val reNegVar2 = Regex("""(?<=[(\[{=\u00b1+*/\u00d7\u00f7]\s)[-\u2013\u2014]((?:sin|cos|tan|cot|log|ln|lim)\b|[a-zA-Z]\b)""")
  private val reNegFunc = Regex("""(?<=\s)[-\u2013\u2014](?=(?:sin|cos|tan|cot|log|ln|lim)\b)""")
  private val reFactorialInline = Regex("""(?<=\b[0-9a-zA-Z])!(?=\s*[)=/,(+\u00d7*-])""")
  private val reSuperscriptRun = Regex("""[\u2070\u00b9\u00b2\u00b3\u2074\u2075\u2076\u2077\u2078\u2079]{2,}""")
  private val reSuperscriptSigned = Regex("""([\u207b\u207a])([\u2070\u00b9\u00b2\u00b3\u2074\u2075\u2076\u2077\u2078\u2079]+)""")

  private fun supDigits(s: String): String =
    s.map { c ->
      when (c) {
        '\u2070' -> '0'
        '\u00b9' -> '1'
        '\u00b2' -> '2'
        '\u00b3' -> '3'
        '\u2074' -> '4'
        '\u2075' -> '5'
        '\u2076' -> '6'
        '\u2077' -> '7'
        '\u2078' -> '8'
        else -> '9'
      }
    }.joinToString("")

  private val reSupUnit = Regex("""\b(km|cm|mm|m)\u00b2""")
  private val reSupUnit3 = Regex("""\b(km|cm|mm|m)\u00b3""")
  private val reChemDigitPrefix = Regex("""\b(\d)(?!H\d{2}\b)(?=[A-Z][a-z]|[A-Z][A-Z]?\d|[A-Z][A-Z][a-z])""")
  private val reMinusSingleVars = Regex("""\b([a-z])\s+[-–—]\s+([a-z])\b""")
  private val reFloatWithComma = Regex("""(?<![\d.])(\d+(?:\.\d{3})*),(\d+)(%)?""")
  private val reStripDotSep = Regex("""(?<![\d.])\d+(?:\.\d{3})+(?![\d.])""")
  private val reLongNum = Regex("""(?<!\d)(?<!\d[,.])([-–—]?)(\d{7,})(?!\d)(?![.,]\d)""")
  private val reCamelCase = Regex("""(?<=[a-z])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])""")
  private val rePotentialConcat = Regex("""\b[a-zA-Z]{3,}\b""")

  private val reWordish = Regex("""\b[a-zA-Z]{2,}\b""")

  private val reEarlyExceptions: Regex? by lazy {
    val keys = ViNormalizerResources.combinedExceptions.keys
      .filter { k ->
        '&' in k || (0 until k.length - 1).any { i ->
          k[i] in 'a'..'z' && k[i + 1] in 'A'..'Z'
        }
      }
      .map { Regex.escape(it) }
    if (keys.isEmpty()) null
    else Regex("""(?<![\p{L}\p{N}])(?:${keys.joinToString("|")})(?![\p{L}\p{N}])""")
  }

  private val reBrandNames: Regex? by lazy {
    val keys = ViNormalizerResources.brandNamesVi.keys
      .sortedByDescending { it.length }
    if (keys.isEmpty()) null
    else {
      val alts = keys.joinToString("|") { k -> Regex.escape(k).replace(" ", """\s+""") }
      Regex("""(?<![\p{L}\p{N}])(?:$alts)(?![\p{L}\p{N}])""", RegexOption.IGNORE_CASE)
    }
  }

  private data class Ctx(val viCtx: Boolean, val enCtx: Boolean)

  private fun stageDetectContext(text: String, forceVi: Boolean): Ctx {
    val viCtx = text.any { it.isLetter() && it.code >= 128 }
    val wordMatches = reWordish.findAll(text).toList()
    val lowercaseWordish = wordMatches.count { m -> m.value.any { it in 'a'..'z' } }
    val dictionaryWords = wordMatches.count { m ->
      m.value.all { it in 'a'..'z' } && m.value in EnTopWords.words
    }
    val enCtx = !forceVi && !viCtx && (lowercaseWordish >= 3 || dictionaryWords >= 2)
    return Ctx(viCtx = viCtx, enCtx = enCtx)
  }

  private fun stageEarlyLexical(text: String, ctx: Ctx): String {
    var out = SeaViMisc.expandWeekdayAbbr(text)
    out = EnNumberWords.expandSandwichDigits(out)
    if (ctx.enCtx) {
      out = EnNumberWords.englishPrenormalize(out)
    }
    return out
  }

  private fun stageSuperscripts(text: String): String {
    var out = reSupUnit.replace(text) { m -> "${m.groupValues[1]}2" }
    out = reSupUnit3.replace(out) { m -> "${m.groupValues[1]}3" }
    out = reSuperscriptSigned.replace(out) { m ->
      val sign = if (m.groupValues[1] == "\u207b") "trừ " else ""
      val digits = supDigits(m.groupValues[2])
      " mũ $sign${ViNumberWords.n2w(digits)} "
    }
    return reSuperscriptRun.replace(out) { m ->
      val digits = supDigits(m.value)
      " mũ ${ViNumberWords.n2w(digits)} "
    }
  }

  private fun stageMath(text: String, ctx: Ctx): String {
    if (ctx.enCtx) return text
    var out = expandInlineMath(text)
    out = reFactorialInline.replace(out, " giai thừa ")
    out = reNegFunc.replace(out, " âm ")
    return reMinusSingleVars.replace(out) { m -> "${m.groupValues[1]} trừ ${m.groupValues[2]}" }
  }

  private fun splitConcatenatedTerms(text: String): String {
    return rePotentialConcat.replace(text) { m ->
      val word = m.value
      val protected = if (word.any { it in 'a'..'z' }) {
        ViNormalizerResources.isChemicalFormula(word)
      } else {
        SeaViMisc.reAcronym.matches(word)
      }
      if (protected || word.lowercase() in ViNormalizerResources.measurementKeyVi) {
        word
      } else {
        reCamelCase.replace(word, " ")
      }
    }
  }

  private fun stageCodes(text: String, ctx: Ctx): String {
    if (ctx.enCtx) return text
    val out = SeaViMisc.expandCodesAndPlates(text)
    return reChemDigitPrefix.replace(out) { m -> "${m.groupValues[1]} " }
  }

  private fun stageArithmetic(text: String): String {
    var out = SeaViUnits.expandPowerOfTen(text)
    out = ViNumerical.reMultiply.replace(out) { m ->
      ViNumerical.expandMultiplyNumber(m.value)
    }
    out = reContextTru.replace(out) { m ->
      " ${m.groupValues[1]} ${m.groupValues[2]} trừ ${m.groupValues[3]} "
    }
    out = reContextTruPost.replace(out) { m ->
      " ${m.groupValues[1]} trừ ${m.groupValues[2]} ${m.groupValues[3]} "
    }
    out = reContextDen.replace(out) { m ->
      " ${m.groupValues[1]} ${m.groupValues[2]} đến ${m.groupValues[3]} "
    }
    out = reEqMinus.replace(out) { m ->
      "${m.groupValues[1]} trừ ${m.groupValues[2]} ="
    }
    return reEqNeg.replace(out) { m ->
      "= âm ${m.groupValues[1]}"
    }
  }

  private fun expandMoneySlang(text: String): String {
    return reMoneyTr.replace(text) { m ->
      val x = ViNumberWords.n2w(m.groupValues[1])
      val y = m.groupValues[2]
      if (y.isNotEmpty()) {
        " $x triệu ${ViNumberWords.n2w(y)} trăm nghìn "
      } else {
        " $x triệu "
      }
    }
  }

  private fun stageAbbreviations(text: String): String {
    var out = SeaViMisc.expandAbbreviations(text)
    out = reAddrAbbr.replace(out) { m ->
      when (m.groupValues[1]) {
        "P" -> " phường "
        "Q" -> " quận "
        else -> " đường "
      }
    }
    out = expandMoneySlang(out)
    return SeaViUnits.expandScientificNotation(out)
  }

  private fun expandScores(text: String): String {
    val res = reScoreKw.replace(text) { m ->
      "${m.groupValues[1]} ${ViNumberWords.n2w(m.groupValues[2])} ${ViNumberWords.n2w(m.groupValues[3])}"
    }
    return reScoreTeams.replace(res) { m ->
      val team1 = m.groupValues[1]
      val lastSpace = team1.lastIndexOf(' ')
      val last = (if (lastSpace >= 0) team1.substring(lastSpace + 1) else team1).lowercase()
      if (last in scoreExclude) {
        m.value
      } else {
        "$team1 ${ViNumberWords.n2w(m.groupValues[2])} ${ViNumberWords.n2w(m.groupValues[3])} ${m.groupValues[4]}"
      }
    }
  }

  private fun stagePercentScores(text: String): String {
    var out = reRangePct.replace(text) { m -> "${m.groupValues[1]} đến ${m.groupValues[2]}%" }
    out = rePctNeg.replace(out) { m -> " âm ${m.groupValues[1]}% " }
    return expandScores(out)
  }

  private fun stagePhones(text: String): String {
    val wsRegex = Regex("""\s+""")
    var out = reNumericDashGroups.replace(text) { m ->
      m.value.split('-', '\u2013', '\u2014').joinToString(", ") { ViNumberWords.n2wSingle(it) }
    }
    out = reLandline.replace(out) { m ->
      val matched = m.value
      val groups = matched.split(Regex("""[^0-9]+"""))
        .filter { it.isNotEmpty() }
        .map { ViNumberWords.n2wSingle(it) }
      val prefix = if ('+' in matched) "cộng " else ""
      " $prefix${groups.joinToString(", ")} "
    }
    out = rePhoneSpace.replace(out) { m ->
      wsRegex.split(m.value.trim()).joinToString(", ") { ViNumberWords.n2wSingle(it) }
    }
    out = rePhoneWithDash.replace(out) { m ->
      " ${ViNumberWords.n2wSingle(m.groupValues[1])}, ${ViNumberWords.n2wSingle(m.groupValues[2])}, ${ViNumberWords.n2wSingle(m.groupValues[3])} "
    }
    return reHotline.replace(out) { m ->
      " ${ViNumberWords.n2wSingle(m.groupValues[1])} ${ViNumberWords.n2wSingle(m.groupValues[2])} "
    }
  }

  private fun stageRangesSigns(text: String): String {
    var out = rePowerOfTenImplicit.replace(text) { m ->
      val exp = m.groupValues[1]
      if (exp.startsWith('-')) {
        "mười mũ trừ ${ViNumberWords.n2w(exp.substring(1))}"
      } else {
        "mười mũ ${ViNumberWords.n2w(exp.replace("+", ""))}"
      }
    }

    out = reRange.replace(out) { m ->
      val n1Raw = m.groupValues[1]
      val spaceBefore = m.groupValues[2]
      val spaceAfter = m.groupValues[3]
      val n2Raw = m.groupValues[4]
      if (spaceBefore.isNotEmpty() && spaceAfter.isEmpty()) {
        return@replace m.value
      }
      fun digits(s: String) = s.replace(",", "").replace(".", "").length
      if (abs(digits(n1Raw) - digits(n2Raw)) <= 1) {
        " $n1Raw đến $n2Raw "
      } else {
        " $n1Raw $n2Raw "
      }
    }

    out = reNegVar1.replace(out) { m -> " âm ${m.groupValues[1]} " }
    out = reNegVar2.replace(out) { m -> " âm ${m.groupValues[1]} " }
    out = reMathMinusSup.replace(out, " trừ ")
    out = reMathMinusCoef.replace(out, " trừ ")
    out = reMathMinusCoefL.replace(out, " trừ ")
    out = reDashToComma.replace(out, ",")
    return reToSang.replace(out, " sang ")
  }

  private fun stageUnits(text: String, ctx: Ctx): String {
    var out = SeaViUnits.expandScientificNotation(text)
    out = SeaViUnits.expandHeightWeight(out)
    out = SeaViMisc.expandSizeLabels(out, ctx.enCtx)
    out = SeaViUnits.expandCompoundUnits(out)
    out = SeaViUnits.expandUnitsAndCurrency(out)
    out = reLongNum.replace(out) { m ->
      val sign = if (m.groupValues[1].isEmpty()) "" else "âm "
      " $sign${ViNumberWords.n2wSingle(m.groupValues[2])} "
    }
    return SeaViUnits.fixEnglishStyleNumbers(out)
  }

  private fun stageDecimals(text: String): String {
    var out = reMultiComma.replace(text) { m ->
      m.groupValues[1].split(',').joinToString(" phẩy ") { ViNumberWords.n2wDecimal(it) }
    }
    out = reFloatWithComma.replace(out) { m ->
      val intPart = ViNumberWords.n2w(m.groupValues[1].replace(".", ""))
      val decPart = m.groupValues[2].trimEnd('0')
      val base = if (decPart.isEmpty()) {
        intPart
      } else {
        "$intPart phẩy ${ViNumberWords.n2wDecimal(decPart)}"
      }
      val pct = if (m.groupValues[3].isNotEmpty()) " phần trăm" else ""
      " $base$pct "
    }
    return reStripDotSep.replace(out) { m -> m.value.replace(".", "") }
  }

  private fun stageResidual(text: String, ctx: Ctx): String {
    var out = SeaViMisc.normalizeOthers(text, ctx.enCtx)
    out = ViNumerical.normalizeNumberVi(out)
    return reDoubleAm.replace(out) { m ->
      val next = m.groupValues[1]
      if (next.lowercase() in SeaViDateTime.numWords) {
        "âm $next"
      } else {
        m.value
      }
    }
  }

  private fun cleanupWhitespace(text: String): String {
    var res = reMultiDot.replace(text, ".")
    res = reMultiBang.replace(res) { m -> m.groupValues[1] }
    res = reExtraSpaces.replace(res, " ")
    res = reExtraCommas.replace(res, ",")
    res = reCommaBeforePunct.replace(res) { m -> m.groupValues[1] }
    res = reSpaceBeforePunct.replace(res) { m -> m.groupValues[1] }
    res = SeaG2pPuncNorm.collapsePunctRuns(res)
    res = reMissingSpaceAfterPunct.replace(res) { m -> "${m.groupValues[1]} ${m.groupValues[2]}" }
    return res.trim().trim(',')
  }

  fun sanitizeUnicode(text: String): String {
    val out = StringBuilder(text.length)
    for (c in text) {
      when (c) {
        '\u2018', '\u2019' -> out.append('\'')
        '\u2010', '\u2011' -> out.append('-')
        '\u27E8' -> out.append('(')
        '\u27E9' -> out.append(')')
        '\u2103' -> out.append("°C")
        '\u2109' -> out.append("°F")
        '\u200B', '\u200C', '\u00AD' -> out.append(' ')
        '\u200D', '\u2060', '\uFEFF', '\u034F', '\u180E' -> Unit
        '\n', '\r', '\t' -> out.append(c)
        else -> {
          if (c.isWhitespace()) out.append(' ')
          else if (!c.isISOControl()) out.append(c)
        }
      }
    }
    return out.toString()
  }

  fun cleanVietnameseText(text: String, forceVi: Boolean = false): String {
    val maskMap = ArrayList<Pair<String, String>>()
    var currentText = text

    val ctx = stageDetectContext(text, forceVi)
    val viCtx = ctx.viCtx
    val enCtx = ctx.enCtx

    fun protect(original: String): String {
      val idx = maskMap.size
      val raw = "mask${idx.toString().padStart(4, '0')}mask"
      val mask = raw.map { c ->
        if (c in '0'..'9') ('a'.code + (c - '0')).toChar() else c
      }.joinToString("")
      maskMap.add(mask to original)
      return mask
    }

    currentText = reEntoken.replace(currentText) { m ->
      protect(m.value.lowercase())
    }

    currentText = SeaViTechnical.reEmail.replace(currentText) { m ->
      val value = SeaViTechnical.normalizeEmails(m.value, viCtx, enCtx)
      protect(value)
    }

    currentText = SeaViTechnical.reTechnical.replace(currentText) { m ->
      val orig = m.value
      if ('-' in orig &&
        orig.all { (it in 'a'..'z' || it in 'A'..'Z') || it == '-' } &&
        orig.any { it in 'a'..'z' }
      ) {
        return@replace orig.replace('-', ' ')
      }
      val value = if (!enCtx && SeaViMisc.reAcronymsExceptions.containsMatchIn(orig)) {
        ViNormalizerResources.combinedExceptions[orig] ?: orig
      } else {
        SeaViTechnical.normalizeTechnical(orig, viCtx, enCtx)
      }
      protect(value)
    }

    reEarlyExceptions?.let { re ->
      currentText = re.replace(currentText) { m ->
        val orig = m.value
        val value = ViNormalizerResources.combinedExceptions[orig] ?: orig
        protect(value)
      }
    }

    fun maskBrands(input: String): String {
      if (enCtx) return input
      val re = reBrandNames ?: return input
      val wsRegex = Regex("""\s+""")
      return re.replace(input) { m ->
        val orig = m.value
        val key = wsRegex.split(orig.trim()).joinToString(" ").lowercase()
        val value = ViNormalizerResources.brandNamesVi[key] ?: orig
        protect(value)
      }
    }

    currentText = maskBrands(currentText)
    currentText = stageEarlyLexical(currentText, ctx)
    currentText = stageSuperscripts(currentText)
    currentText = stageMath(currentText, ctx)
    currentText = splitConcatenatedTerms(currentText)
    currentText = maskBrands(currentText)
    currentText = stageCodes(currentText, ctx)
    currentText = stageArithmetic(currentText)
    currentText = stageAbbreviations(currentText)
    currentText = stagePercentScores(currentText)
    currentText = SeaViDateTime.normalizeDate(currentText)
    currentText = SeaViDateTime.normalizeTime(currentText)
    currentText = stagePhones(currentText)
    currentText = stageRangesSigns(currentText)
    currentText = stageUnits(currentText, ctx)
    currentText = stageDecimals(currentText)
    currentText = stageResidual(currentText, ctx)

    currentText = reInternalEnTag.replace(currentText) { m ->
      protect(m.value)
    }

    if (!enCtx) {
      currentText = SeaViMisc.expandStandaloneLetters(currentText)
    }

    if ('.' in currentText) {
      currentText = reDotBetweenDigits.replace(currentText) { m ->
        "${m.groupValues[1]} chấm ${m.groupValues[2]}"
      }
    }

    for ((mask, original) in maskMap) {
      currentText = currentText.replace(mask, original)
      currentText = currentText.replace(mask.lowercase(), original)
    }

    currentText = currentText
      .replace("__start_en__", "<en>")
      .replace("__end_en__", "</en>")
      .replace('_', ' ')
      .replace('-', ' ')
    currentText = cleanupWhitespace(currentText)
    return currentText.lowercase()
  }

  fun normalize(text: String, puncNorm: Boolean = false): String {
    if (text.isEmpty()) return ""

    val composed = Normalizer.normalize(sanitizeUnicode(text), Normalizer.Form.NFC)
    val stripped = SeaG2pMarkdown.stripMarkdown(composed)
    val folded = ViNormalizerResources.foldForeignLetters(stripped)
    var currentText = reEllipsis.replace(folded, ".")

    currentText = reLn.replace(currentText, "log")

    val hadMath = "<math>" in currentText.lowercase()
    if (hadMath) {
      currentText = reMathTag.replace(currentText) { m ->
        var inner = splitMathLetters(m.groupValues[1])
        inner = reMathFactorial.replace(inner, " giai thừa ")
        inner = reMathBinMinus.replace(inner, " trừ ")
        inner = reLeadNeg.replace(inner.trimStart()) { lead -> "âm ${lead.groupValues[1]}" }
        " $inner "
      }
    }

    val enContents = ArrayList<String>()
    currentText = reEnTag.replace(currentText) { m ->
      val idx = enContents.size
      enContents.add(m.value)
      "ENTOKEN$idx"
    }

    currentText = cleanVietnameseText(currentText, forceVi = hadMath)
    currentText = reExtraSpaces.replace(currentText, " ").trim()

    if (enContents.isNotEmpty()) {
      for (idx in enContents.indices.reversed()) {
        currentText = currentText.replace("entoken$idx", enContents[idx])
      }
    }

    val result = reExtraSpaces.replace(currentText, " ").trim()
    return if (puncNorm) SeaG2pPuncNorm.applyPuncNorm(result) else result
  }
}
