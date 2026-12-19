package com.nexo.transvideo.core.speech.vieneu

import kotlin.math.max

/**
 * Pure Kotlin port of `sea-g2p/src/lang/vi/num2vi.rs`:
 * cardinal [n2w], digit-by-digit [n2wSingle], and fractional [n2wDecimal].
 */
object ViNumberWords {
  fun units(digit: Char): String = when (digit) {
    '0' -> "không"
    '1' -> "một"
    '2' -> "hai"
    '3' -> "ba"
    '4' -> "bốn"
    '5' -> "năm"
    '6' -> "sáu"
    '7' -> "bảy"
    '8' -> "tám"
    '9' -> "chín"
    else -> ""
  }

  fun n2wHundreds(numbers: String): String {
    if (numbers.isEmpty() || numbers == "000") return ""
    val n = numbers.padStart(3, '0')
    val hDigit = n[0]
    val tDigit = n[1]
    val uDigit = n[2]

    val res = ArrayList<String>(4)
    if (hDigit != '0') {
      res.add("${units(hDigit)} trăm")
    } else if (numbers.length == 3) {
      res.add("không trăm")
    }

    when (tDigit) {
      '0' -> {
        if (uDigit != '0' && (hDigit != '0' || numbers.length == 3)) {
          res.add("lẻ")
        }
      }
      '1' -> res.add("mười")
      else -> res.add("${units(tDigit)} mươi")
    }

    if (uDigit != '0') {
      when {
        uDigit == '1' && tDigit != '0' && tDigit != '1' -> res.add("mốt")
        uDigit == '5' && tDigit != '0' -> res.add("lăm")
        else -> res.add(units(uDigit))
      }
    }
    return res.joinToString(" ")
  }

  fun n2wLargeNumber(numbersRaw: String): String {
    val numbers = numbersRaw.trimStart('0')
    if (numbers.isEmpty()) return units('0')

    val groups = ArrayList<String>()
    var i = numbers.length
    while (i > 0) {
      val start = max(0, i - 3)
      groups.add(numbers.substring(start, i))
      i -= 3
    }

    val suffixes = arrayOf("", " nghìn", " triệu", " tỷ")
    val parts = ArrayList<String>()
    for ((idx, group) in groups.withIndex()) {
      if (group == "000") continue
      val word = n2wHundreds(group)
      if (word.isNotEmpty()) {
        val suffixIdx = idx % 3
        val mainSuffix = if (suffixIdx < suffixes.size) suffixes[suffixIdx] else ""
        val tyCount = idx / 3
        val sb = StringBuilder(word).append(mainSuffix)
        repeat(tyCount) { sb.append(" tỷ") }
        parts.add(sb.toString())
      }
    }
    if (parts.isEmpty()) return units('0')
    parts.reverse()
    return parts.joinToString(" ").trim()
  }

  fun n2w(number: String): String {
    val clean = number.filter { it in '0'..'9' }
    if (clean.isEmpty()) return number
    if (clean.length == 2 && clean[0] == '0') {
      return "không ${units(clean[1])}"
    }
    return n2wLargeNumber(clean)
  }

  fun n2wSingle(number: String): String {
    val numStr = if (number.startsWith("+84")) "0${number.substring(3)}" else number
    val res = numStr.filter { it in '0'..'9' }.map { units(it) }
    return if (res.isEmpty()) number else res.joinToString(" ")
  }

  fun n2wDecimal(number: String): String {
    val clean = number.filter { it in '0'..'9' }
    if (clean.isEmpty()) return number
    val res = ArrayList<String>(clean.length)
    for (i in clean.indices) {
      val d = clean[i]
      if (d == '5' && i == clean.lastIndex && i > 0 && clean[i - 1] != '0') {
        res.add("lăm")
      } else {
        val u = units(d)
        if (u.isNotEmpty()) res.add(u)
      }
    }
    return res.joinToString(" ")
  }
}

/**
 * Pure Kotlin port of `sea-g2p/src/lang/vi/num2en.rs`.
 */
object EnNumberWords {
  private val ones = arrayOf(
    "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
    "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen",
    "seventeen", "eighteen", "nineteen",
  )
  private val tens = arrayOf(
    "", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety",
  )

  private fun twoDigits(n: Int): String = when {
    n < 20 -> ones[n]
    n % 10 == 0 -> tens[n / 10]
    else -> "${tens[n / 10]} ${ones[n % 10]}"
  }

  private fun threeDigits(n: Int): String = when {
    n < 100 -> twoDigits(n)
    n % 100 == 0 -> "${ones[n / 100]} hundred"
    else -> "${ones[n / 100]} hundred ${twoDigits(n % 100)}"
  }

  fun n2wEnInt(value: Long): String {
    if (value == 0L) return "zero"
    var n = value
    val scales = listOf(
      1_000_000_000_000L to "trillion",
      1_000_000_000L to "billion",
      1_000_000L to "million",
      1_000L to "thousand",
    )
    val parts = ArrayList<String>()
    for ((v, name) in scales) {
      if (n >= v) {
        parts.add("${threeDigits((n / v).toInt())} $name")
        n %= v
      }
    }
    if (n > 0L) parts.add(threeDigits(n.toInt()))
    return parts.joinToString(" ")
  }

