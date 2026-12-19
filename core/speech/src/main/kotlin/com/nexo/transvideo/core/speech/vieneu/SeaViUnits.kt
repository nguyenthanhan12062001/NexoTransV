package com.nexo.transvideo.core.speech.vieneu

import kotlin.math.abs

/**
 * Measurement units and currencies — pipeline stage 13.
 * Ported cleanly from `sea-g2p/src/lang/vi/units.rs`.
 */
internal object SeaViUnits {
  private const val NUMERIC_P = """(\d+(?:[.,]\d+)*)"""
  private const val MAGNITUDE_P = """(?:\s*(tỷ|triệu|nghìn|ngàn))?"""

  private val allUnitsMap: Map<String, String> by lazy {
    val m = LinkedHashMap<String, String>()
    for ((k, v) in ViNormalizerResources.measurementKeyVi) {
      m[k.lowercase()] = v
    }
    for ((k, v) in ViNormalizerResources.currencyKey) {
      if (k != "%") {
        m[k.lowercase()] = v
      }
    }
    m["m"] = "mét"
    m
  }

  private val unitsRePattern: String by lazy {
    val keys = ArrayList<String>(
      ViNormalizerResources.measurementKeyVi.size + ViNormalizerResources.currencyKey.size,
    )
    keys.addAll(ViNormalizerResources.measurementKeyVi.keys)
    for (k in ViNormalizerResources.currencyKey.keys) {
      if (k != "%") keys.add(k)
    }
    keys.sortByDescending { it.length }
    keys.joinToString("|") { Regex.escape(it) }
  }

  private val reCompoundUnit by lazy {
    Regex(
      """(?<![\p{L}\p{N}])$NUMERIC_P?\s*([a-zμµ²³°]+)/([a-zμµ²³°0-9]+)(?![\p{L}\p{N}])""",
      RegexOption.IGNORE_CASE,
    )
  }

  private val reUnitsWithNum by lazy {
    Regex(
      """(?<![a-zA-Z\d.,])$NUMERIC_P$MAGNITUDE_P\s*($unitsRePattern)(?![\p{L}\p{N}])""",
      RegexOption.IGNORE_CASE,
    )
  }

  private val reStandaloneUnit by lazy {
    val safe = listOf("km", "cm", "mm", "kg", "mg", "usd", "vnd", "ph", "mmhg", "cmh2o")
    Regex(
      """(?<![\d.,])(?<![\p{L}\p{N}])(${safe.joinToString("|")})(?![\p{L}\p{N}])""",
      RegexOption.IGNORE_CASE,
    )
  }

  private val reCurrencyPrefixSymbol = Regex(
    """([$€¥£₩₫])\s*$NUMERIC_P$MAGNITUDE_P(?:([MBK])(?![\p{L}\p{N}]))?""",
    RegexOption.IGNORE_CASE,
  )

  private val reCurrencySuffixSymbol = Regex(
    """$NUMERIC_P$MAGNITUDE_P([$€¥£₩₫])""",
    RegexOption.IGNORE_CASE,
  )

  private val rePercentage = Regex("""$NUMERIC_P\s*%""", RegexOption.IGNORE_CASE)

  private val reEnglishStyleNumbers = Regex(
    """(?<![\p{L}\p{N}])\d{1,3}(?:,\d{3})+(?:\.\d+)?(?![\p{L}\p{N}])""",
  )

  private val rePowerOfTen = Regex(
    """(?<![\p{L}\p{N}])(\d+(?:[.,]\d+)?)\s*[x*×]\s*10\^([-+]?\d+)(?![\p{L}\p{N}])""",
    RegexOption.IGNORE_CASE,
  )

  private val reScientificNotation = Regex(
    """([-\u2013\u2014])?(\d+(?:[.,]\d+)?e[+-]?\d+)""",
    RegexOption.IGNORE_CASE,
  )

  private val reHeight = Regex(
    """(?<![\d.,a-zA-Z])(\d{1,2})m(\d{2}|[01456789])(?!\d|[.,]\d)""",
  )

  private val reWeight = Regex(
    """(?<![\d.,a-zA-Z])(\d{1,2})kg(\d{1,2})(?!\d|[.,]\d)""",
  )

  private val containerLeadWords = setOf(
    "chai", "bình", "thùng", "can", "xô", "bồn", "két", "lu", "ấm", "nồi",
    "tích", "chứa", "đựng", "đổ", "uống",
  )

