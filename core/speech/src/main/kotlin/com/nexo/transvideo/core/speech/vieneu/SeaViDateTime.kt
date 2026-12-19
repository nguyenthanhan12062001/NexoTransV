package com.nexo.transvideo.core.speech.vieneu

/**
 * Dates and clock times — pipeline stage 10.
 * Ported cleanly from `sea-g2p/src/lang/vi/datestime.rs`.
 */
internal object SeaViDateTime {
  private val dayInMonth = intArrayOf(31, 29, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)
  private const val DATE_SEP = """(\/|-|\.)"""
  private const val SHORT_DATE_SEP = """(\/|-)"""

  private val reFullDate = Regex(
    """(?<![a-zA-Z\d])(?<![a-zA-Z\d][.,])(\d{1,2})$DATE_SEP(\d{1,2})$DATE_SEP(\d{4})(?!\d|[.,]\d)""",
  )

  private val reYyyyMmDd = Regex(
    """(?<![a-zA-Z\d])(?<![a-zA-Z\d][.,])(\d{4})-(\d{2})-(\d{2})(?!\d|[.,]\d)""",
  )

  private val reIsoFix = Regex("""(\d{2})T(\d{2})|(\d{2})Z(?![\p{L}\p{N}])""")

  private val reDayMonth = Regex(
    """(?<![a-zA-Z\d])(?<![a-zA-Z\d][.,])(\d{1,2})$SHORT_DATE_SEP(\d{1,2})(?!\d|[.,]\d)""",
  )

  private val reMonthYear = Regex(
    """(?<![a-zA-Z\d])(?<![a-zA-Z\d][.,])(\d{1,2})$DATE_SEP(\d{4})(?!\d|[.,]\d)""",
  )

  private val rePeriodYear = Regex(
    """(?<![\p{L}\p{N}])([a-zA-Z]\d*)/(\d{4})(?![\p{L}\p{N}])""",
    RegexOption.IGNORE_CASE,
  )

  private val reQuyYear = Regex(
    """(?<![\p{L}\p{N}])(quý)\s+(\d{1,2}|IV|III|II|I)\s*/\s*(\d{4})(?![\p{L}\p{N}])""",
    RegexOption.IGNORE_CASE,
  )

  private val reFullTime = Regex(
    """(?<![\p{L}\p{N}])(\d+)(g|:|h)(\d{1,2})(p|:|m)(\d{1,2})(?:\s*(giây|s|g))?(?![\p{L}\p{N}])""",
    RegexOption.IGNORE_CASE,
  )

  private val reTime = Regex(
    """(?<![\p{L}\p{N}])(\d+)(g|h|:)(\d{1,2})(?:\s*(phút|p|m|giây|s|g))?(?![\p{L}\p{N}])(?![.,]\d)""",
    RegexOption.IGNORE_CASE,
  )

  private val reHourContext = Regex(
    """(?<![\p{L}\p{N}])(\d+)g\s*(sáng|trưa|chiều|tối|khuya)(?![\p{L}\p{N}])""",
    RegexOption.IGNORE_CASE,
  )

  private val reLucHour = Regex(
    """(?<![\p{L}\p{N}])lúc\s*(\d+)g(?![\p{L}\p{N}])""",
    RegexOption.IGNORE_CASE,
  )

  val numWords: Set<String> = setOf(
    "không", "một", "hai", "ba", "bốn", "năm", "sáu", "bảy", "tám", "chín",
    "mười", "mươi", "mốt", "lăm", "tư", "trăm", "nghìn", "ngàn", "triệu", "tỷ",
  )

  private val reDateRange = Regex(
    """(?<![\p{L}\p{N}])(từ|ngày|hôm)\s+(\d{1,2})/(\d{1,2})\s*(đến hết|đến|tới|-|–)\s*(\d{1,2})/(\d{1,2})(?![\p{L}\p{N}])""",
    RegexOption.IGNORE_CASE,
  )