  fun n2wEnDigits(s: String): String =
    s.filter { it in '0'..'9' }
      .map { ones[it - '0'] }
      .joinToString(" ")

  fun n2wEn(s: String): String {
    val clean = s.replace(",", "")
    val dot = clean.indexOf('.')
    if (dot >= 0) {
      val intPart = clean.substring(0, dot)
      val frac = clean.substring(dot + 1)
      val intWords = if (intPart.isEmpty()) "zero" else n2wEn(intPart)
      if (frac.isEmpty()) return intWords
      return "$intWords point ${n2wEnDigits(frac)}"
    }
    if (clean.length > 1 && clean.startsWith('0')) {
      return n2wEnDigits(clean)
    }
    val parsed = clean.toLongOrNull()
    return if (parsed != null && parsed >= 0L && clean.length <= 15) {
      n2wEnInt(parsed)
    } else {
      n2wEnDigits(clean)
    }
  }

  private val reSandwich24 = Regex("""\b([a-z]+)([24])([a-z]+)\b""")
  private val mathFuncLeft = setOf("sin", "cos", "tan", "cot", "log", "lg", "ln", "lim")

  fun expandSandwichDigits(text: String): String {
    if (!text.any { it == '2' || it == '4' }) return text
    return reSandwich24.replace(text) { caps ->
      val left = caps.groupValues[1]
      if (left in mathFuncLeft) return@replace caps.value
      val d = if (caps.groupValues[2] == "2") "two" else "four"
      fun wrap(s: String) = if (s.length == 1) "__start_en__${s}__end_en__" else s
      "${wrap(left)} $d ${wrap(caps.groupValues[3])}"
    }
  }

  private val reEnTime = Regex("""\b(\d{1,2}):([0-5]\d)\b""")
  private val reEnPercent = Regex("""(\d+(?:\.\d+)?)\s*%""")
  private val reEnDollar = Regex("""\$\s*(\d+(?:,\d{3})*(?:\.\d+)?)""")
  private val reEnUnit = Regex(
    """\b(\d+(?:\.\d+)?)\s*(tb|gb|mb|kb|ghz|mhz|khz|hz|kg|km|cm|mm|ml|mah|dpi|fps|mph)\b""",
    RegexOption.IGNORE_CASE,
  )
  private val reEnSlashNum = Regex("""\b(\d{1,4})/(\d{1,4})\b""")
  private val reEnAlnum = Regex("""\b[A-Za-z0-9]+\b""")
  private val reEnSubTokens = Regex("""[A-Za-z]+|\d+""")
  private val reEnNumber = Regex("""\d+(?:,\d{3})*(?:\.\d+)?""")
  private val reEnMinus = Regex("""(^|[\s(])-(\d)""")
  private val reEnPlus = Regex("""\+\s*(\d)""")
  private val reEnInnerDot = Regex("""([A-Za-z])\.([A-Za-z])""")

  private fun enUnitName(unit: String, singular: Boolean): String {
    val base = when (unit) {
      "tb" -> "terabyte"
      "gb" -> "gigabyte"
      "mb" -> "megabyte"
      "kb" -> "kilobyte"
      "ghz" -> "gigahertz"
      "mhz" -> "megahertz"
      "khz" -> "kilohertz"
      "hz" -> "hertz"
      "kg" -> "kilogram"
      "km" -> "kilometer"
      "cm" -> "centimeter"
      "mm" -> "millimeter"
      "ml" -> "milliliter"
      "mah" -> "milliamp hour"
      "dpi" -> "d p i"
      "fps" -> "f p s"
      "mph" -> "mile per hour"
      else -> unit
    }
    val noPlural = unit in setOf("hz", "ghz", "mhz", "khz", "dpi", "fps", "mph")
    return if (singular || noPlural) base else "${base}s"
  }

  fun englishPrenormalize(text: String): String {
    var t = reEnTime.replace(text) { caps ->
      val h = caps.groupValues[1].toLongOrNull() ?: 0L
      val m = caps.groupValues[2].toLongOrNull() ?: 0L
      when {
        m == 0L -> "${n2wEnInt(h)} o'clock"
        m < 10L -> "${n2wEnInt(h)} oh ${n2wEnInt(m)}"
        else -> "${n2wEnInt(h)} ${n2wEnInt(m)}"
      }
    }
    t = reEnPercent.replace(t) { caps -> "${n2wEn(caps.groupValues[1])} percent" }
    t = reEnDollar.replace(t) { caps ->
      val num = caps.groupValues[1]
      val unit = if (num == "1") "dollar" else "dollars"
      "${n2wEn(num)} $unit"
    }
    t = reEnUnit.replace(t) { caps ->
      val num = caps.groupValues[1]
      val unit = caps.groupValues[2].lowercase()
      "${n2wEn(num)} ${enUnitName(unit, num == "1")}"
    }
    t = reEnSlashNum.replace(t) { caps ->
      "${n2wEn(caps.groupValues[1])} slash ${n2wEn(caps.groupValues[2])}"
    }
    t = reEnAlnum.replace(t) { caps ->
      val tok = caps.value
      val hasDigit = tok.any { it in '0'..'9' }
      val hasLetter = tok.any { it in 'A'..'Z' || it in 'a'..'z' }
      if (!hasDigit || !hasLetter) return@replace tok
      reEnSubTokens.findAll(tok).joinToString(" ") { m ->
        val s = m.value
        if (s.all { it in '0'..'9' }) n2wEn(s) else s
      }
    }
    t = reEnMinus.replace(t) { caps -> "${caps.groupValues[1]}minus ${caps.groupValues[2]}" }
    t = reEnPlus.replace(t) { caps -> "plus ${caps.groupValues[1]}" }
    t = reEnNumber.replace(t) { caps -> n2wEn(caps.value) }
    repeat(3) {
      val next = reEnInnerDot.replace(t) { caps -> "${caps.groupValues[1]} dot ${caps.groupValues[2]}" }
      if (next == t) return@repeat
      t = next
    }
    return t.replace(" & ", " and ").replace(" + ", " plus ").replace(" = ", " equals ")
  }
}