  private fun expandScientific(numStr: String): String {
    val eIdx = numStr.lowercase().indexOf('e')
    if (eIdx < 0) return ViNumberWords.n2w(numStr)
    val base = numStr.substring(0, eIdx)
    val exp = numStr.substring(eIdx + 1)

    val baseNorm = when {
      '.' in base -> {
        val parts = base.split('.')
        val decPart = parts.getOrElse(1) { "" }.trimEnd('0')
        if (decPart.isNotEmpty()) {
          "${ViNumberWords.n2w(parts[0])} chấm ${ViNumberWords.n2wDecimal(decPart)}"
        } else {
          ViNumberWords.n2w(parts[0])
        }
      }
      ',' in base -> {
        val parts = base.split(',')
        val decPart = parts.getOrElse(1) { "" }.trimEnd('0')
        if (decPart.isNotEmpty()) {
          "${ViNumberWords.n2w(parts[0])} phẩy ${ViNumberWords.n2wDecimal(decPart)}"
        } else {
          ViNumberWords.n2w(parts[0])
        }
      }
      else -> ViNumberWords.n2w(base.replace(",", "").replace(".", ""))
    }

    val expVal = exp.trimStart('+')
    val expNorm = if (expVal.startsWith('-')) {
      "trừ ${ViNumberWords.n2w(expVal.substring(1))}"
    } else {
      ViNumberWords.n2w(expVal)
    }
    return "$baseNorm nhân mười mũ $expNorm"
  }

  private fun expandMixedSep(numStr: String): String {
    val rDot = numStr.lastIndexOf('.').coerceAtLeast(0)
    val rComma = numStr.lastIndexOf(',').coerceAtLeast(0)
    val parts = if (rDot > rComma) {
      numStr.replace(",", "").split('.')
    } else {
      numStr.replace(".", "").split(',')
    }
    if (parts.size < 2) {
      return ViNumberWords.n2w(numStr.replace(",", "").replace(".", ""))
    }
    val decPart = parts[1].trimEnd('0')
    return if (decPart.isEmpty()) {
      ViNumberWords.n2w(parts[0])
    } else {
      "${ViNumberWords.n2w(parts[0])} phẩy ${ViNumberWords.n2wDecimal(decPart)}"
    }
  }

  private fun expandSingleSep(numStr: String): String {
    if (',' in numStr) {
      val parts = numStr.split(',')
      if (parts.size > 2 || (parts.size == 2 && parts[1].length == 3)) {
        return ViNumberWords.n2w(numStr.replace(",", ""))
      }
      val decPart = parts[1].trimEnd('0')
      return if (decPart.isEmpty()) {
        ViNumberWords.n2w(parts[0])
      } else {
        "${ViNumberWords.n2w(parts[0])} phẩy ${ViNumberWords.n2wDecimal(decPart)}"
      }
    }

    val parts = numStr.split('.')
    if (parts.size > 2 || (parts.size == 2 && parts[1].length == 3)) {
      return ViNumberWords.n2w(numStr.replace(".", ""))
    }
    val decPart = parts.getOrElse(1) { "" }.trimEnd('0')
    return if (decPart.isEmpty()) {
      ViNumberWords.n2w(parts[0])
    } else {
      "${ViNumberWords.n2w(parts[0])} chấm ${ViNumberWords.n2wDecimal(decPart)}"
    }
  }

  fun expandNumberWithSep(numStr: String): String {
    if (numStr.isEmpty()) return ""
    if (numStr.contains('e', ignoreCase = true)) {
      return expandScientific(numStr)
    }
    if (',' in numStr && '.' in numStr) {
      return expandMixedSep(numStr)
    }
    if (',' in numStr || '.' in numStr) {
      return expandSingleSep(numStr)
    }
    return ViNumberWords.n2w(numStr)
  }

  fun expandHeightWeight(text: String): String {
    val res = reWeight.replace(text) { m ->
      " ${ViNumberWords.n2w(m.groupValues[1])} ki lô gam ${ViNumberWords.n2w(m.groupValues[2])} "
    }
    return reHeight.replace(res) { m ->
      " ${ViNumberWords.n2w(m.groupValues[1])} mét ${ViNumberWords.n2w(m.groupValues[2])} "
    }
  }

  private fun lastWordBefore(text: String, pos: Int): String {
    val prefix = text.substring(0, pos).trimEnd()
    if (prefix.isEmpty()) return ""
    val idx = prefix.lastIndexOfAny(charArrayOf(' ', '\t', '\n', '\r'))
    val tok = if (idx >= 0) prefix.substring(idx + 1) else prefix
    return tok.trim { !it.isLetterOrDigit() }.lowercase()
  }

  private fun firstWordAfter(text: String, pos: Int): String {
    val suffix = text.substring(pos).trimStart()
    if (suffix.isEmpty()) return ""
    val idx = suffix.indexOfAny(charArrayOf(' ', '\t', '\n', '\r'))
    val tok = if (idx >= 0) suffix.substring(0, idx) else suffix
    return tok.trim { !it.isLetterOrDigit() }.lowercase()
  }

  private fun collapseJoin(vararg parts: String): String =
    parts.filter { it.isNotEmpty() }.joinToString(" ").replace("  ", " ").trim()