  private val reRedundantNgay = Regex("""(?<![\p{L}\p{N}])ngày\s+ngày\s+(\S+)""", RegexOption.IGNORE_CASE)
  private val reRedundantThang = Regex("""(?<![\p{L}\p{N}])tháng\s+tháng\s+(\S+)""", RegexOption.IGNORE_CASE)
  private val reRedundantNam = Regex("""(?<![\p{L}\p{N}])năm\s+năm\s+(\S+)""", RegexOption.IGNORE_CASE)
  private val reRedundantHomNgay = Regex("""(?<![\p{L}\p{N}])hôm\s+ngày\s+(\S+)""", RegexOption.IGNORE_CASE)
  private val reRedundantMungNgay = Regex("""(?<![\p{L}\p{N}])(mùng|mồng)\s+ngày\s+(\S+)""", RegexOption.IGNORE_CASE)

  private val trimContextChars = charArrayOf(',', '.', '!', '?', ';', '(', ')', '[', ']', '{', '}')
  private val wsRegex = Regex("""\s+""")
  private val mathSymbols = setOf("+", "-", "*", "x", "×", "/", "=", ">", "<", "≥", "≤", "≈", "±")

  private fun dedupLead(text: String, regex: Regex, keep: String): String {
    return regex.replace(text) { m ->
      val next = m.groupValues[1]
      if (next.lowercase() in numWords) {
        "$keep $next"
      } else {
        m.value
      }
    }
  }

  private fun isValidDate(day: String, month: String): Boolean {
    val d = day.toIntOrNull() ?: 0
    val m = month.toIntOrNull() ?: 0
    return m in 1..12 && d in 1..dayInMonth[m - 1]
  }

  private fun getContextWords(text: String, start: Int, end: Int, windowSize: Int): List<String> {
    val leftSlice = text.substring(0, start).trim()
    val rightSlice = text.substring(end).trim()
    val leftPart = if (leftSlice.isEmpty()) emptyList() else wsRegex.split(leftSlice)
    val rightPart = if (rightSlice.isEmpty()) emptyList() else wsRegex.split(rightSlice)

    val context = ArrayList<String>(windowSize * 2)
    val leftStart = (leftPart.size - windowSize).coerceAtLeast(0)
    for (i in leftStart until leftPart.size) {
      context.add(leftPart[i].trim(*trimContextChars).lowercase())
    }
    val rightLimit = rightPart.size.coerceAtMost(windowSize)
    for (i in 0 until rightLimit) {
      context.add(rightPart[i].trim(*trimContextChars).lowercase())
    }
    return context
  }

  private fun normTimePart(s: String): String {
    val trimmed = s.trimStart('0')
    return trimmed.ifEmpty { "0" }
  }

  private fun monthWord(m: Int): String =
    if (m == 4) "tư" else ViNumberWords.n2w(m.toString())