/**
 * Pure Kotlin port of `sea-g2p/src/lang/vi/numerical.rs`.
 */
object ViNumerical {
  private val reNumber = Regex(
    """(?<!\d)([-–—])?(\d+(?:,\d+|(?:\.\d{3})+(?!\d)|\.\d+|(?:\s\d{3})+(?!\d))?)(?!\d)""",
  )
  val reMultiply = Regex(
    """\d+(?:\s*[a-zA-Zμµ²³°]+\d*)?(?:\s*[x×]\s*\d+(?:\s*[a-zA-Zμµ²³°]+\d*)?)+""",
    RegexOption.IGNORE_CASE,
  )
  private val reExpandMultiply = Regex(
    """(?<=\d|[a-zA-Zμµ²³°])\s*[x×]\s*(?=\d)""",
    RegexOption.IGNORE_CASE,
  )
  private val reOrdinal = Regex("""(thứ|hạng)(\s+)(\d+)\b""", RegexOption.IGNORE_CASE)
  private val rePhone = Regex("""(\+84|84|0|0084)(3|5|7|8|9)[0-9]{8}""")
  private val reDotSep = Regex("""\d+(\.\d{3})+""")

  private fun normalizeDotSep(number: String): String {
    if (number.contains('.') && reDotSep.matchEntire(number) != null) {
      return number.replace(".", "")
    }
    return number
  }

  fun numToWords(number: String, negative: Boolean): String {
    if (!number.contains('.') && !number.contains(',') && !number.contains(' ') &&
      number.startsWith('0') && number.length > 1
    ) {
      val negPrefix = if (negative) "âm " else ""
      return (negPrefix + ViNumberWords.n2wSingle(number)).trim()
    }

    if (number.contains('.')) {
      val isThousands = reDotSep.matchEntire(number) != null
      if (!isThousands) {
        val parts = number.split('.')
        if (parts.size == 2) {
          val negPrefix = if (negative) "âm " else ""
          return "$negPrefix${ViNumberWords.n2w(parts[0])} chấm ${ViNumberWords.n2wDecimal(parts[1])}".trim()
        }
      }
    }

    val numberNoDots = normalizeDotSep(number).replace(" ", "")
    return when {
      numberNoDots.contains(',') -> {
        val parts = numberNoDots.split(',')
        val negPrefix = if (negative) "âm " else ""
        "$negPrefix${ViNumberWords.n2w(parts[0])} phẩy ${ViNumberWords.n2wDecimal(parts.getOrElse(1) { "" })}".trim()
      }
      negative -> "âm ${ViNumberWords.n2w(numberNoDots)}".trim()
      else -> ViNumberWords.n2w(numberNoDots)
    }
  }

  fun expandMultiplyNumber(text: String): String =
    reExpandMultiply.replace(text, " nhân ")

  fun normalizeNumberVi(text: String): String {
    var result = reOrdinal.replace(text) { caps ->
      val prefix = caps.groupValues[1]
      val space = caps.groupValues[2]
      val number = caps.groupValues[3]
      when (number) {
        "1" -> "${prefix}${space}nhất"
        "4" -> "${prefix}${space}tư"
        else -> "${prefix}${space}${ViNumberWords.n2w(number)}"
      }
    }

    result = rePhone.replace(result) { caps -> ViNumberWords.n2wSingle(caps.value) }

    val src = result
    result = reNumber.replace(src) { caps ->
      val start = caps.range.first
      val prefixChar = if (start > 0) src[start - 1] else null
      val negSymbol = caps.groupValues[1].takeIf { it.isNotEmpty() }
      val numberStr = caps.groupValues[2]

      var isNeg = false
      if (negSymbol != null) {
        if (prefixChar == null || prefixChar.isWhitespace() || prefixChar in "([;,. ") {
          isNeg = true
        }
      }

      val word = numToWords(numberStr, isNeg)
      if (negSymbol != null && !isNeg) {
        "$negSymbol$word"
      } else {
        " $word "
      }
    }

    return result
  }
}