  fun expandUnitsAndCurrency(text: String): String {
    var result = text

    result = reCurrencyPrefixSymbol.replace(result) { m ->
      val symbol = m.groupValues[1]
      val num = m.groupValues[2]
      val mag = m.groupValues[3]
      val suffix = m.groupValues[4]
      val magWord = when (suffix.uppercase()) {
        "M" -> "triệu"
        "B" -> "tỷ"
        "K" -> "nghìn"
        else -> mag
      }
      val full = ViNormalizerResources.currencySymbolMap[symbol].orEmpty()
      collapseJoin(expandNumberWithSep(num), magWord, full)
    }

    result = reCurrencySuffixSymbol.replace(result) { m ->
      val num = m.groupValues[1]
      val mag = m.groupValues[2]
      val symbol = m.groupValues[3]
      val full = ViNormalizerResources.currencySymbolMap[symbol].orEmpty()
      collapseJoin(expandNumberWithSep(num), mag, full)
    }

    result = rePercentage.replace(result) { m ->
      "${expandNumberWithSep(m.groupValues[1])} phần trăm"
    }

    val unitsSrc = result
    result = reUnitsWithNum.replace(unitsSrc) { m ->
      val num = m.groupValues[1]
      val mag = m.groupValues[2]
      val unit = m.groupValues[3]

      val isUpperSingle = unit.length == 1 && unit[0] in 'A'..'Z'
      if (isUpperSingle && unit != "W") {
        val isDecimal = '.' in num || ',' in num
        val lead = lastWordBefore(unitsSrc, m.range.first)
        val literOk = unit == "L" && lead in containerLeadWords
        if (unit in setOf("G", "M", "B", "K") || !(isDecimal || literOk)) {
          return@replace m.value
        }
      }

      if (unit.length == 1) {
        val after = firstWordAfter(unitsSrc, m.range.last + 1)
        if (after.length == 1 && after[0].let { it in 'a'..'z' || it in 'A'..'Z' } && after != "x") {
          return@replace m.value
        }
      }

      val full = if (unit == "m") {
        "mét"
      } else {
        allUnitsMap[unit.lowercase()] ?: unit
      }
      collapseJoin(expandNumberWithSep(num), mag, full)
    }

    result = reStandaloneUnit.replace(result) { m ->
      val unit = m.groupValues[1]
      " ${allUnitsMap[unit.lowercase()] ?: unit} "
    }

    return result
  }

  fun expandCompoundUnits(text: String): String {
    return reCompoundUnit.replace(text) { m ->
      val numStr = m.groupValues[1]
      val u1Raw = m.groupValues[2]
      val u2Raw = m.groupValues[3]

      fun getUnit(u: String): String {
        if (u == "M") return "triệu"
        if (u == "m") return "mét"
        return allUnitsMap[u.lowercase()] ?: u
      }

      if (numStr.isEmpty()) {
        val u1Lower = u1Raw.lowercase()
        val u2Lower = u2Raw.lowercase()
        val u1IsUnit = u1Lower in allUnitsMap
        val u2IsUnit = u2Lower in allUnitsMap

        if (u1Raw.length == 1 && u2Raw.length == 1 && (!u1IsUnit || !u2IsUnit)) {
          val l1 = ViNormalizerResources.viLetterNames[u1Lower] ?: u1Raw
          val l2 = ViNormalizerResources.viLetterNames[u2Lower] ?: u2Raw
          " $l1 trên $l2 "
        } else if (u1IsUnit && u2IsUnit) {
          " ${getUnit(u1Raw)} trên ${getUnit(u2Raw)} "
        } else {
          m.value
        }
      } else {
        val num = expandNumberWithSep(numStr)
        "$num ${getUnit(u1Raw)} trên ${getUnit(u2Raw)} "
      }
    }
  }

  fun fixEnglishStyleNumbers(text: String): String {
    return reEnglishStyleNumbers.replace(text) { m ->
      val valStr = m.value
      val hasComma = ',' in valStr
      val hasDot = '.' in valStr
      val commaCount = valStr.count { it == ',' }
      if (commaCount > 1 || (hasComma && hasDot && valStr.indexOf(',') < valStr.indexOf('.'))) {
        if (hasDot) valStr.replace(",", "").replace('.', ',') else valStr.replace(",", "")
      } else if (hasComma && hasDot) {
        valStr.replace(",", "").replace('.', ',')
      } else {
        valStr
      }
    }
  }

  fun expandPowerOfTen(text: String): String {
    return rePowerOfTen.replace(text) { m ->
      val base = m.groupValues[1]
      val exp = m.groupValues[2]
      val baseNorm = expandNumberWithSep(base)
      val expVal = exp.replace("+", "")
      val expNorm = if (expVal.startsWith('-')) {
        "trừ ${ViNumberWords.n2w(expVal.substring(1))}"
      } else {
        ViNumberWords.n2w(expVal)
      }
      " $baseNorm nhân mười mũ $expNorm "
    }
  }

  fun expandScientificNotation(text: String): String {
    return reScientificNotation.replace(text) { m ->
      val neg = m.groupValues[1]
      val numStr = m.groupValues[2]
      val expanded = expandNumberWithSep(numStr)
      if (neg.isNotEmpty()) {
        " âm $expanded "
      } else {
        " $expanded "
      }
    }
  }
}