  fun normalizeDate(text: String): String {
    var result = text

    result = reQuyYear.replace(result) { m ->
      val q = m.groupValues[2]
      val qNum = if (q.all { it in '0'..'9' }) {
        q
      } else {
        SeaViMisc.romanToInt(q.uppercase()).toString()
      }
      "quý ${ViNumberWords.n2w(qNum)} năm ${ViNumberWords.n2w(m.groupValues[3])}"
    }

    result = reIsoFix.replace(result) { m ->
      val g1 = m.groupValues[1]
      if (g1.isNotEmpty()) {
        "$g1 T ${m.groupValues[2]}"
      } else {
        "${m.groupValues[3]} Z "
      }
    }

    result = reYyyyMmDd.replace(result) { m ->
      val year = m.groupValues[1]
      val month = m.groupValues[2]
      val day = m.groupValues[3]
      if (isValidDate(day, month)) {
        val dInt = day.toIntOrNull() ?: 0
        val mInt = month.toIntOrNull() ?: 0
        "ngày ${ViNumberWords.n2w(dInt.toString())} tháng ${monthWord(mInt)} năm ${ViNumberWords.n2w(year)}"
      } else {
        m.value
      }
    }

    result = rePeriodYear.replace(result) { m ->
      val code = m.groupValues[1]
      val year = m.groupValues[2]
      val codeLower = code.lowercase()
      val prefix = if (codeLower.startsWith('q') && code.length <= 2) {
        val qNum = code.substring(1)
        "quý ${if (qNum.isEmpty()) "" else ViNumberWords.n2w(qNum)}"
      } else {
        val parts = ArrayList<String>(code.length)
        for (c in code) {
          val cl = c.lowercaseChar().toString()
          if (c in '0'..'9') {
            parts.add(ViNumberWords.n2w(c.toString()))
          } else {
            parts.add(ViNormalizerResources.viLetterNames[cl] ?: cl)
          }
        }
        parts.joinToString(" ")
      }
      "${prefix.trim()} ${ViNumberWords.n2wDecimal(year)}"
    }

    result = reFullDate.replace(result) { m ->
      val day = m.groupValues[1]
      val month = m.groupValues[3]
      val year = m.groupValues[5]
      if (isValidDate(day, month)) {
        val dInt = day.toIntOrNull() ?: 0
        val mInt = month.toIntOrNull() ?: 0
        "ngày ${ViNumberWords.n2w(dInt.toString())} tháng ${monthWord(mInt)} năm ${ViNumberWords.n2w(year)}"
      } else {
        " ${ViNumberWords.n2w(day)} trên ${ViNumberWords.n2w(month)} trên ${ViNumberWords.n2w(year)} "
      }
    }

    result = reMonthYear.replace(result) { m ->
      val mVal = m.groupValues[1].toIntOrNull() ?: 0
      val yVal = m.groupValues[3].toIntOrNull() ?: 0
      if (mVal in 1..12 && yVal <= 2500) {
        "tháng ${monthWord(mVal)} năm ${ViNumberWords.n2w(yVal.toString())}"
      } else {
        m.value
      }
    }

    result = reDateRange.replace(result) { m ->
      val d1 = m.groupValues[2]
      val m1 = m.groupValues[3]
      val d2 = m.groupValues[5]
      val m2 = m.groupValues[6]
      if (!isValidDate(d1, m1) || !isValidDate(d2, m2)) {
        return@replace m.value
      }
      fun mon(ms: String): String = monthWord(ms.toIntOrNull() ?: 0)
      fun day(ds: String): String = ViNumberWords.n2w((ds.toIntOrNull() ?: 0).toString())
      "${m.groupValues[1]} ngày ${day(d1)} tháng ${mon(m1)} ${m.groupValues[4]} ngày ${day(d2)} tháng ${mon(m2)}"
    }

    val currentText = result
    result = reDayMonth.replace(currentText) { m ->
      val fullMatch = m.value
      val dayStr = m.groupValues[1]
      val sep = m.groupValues[2]
      val monthStr = m.groupValues[3]
      val joiner = if (sep == "-") "đến" else "trên"
      val a = dayStr.toIntOrNull() ?: 0
      val b = monthStr.toIntOrNull() ?: 0

      val contextWords = getContextWords(currentText, m.range.first, m.range.last + 1, 3)
      val isValid = isValidDate(dayStr, monthStr)

      val monthHasLeadingZero = monthStr.startsWith('0') && monthStr.length > 1
      val dayHasLeadingZero = dayStr.startsWith('0') && dayStr.length > 1
      if (isValid && (monthHasLeadingZero || dayHasLeadingZero)) {
        return@replace "ngày ${ViNumberWords.n2w(a.toString())} tháng ${monthWord(b)}"
      }

      val leftPart = currentText.substring(0, m.range.first).trimEnd()
      val leadWord = if (leftPart.isEmpty()) {
        ""
      } else {
        val lastSpace = leftPart.lastIndexOfAny(charArrayOf(' ', '\t', '\n', '\r'))
        val raw = if (lastSpace >= 0) leftPart.substring(lastSpace + 1) else leftPart
        raw.trim { !it.isLetterOrDigit() }.lowercase()
      }

      if (isValid && leadWord in ViNormalizerResources.dateLeadWords) {
        return@replace "ngày ${ViNumberWords.n2w(a.toString())} tháng ${monthWord(b)}"
      }

      if (isValid && contextWords.any { it in ViNormalizerResources.dateKeywords }) {
        return@replace "ngày ${ViNumberWords.n2w(a.toString())} tháng ${monthWord(b)}"
      }

      if (contextWords.any { it in ViNormalizerResources.mathKeywords } ||
        contextWords.any { it in mathSymbols }
      ) {
        return@replace "${ViNumberWords.n2w(dayStr)} trên ${ViNumberWords.n2w(monthStr)}"
      }

      if (!isValid) {
        return@replace if (dayStr.startsWith('0') || monthStr.startsWith('0')) {
          "${ViNumberWords.n2w(dayStr)} $joiner ${ViNumberWords.n2w(monthStr)}"
        } else {
          fullMatch
        }
      }

      "${ViNumberWords.n2w(dayStr)} $joiner ${ViNumberWords.n2w(monthStr)}"
    }

    result = dedupLead(result, reRedundantNgay, "ngày")
    result = dedupLead(result, reRedundantThang, "tháng")
    result = dedupLead(result, reRedundantNam, "năm")
    result = dedupLead(result, reRedundantHomNgay, "hôm")
    result = reRedundantMungNgay.replace(result) { m ->
      val next = m.groupValues[2]
      if (next.lowercase() in numWords) {
        "${m.groupValues[1]} $next"
      } else {
        m.value
      }
    }

    return result
  }

  fun normalizeTime(text: String): String {
    var result = reFullTime.replace(text) { m ->
      val h = m.groupValues[1]
      val sep1 = m.groupValues[2]
      val min = m.groupValues[3]
      val sep2 = m.groupValues[4]
      val sec = m.groupValues[5]
      if (sep1 == ":" && sep2 == ":" && (min.length != 2 || sec.length != 2)) {
        return@replace m.value
      }
      "${ViNumberWords.n2w(normTimePart(h))} giờ ${ViNumberWords.n2w(normTimePart(min))} phút ${ViNumberWords.n2w(normTimePart(sec))} giây"
    }

    result = reTime.replace(result) { m ->
      val fullMatch = m.value
      val hStr = m.groupValues[1]
      val sep = m.groupValues[2]
      val mStr = m.groupValues[3]
      val suffix = m.groupValues[4].lowercase()

      val hInt = hStr.toIntOrNull() ?: -1
      val mInt = mStr.toIntOrNull() ?: -1

      if (sep == ":" && mStr.length != 2 && suffix.isEmpty()) {
        return@replace fullMatch
      }

      if ((sep == "H" || sep == "G" || sep == "g" || sep == "h") && suffix.isEmpty() && mStr.length == 1) {
        return@replace fullMatch
      }

      if (mInt in 0 until 60) {
        val isMinSec = sep == ":" && hInt >= 24
        val hWords = if (isMinSec) ViNumberWords.n2w(hStr) else ViNumberWords.n2w(normTimePart(hStr))
        val mWords = ViNumberWords.n2w(normTimePart(mStr))
        val hUnit = if (isMinSec) "phút" else "giờ"
        val mUnit = if (isMinSec) "giây" else "phút"
        "$hWords $hUnit $mWords $mUnit"
      } else {
        fullMatch
      }
    }

    result = reHourContext.replace(result) { m ->
      "${ViNumberWords.n2w(m.groupValues[1])} giờ ${m.groupValues[2]}"
    }

    result = reLucHour.replace(result) { m ->
      "lúc ${ViNumberWords.n2w(m.groupValues[1])} giờ"
    }

    return result
  }
}
