package com.nexo.transvideo.core.speech.vieneu

import java.text.Normalizer

sealed interface AbbrevReading {
  data class Expand(val text: String) : AbbrevReading
  data class Fixed(val text: String) : AbbrevReading
  data object WordEn : AbbrevReading
  data object LettersNative : AbbrevReading
  data object LettersEn : AbbrevReading
}

/**
 * Lookup tables, abbreviation mode registry, brand dictionary, toneless Vietnamese bigrams/syllables,
 * and foreign-Latin transliteration ported from `sea-g2p/src/lang/vi/{resources,abbrev,translit,vi_top_syllables,vi_bigrams}.rs`.
 *
 * Large maps and sets are populated inside small helper functions and classpath resources
 * (`nexo/vi_bigrams.txt`, `nexo/brands.tsv`) to keep JVM `<clinit>` bytecode well below 64 KB.
 */
object ViNormalizerResources {
  const val VI_LETTERS: String =
    "àáảãạăắằẳẵặâấầẩẫậèéẻẽẹêếềểễệìíỉĩịòóỏõọôốồổỗộơớờởỡợùúủũụưứừửữựỳýỷỹỵđ" +
      "ÀÁẢÃẠĂẮẰẲẴẶÂẤẦẨẪẬÈÉẺẼẸÊẾỀỂỄỆÌÍỈĨỊÒÓỎÕỌÔỐỒỔỖỘƠỚỜỞỠỢÙÚỦŨỤƯỨỪỬỮỰỲÝỶỸỴĐ"

  val viLetterSet: Set<Char> by lazy { VI_LETTERS.toSet() }

  val viLetterNames: Map<String, String> by lazy {
    mapOf(
      "a" to "a", "b" to "bê", "c" to "xê", "d" to "đê", "đ" to "đê",
      "e" to "e", "ê" to "ê", "f" to "ép", "g" to "gờ", "h" to "hát",
      "i" to "i", "j" to "giây", "k" to "ca", "l" to "lờ", "m" to "mờ",
      "n" to "nờ", "o" to "ô", "ô" to "ô", "ơ" to "ơ", "p" to "phê",
      "q" to "qui", "r" to "rờ", "s" to "ét", "t" to "tê", "u" to "u",
      "ư" to "ư", "v" to "vê", "w" to "vê kép", "x" to "ích", "y" to "y",
      "z" to "dét",
    )
  }

  val measurementKeyVi: Map<String, String> by lazy { buildMeasurementKeyVi() }
  val chemicalElements: Set<String> by lazy { buildChemicalElements() }
  val currencyKey: Map<String, String> by lazy { buildCurrencyKey() }
  val acronymsExceptionsVi: Map<String, String> by lazy { buildAcronymsExceptionsVi() }
  val technicalTerms: Map<String, String> by lazy { buildTechnicalTerms() }
  val domainSuffixMap: Map<String, String> by lazy {
    mapOf(
      "com" to "com", "vn" to "vê nờ", "net" to "nét", "org" to "o rờ gờ",
      "edu" to "ê đu", "gov" to "gờ o vê", "io" to "i ô", "biz" to "biz", "info" to "info",
    )
  }
  val currencySymbolMap: Map<String, String> by lazy {
    mapOf(
      "$" to "__start_en__u s d__end_en__",
      "€" to "euro",
      "¥" to "yên",
      "£" to "pound",
      "₩" to "won",
      "₫" to "đồng",
    )
  }
  val romanNumerals: Map<Char, Int> by lazy {
    mapOf('I' to 1, 'V' to 5, 'X' to 10, 'L' to 50, 'C' to 100, 'D' to 500, 'M' to 1000)
  }
  val abbrs: Map<String, String> by lazy {
    mapOf("v.v" to " vân vân", "v/v" to " về việc", "đ/c" to "địa chỉ")
  }
  val symbolsMap: Map<Char, String> by lazy { buildSymbolsMap() }
  val superscriptsMap: Map<Char, String> by lazy { buildSuperscriptsMap() }
  val subscriptsMap: Map<Char, String> by lazy { buildSubscriptsMap() }
  val wordLikeAcronyms: Set<String> by lazy { buildWordLikeAcronyms() }
  val englishAmpersand: Set<String> by lazy {
    setOf(
      "RD", "MA", "SP", "PG", "ATT", "HM", "FB", "QA", "RB", "TC",
      "JJ", "PL", "MM", "BW", "GT", "AE", "BQ", "DG", "SM", "BB", "PC",
    )
  }
  val commonEmailDomains: Map<String, String> by lazy {
    mapOf(
      "gmail.com" to "gmail chấm com",
      "yahoo.com" to "yahoo chấm com",
      "yahoo.com.vn" to "yahoo chấm com chấm vê nờ",
      "outlook.com" to "outlook chấm com",
      "hotmail.com" to "hotmail chấm com",
      "icloud.com" to "icloud chấm com",
      "fpt.vn" to "ép phê tê chấm vê nờ",
      "fpt.com.vn" to "ép phê tê chấm com chấm vê nờ",
    )
  }
  val acronymsSpellEn: List<String> by lazy { buildAcronymsSpellEn() }
  val acronymsSpellVi: List<String> = listOf("VTV", "VTC", "HTV", "EU", "QĐ", "VAT", "ROI")

  val viAbbrev: Map<String, AbbrevReading> by lazy {
    val map = LinkedHashMap<String, AbbrevReading>()
    for ((k, v) in acronymsExceptionsVi) map[k] = AbbrevReading.Expand(v)
    for ((k, v) in technicalTerms) map.putIfAbsent(k, AbbrevReading.Fixed(v))
    for (k in wordLikeAcronyms) map.putIfAbsent(k, AbbrevReading.WordEn)
    for (k in acronymsSpellEn) map.putIfAbsent(k, AbbrevReading.LettersEn)
    for (k in acronymsSpellVi) map.putIfAbsent(k, AbbrevReading.LettersNative)
    map
  }

  val combinedExceptions: Map<String, String> by lazy {
    val out = LinkedHashMap<String, String>()
    for ((k, reading) in viAbbrev) {
      when (reading) {
        is AbbrevReading.Expand -> out[k] = reading.text
        is AbbrevReading.Fixed -> out[k] = reading.text
        else -> Unit
      }
    }
    out
  }

  val brandNamesVi: Map<String, String> by lazy { loadBrandsTsv() }
  val viBigrams: Set<String> by lazy { loadViBigrams() }
  val viTopSyllables: Set<String> by lazy { buildViTopSyllables() }

  val dateKeywords: Set<String> by lazy {
    setOf(
      "vào", "ngày", "hôm", "hôm nay", "hôm qua", "hôm kia", "mai", "ngày mai", "ngày kia",
      "sinh", "sinh nhật", "kỷ niệm", "lễ", "tết", "diễn ra", "tổ chức", "thứ", "tuần", "tháng", "năm",
      "phiên", "mùng", "mồng",
    )
  }

  val dateLeadWords: Set<String> by lazy {
    setOf(
      "sáng", "trưa", "chiều", "tối", "đêm", "khuya", "rạng",
      "trước", "từ", "hết", "hạn", "đợt", "nghỉ", "lúc",
    )
  }

  val romanKeywords: Set<String> by lazy {
    setOf(
      "kỷ", "kỉ", "chương", "phần", "hồi", "quyển", "tập", "kỳ", "kì",
      "khoản", "điều", "mục", "đời", "vua", "chiến", "hội", "khóa", "khoá",
      "đệ", "triều", "quý", "lần", "vòng", "thứ",
      "louis", "napoléon", "napoleon", "henry", "george", "charles",
      "elizabeth", "edward", "william", "james", "richard", "john",
      "philip", "philippe", "frederick", "ferdinand", "peter", "pierre",
      "catherine", "pius", "benedict", "leo", "gregory", "otto",
    )
  }

  val mathKeywords: Set<String> by lazy {
    setOf("cộng", "trừ", "nhân", "chia", "bằng", "sin", "cos", "tan", "log", "sqrt", "xác suất", "tỷ lệ", "tỉ lệ")
  }

  fun isChemicalFormula(word: String): Boolean {
    if (word.isEmpty() || word.any { it.code >= 128 }) return false
    val segs = ArrayList<String>()
    var i = 0
    while (i < word.length) {
      val ch = word[i]
      if (ch in '0'..'9') {
        i++
        continue
      }
      if (ch !in 'A'..'Z') return false
      if (i + 1 < word.length && word[i + 1] in 'a'..'z') {
        val two = word.substring(i, i + 2)
        if (two in chemicalElements) {
          segs.add(two)
          i += 2
          continue
        } else {
          return false
        }
      }
      val one = word.substring(i, i + 1)
      if (one in chemicalElements) {
        segs.add(one)
        i++
      } else {
        return false
      }
    }
    if (segs.size < 2) return false
    for (k in 0 until segs.lastIndex) {
      if (segs[k].length == 2 && segs[k] == segs[k + 1]) return false
    }
    return true
  }

  private val irreducibleLatinFold: Map<Char, String> by lazy {
    mapOf(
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

  private fun isCombiningMark(c: Char): Boolean {
    val code = c.code
    return code in 0x0300..0x036F ||
      code in 0x1AB0..0x1AFF ||
      code in 0x1DC0..0x1DFF ||
      code in 0x20D0..0x20FF ||
      code in 0xFE20..0xFE2F
  }

  fun foldForeignLetters(text: String): String {
    if (text.all { it.code < 128 }) return text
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
      val base = Normalizer.normalize(c.toString(), Normalizer.Form.NFD)
        .filter { !isCombiningMark(it) }
      if (base.isNotEmpty() && base.all { it in 'A'..'Z' || it in 'a'..'z' }) {
        out.append(base)
      } else {
        out.append(c)
      }
    }
    return out.toString()
  }

  private fun loadBrandsTsv(): Map<String, String> {
    val map = LinkedHashMap<String, String>()
    val stream = ViNormalizerResources::class.java.classLoader?.getResourceAsStream("nexo/brands.tsv")
      ?: return map
    stream.bufferedReader(Charsets.UTF_8).useLines { lines ->
      lines.forEach { raw ->
        val line = raw.trim()
        if (line.isNotEmpty() && !line.startsWith('#')) {
          val tabIdx = line.indexOf('\t')
          if (tabIdx > 0) {
            val brand = line.substring(0, tabIdx)
              .trim()
              .split(Regex("""\s+"""))
              .joinToString(" ")
              .lowercase()
            val reading = line.substring(tabIdx + 1).trim()
            if (brand.isNotEmpty() && reading.isNotEmpty()) {
              map[brand] = reading
            }
          }
        }
      }
    }
    return map
  }

  private fun loadViBigrams(): Set<String> {
    val set = HashSet<String>(64_000)
    val stream = ViNormalizerResources::class.java.classLoader?.getResourceAsStream("nexo/vi_bigrams.txt")
      ?: return set
    stream.bufferedReader(Charsets.UTF_8).useLines { lines ->
      lines.forEach { line ->
        val trimmed = line.trim()
        if (trimmed.isNotEmpty()) set.add(trimmed)
      }
    }
    return set
  }

  private fun buildMeasurementKeyVi(): Map<String, String> {
    val m = LinkedHashMap<String, String>()
    m["km"] = "ki lô mét"; m["dm"] = "đê xi mét"; m["cm"] = "xen ti mét"; m["mm"] = "mi li mét"
    m["nm"] = "na nô mét"; m["µm"] = "mic rô mét"; m["μm"] = "mic rô mét"; m["m"] = "mét"
    m["kg"] = "ki lô gam"; m["g"] = "gam"; m["µg"] = "mic rô gam"; m["mg"] = "mi li gam"
    m["km2"] = "ki lô mét vuông"; m["m2"] = "mét vuông"; m["cm2"] = "xen ti mét vuông"; m["mm2"] = "mi li mét vuông"
    m["ha"] = "héc ta"
    m["km3"] = "ki lô mét khối"; m["m3"] = "mét khối"; m["cm3"] = "xen ti mét khối"; m["mm3"] = "mi li mét khối"
    m["l"] = "lít"; m["dl"] = "đê xi lít"; m["ml"] = "mi li lít"; m["hl"] = "héc tô lít"
    m["kw"] = "ki lô oát"; m["mw"] = "mê ga oát"; m["gw"] = "gi ga oát"
    m["kwh"] = "ki lô oát giờ"; m["kWh"] = "ki lô oát giờ"; m["mwh"] = "mê ga oát giờ"; m["wh"] = "oát giờ"
    m["w"] = "oát"
    m["hz"] = "héc"; m["khz"] = "ki lô héc"; m["mhz"] = "mê ga héc"; m["ghz"] = "gi ga héc"
    m["pa"] = "pascal"; m["kpa"] = "kilopascal"; m["mpa"] = "megapascal"
    m["bar"] = "bar"; m["mbar"] = "millibar"; m["atm"] = "atmosphere"
    m["psi"] = "__start_en__p s i__end_en__"; m["j"] = "joule"; m["kj"] = "kilojoule"
    m["cal"] = "calorie"; m["kcal"] = "kilocalorie"
    m["h"] = "giờ"; m["p"] = "phút"; m["s"] = "giây"
    m["sqm"] = "mét vuông"; m["cum"] = "mét khối"
    m["gb"] = "gigabyte"; m["mb"] = "megabyte"; m["kb"] = "kilobyte"; m["tb"] = "terabyte"
    m["db"] = "decibel"; m["oz"] = "ounce"; m["lb"] = "pound"; m["lbs"] = "pounds"
    m["ft"] = "feet"; m["in"] = "inch"; m["dpi"] = "__start_en__d p i__end_en__"
    m["ph"] = "phê hát"; m["gbps"] = "gigabits per second"; m["mbps"] = "megabits per second"
    m["kbps"] = "kilobits per second"; m["gallon"] = "gallon"; m["mol"] = "mol"; m["mmol"] = "mi li mol"
    m["ms"] = "mi li giây"; m["mah"] = "mi li am pe giờ"; m["ah"] = "am pe giờ"
    m["mmhg"] = "mi li mét thuỷ ngân"; m["cmh2o"] = "xen ti mét nước"
    m["µmol"] = "mic rô mol"; m["μmol"] = "mic rô mol"
    m["meq"] = "__start_en__m e q__end_en__"; m["bpm"] = "__start_en__b p m__end_en__"
    return m
  }

  private fun buildChemicalElements(): Set<String> = setOf(
    "H", "He", "Li", "Be", "B", "C", "N", "O", "F", "Ne",
    "Na", "Mg", "Al", "Si", "P", "S", "Cl", "Ar", "K", "Ca",
    "Sc", "Ti", "V", "Cr", "Mn", "Fe", "Co", "Ni", "Cu", "Zn",
    "Ga", "Ge", "As", "Se", "Br", "Kr", "Rb", "Sr", "Y", "Zr",
    "Nb", "Mo", "Tc", "Ru", "Rh", "Pd", "Ag", "Cd", "In", "Sn",
    "Sb", "Te", "I", "Xe", "Cs", "Ba", "La", "Ce", "Pr", "Nd",
    "Pm", "Sm", "Eu", "Gd", "Tb", "Dy", "Ho", "Er", "Tm", "Yb",
    "Lu", "Hf", "Ta", "W", "Re", "Os", "Ir", "Pt", "Au", "Hg",
    "Tl", "Pb", "Bi", "Po", "At", "Rn", "Fr", "Ra", "Ac", "Th",
    "Pa", "U", "Np", "Pu", "Am", "Cm",
  )

  private fun buildCurrencyKey(): Map<String, String> = mapOf(
    "usd" to "__start_en__u s d__end_en__",
    "vnd" to "việt nam đồng",
    "vnđ" to "việt nam đồng",
    "đ" to "đồng",
    "v n d" to "việt nam đồng",
    "v n đ" to "việt nam đồng",
    "€" to "euro",
    "euro" to "euro",
    "eur" to "euro",
    "¥" to "yên",
    "yên" to "yên",
    "jpy" to "yên",
    "%" to "phần trăm",
  )

  private fun buildAcronymsExceptionsVi(): Map<String, String> {
    val m = LinkedHashMap<String, String>()
    m["CĐV"] = "cổ động viên"; m["HĐND"] = "hội đồng nhân dân"; m["HĐQT"] = "hội đồng quản trị"
    m["TAND"] = "tòa án nhân dân"; m["BHXH"] = "bảo hiểm xã hội"; m["BHTN"] = "bảo hiểm thất nghiệp"
    m["TP.HCM"] = "thành phố hồ chí minh"; m["VN"] = "việt nam"; m["UBND"] = "uỷ ban nhân dân"
    m["TP"] = "thành phố"; m["HCM"] = "hồ chí minh"; m["HN"] = "hà nội"
    m["BTC"] = "ban tổ chức"; m["CLB"] = "câu lạc bộ"; m["HTX"] = "hợp tác xã"
    m["NXB"] = "nhà xuất bản"; m["TW"] = "trung ương"; m["CSGT"] = "cảnh sát giao thông"
    m["LHQ"] = "liên hợp quốc"; m["THCS"] = "trung học cơ sở"; m["THPT"] = "trung học phổ thông"
    m["ĐH"] = "đại học"; m["HLV"] = "huấn luyện viên"; m["GS"] = "giáo sư"
    m["TS"] = "tiến sĩ"; m["TNHH"] = "trách nhiệm hữu hạn"; m["VĐV"] = "vận động viên"
    m["TPHCM"] = "thành phố hồ chí minh"; m["PGS"] = "phó giáo sư"; m["SP500"] = "ét pê năm trăm"
    m["PGS.TS"] = "phó giáo sư tiến sĩ"; m["GS.TS"] = "giáo sư tiến sĩ"
    m["ThS"] = "thạc sĩ"; m["Th.S"] = "thạc sĩ"; m["BS"] = "bác sĩ"; m["KS"] = "kỹ sư"
    m["UAE"] = "u a e"; m["CUDA"] = "cu đa"
    m["QĐND"] = "quân đội nhân dân"; m["CAND"] = "công an nhân dân"; m["BCH"] = "ban chấp hành"
    m["TBT"] = "tổng bí thư"; m["ĐHQG"] = "đại học quốc gia"; m["KCN"] = "khu công nghiệp"
    m["GTVT"] = "giao thông vận tải"; m["TDTT"] = "thể dục thể thao"; m["BĐBP"] = "bộ đội biên phòng"
    m["KHCN"] = "khoa học công nghệ"; m["BV"] = "bệnh viện"; m["BQP"] = "bộ quốc phòng"
    m["GPLX"] = "giấy phép lái xe"; m["CMND"] = "chứng minh nhân dân"; m["CCCD"] = "căn cước công dân"
    m["PCCC"] = "phòng cháy chữa cháy"; m["ATGT"] = "an toàn giao thông"; m["TNGT"] = "tai nạn giao thông"
    m["BHYT"] = "bảo hiểm y tế"; m["ATTP"] = "an toàn thực phẩm"; m["ĐKKD"] = "đăng ký kinh doanh"
    m["MST"] = "mã số thuế"
    m["TN-MT"] = "tài nguyên môi trường"; m["TNMT"] = "tài nguyên môi trường"
    m["GD-ĐT"] = "giáo dục đào tạo"; m["GDĐT"] = "giáo dục đào tạo"
    m["KH-CN"] = "khoa học công nghệ"
    m["LĐ-TB-XH"] = "lao động thương binh xã hội"; m["LĐTBXH"] = "lao động thương binh xã hội"
    m["NN-PTNT"] = "nông nghiệp phát triển nông thôn"; m["NNPTNT"] = "nông nghiệp phát triển nông thôn"
    m["VH-TT-DL"] = "văn hóa thể thao du lịch"; m["VHTTDL"] = "văn hóa thể thao du lịch"
    m["TT-TT"] = "thông tin truyền thông"; m["TTTT"] = "thông tin truyền thông"
    m["ĐBSCL"] = "đồng bằng sông cửu long"; m["MTTQ"] = "mặt trận tổ quốc"; m["ĐBQH"] = "đại biểu quốc hội"
    m["VKS"] = "viện kiểm sát"; m["HS-SV"] = "học sinh sinh viên"; m["HSSV"] = "học sinh sinh viên"
    m["SV"] = "sinh viên"; m["GV"] = "giáo viên"; m["CBCNV"] = "cán bộ công nhân viên"
    m["CP"] = "cổ phần"; m["NĐ-CP"] = "nờ đê xê phê"; m["TT-BTC"] = "tê tê bê tê xê"; m["QĐ-TTg"] = "qui đê tê tê giê"
    m["VKSND"] = "viện kiểm sát nhân dân"; m["GPMB"] = "giải phóng mặt bằng"; m["NSNN"] = "ngân sách nhà nước"
    m["XKLĐ"] = "xuất khẩu lao động"; m["UBMTTQ"] = "uỷ ban mặt trận tổ quốc"; m["HĐLĐ"] = "hợp đồng lao động"
    m["CNTT"] = "công nghệ thông tin"; m["TMĐT"] = "thương mại điện tử"
    m["TNDN"] = "thu nhập doanh nghiệp"; m["TNCN"] = "thu nhập cá nhân"; m["GTGT"] = "giá trị gia tăng"
    m["BCTC"] = "báo cáo tài chính"; m["ĐHĐCĐ"] = "đại hội đồng cổ đông"; m["TGĐ"] = "tổng giám đốc"
    m["PTGĐ"] = "phó tổng giám đốc"; m["Cty"] = "công ty"; m["CTY"] = "công ty"
    m["TNHH MTV"] = "trách nhiệm hữu hạn một thành viên"
    m["GD&ĐT"] = "giáo dục đào tạo"; m["TN&MT"] = "tài nguyên môi trường"; m["KH&CN"] = "khoa học công nghệ"
    m["LĐ-TB&XH"] = "lao động thương binh xã hội"; m["KH&ĐT"] = "kế hoạch đầu tư"; m["KHĐT"] = "kế hoạch đầu tư"
    m["TT&TT"] = "thông tin truyền thông"; m["VH-TT&DL"] = "văn hóa thể thao du lịch"; m["CT&XH"] = "chính trị xã hội"
    m["PT-TH"] = "phát thanh truyền hình"; m["PTTH"] = "phát thanh truyền hình"
    m["TT-BYT"] = "tê tê bê y tê"; m["CT-TTg"] = "xê tê tê tê giê"; m["UBND-VP"] = "uỷ ban nhân dân vê phê"
    m["QH11"] = "quốc hội mười một"; m["QH12"] = "quốc hội mười hai"; m["QH13"] = "quốc hội mười ba"
    m["QH14"] = "quốc hội mười bốn"; m["QH15"] = "quốc hội mười lăm"; m["QH16"] = "quốc hội mười sáu"
    return m
  }

  private fun buildTechnicalTerms(): Map<String, String> = mapOf(
    "JSON" to "__start_en__j__end_en__ son",
    "VRAM" to "__start_en__v__end_en__ ram",
    "arXiv" to "arxiv",
    "SaaS" to "saas",
    "ASIAD" to "a si át",
    "SEA Games" to "sea games",
    "NVIDIA" to "__start_en__n v d a__end_en__",
    "VN-Index" to "__start_en__v n__end_en__ index",
    "MS DOS" to "__start_en__m s__end_en__ dos",
    "MS-DOS" to "__start_en__m s__end_en__ dos",
    "B2B" to "__start_en__b__end_en__ two __start_en__b__end_en__",
    "MI5" to "__start_en__m i__end_en__ five",
    "MI6" to "__start_en__m i__end_en__ six",
    "2FA" to "two __start_en__f a__end_en__",
    "TX-0" to "__start_en__t x__end_en__ zero",
    "IPv6" to "__start_en__i p v__end_en__ sáu",
    "IPv4" to "__start_en__i p v__end_en__ bốn",
    "Washington D.C" to "washington __start_en__d c__end_en__",
    "Washington DC" to "washington __start_en__d c__end_en__",
    "KI" to "ca i",
  )

  private fun buildSymbolsMap(): Map<Char, String> {
    val m = HashMap<Char, String>(128)
    m['&'] = " và "; m['+'] = " cộng "; m['='] = " bằng "; m['#'] = " thăng "
    m['>'] = " lớn hơn "; m['<'] = " nhỏ hơn "; m['≥'] = " lớn hơn hoặc bằng "; m['≤'] = " nhỏ hơn hoặc bằng "
    m['±'] = " cộng trừ "; m['≈'] = " xấp xỉ "; m['/'] = " trên "
    m['√'] = " căn bậc hai "; m['∛'] = " căn bậc ba "; m['∜'] = " căn bậc bốn "
    m['→'] = " đến "; m['÷'] = " chia "; m['*'] = " sao "; m['×'] = " nhân "
    m['^'] = " mũ "; m['~'] = " khoảng "; m['%'] = " phần trăm "; m['$'] = " đô la "
    m['€'] = " ê rô "; m['£'] = " bảng "; m['¥'] = " yên "; m['₩'] = " won "
    m['₭'] = " kíp "; m['₱'] = " bê xô "; m['฿'] = " bạc "; m['Ω'] = " ôm "
    m['@'] = " a còng "; m['≠'] = " khác "; m['∀'] = " với mọi "; m['∏'] = " tích "
    m['∈'] = " thuộc "; m['∃'] = " tồn tại "; m['←'] = " ngược lại "; m['↔'] = " tương đương "
    m['⇒'] = " suy ra "; m['⇐'] = " ngược lại "; m['⇔'] = " tương đương "
    m['∩'] = " giao "; m['∪'] = " hội "; m['¬'] = " phủ định "; m['∞'] = " vô cùng "
    m['α'] = " an pha "; m['β'] = " bê ta "; m['γ'] = " ga ma "; m['δ'] = " đen ta "
    m['ε'] = " ép si lon "; m['ϵ'] = " thuộc "; m['ζ'] = " de ta "; m['η'] = " ê ta "
    m['θ'] = " thê ta "; m['ι'] = " i ô ta "; m['κ'] = " cáp ba "; m['λ'] = " lam đa "
    m['ᴧ'] = " và "; m['μ'] = " muy "; m['Δ'] = " đen ta "; m['ν'] = " nu "
    m['∆'] = " đen ta "; m['ξ'] = " xi xi "; m['ο'] = " o mi ron "; m['π'] = " pi "
    m['ρ'] = " ro "; m['σ'] = " xích ma "; m['τ'] = " tao "; m['υ'] = " úp si lon "
    m['φ'] = " phi "; m['χ'] = " chi "; m['ψ'] = " si "; m['ω'] = " ô me ga "
    m['©'] = " bản quyền "; m['∫'] = " tích phân "; m['∮'] = " tích phân đường "
    m['∂'] = " đạo hàm riêng "; m['∇'] = " nabla "; m['∝'] = " tỉ lệ với "; m['∠'] = " góc "
    m['⊥'] = " vuông góc với "; m['∥'] = " song song với "; m['⊂'] = " là tập con của "
    m['⊆'] = " là tập con của "; m['⊃'] = " chứa "; m['⊇'] = " chứa "
    m['∅'] = " tập rỗng "; m['∉'] = " không thuộc "; m['≡'] = " tương đương "
    m['≅'] = " đồng dạng "; m['∼'] = " tương đương "; m['∴'] = " suy ra "; m['∵'] = " bởi vì "
    m['Σ'] = " xích ma "; m['∑'] = " xích ma "; m['⋅'] = " nhân "; m['·'] = " nhân "
    m['∓'] = " trừ cộng "; m['ℝ'] = " tập số thực "; m['ℕ'] = " tập số tự nhiên "
    m['ℤ'] = " tập số nguyên "; m['ℚ'] = " tập số hữu tỉ "; m['ℂ'] = " tập số phức "
    m['½'] = " một phần hai "; m['¼'] = " một phần tư "; m['¾'] = " ba phần tư "
    m['⅓'] = " một phần ba "; m['⅔'] = " hai phần ba "; m['⅕'] = " một phần năm "
    m['⅖'] = " hai phần năm "; m['⅗'] = " ba phần năm "; m['⅘'] = " bốn phần năm "
    m['⅙'] = " một phần sáu "; m['⅚'] = " năm phần sáu "; m['⅛'] = " một phần tám "
    m['⅜'] = " ba phần tám "; m['⅝'] = " năm phần tám "; m['⅞'] = " bảy phần tám "
    return m
  }

  private fun buildSuperscriptsMap(): Map<Char, String> = mapOf(
    '⁰' to " không ", '¹' to " một ", '²' to " bình phương ", '³' to " lập phương ",
    '⁴' to " mũ bốn ", '⁵' to " mũ năm ", '⁶' to " mũ sáu ", '⁷' to " mũ bảy ",
    '⁸' to " mũ tám ", '⁹' to " mũ chín ", 'ⁿ' to " mũ n ", 'ⁱ' to " mũ i ",
    '⁻' to " trừ ", '⁺' to " cộng ", 'ˣ' to " mũ x ", 'ʸ' to " mũ y ",
    'ᵏ' to " mũ k ", 'ᵗ' to " mũ t ",
  )

  private fun buildSubscriptsMap(): Map<Char, String> = mapOf(
    '₀' to " không ", '₁' to " một ", '₂' to " hai ", '₃' to " ba ", '₄' to " bốn ",
    '₅' to " năm ", '₆' to " sáu ", '₇' to " bảy ", '₈' to " tám ", '₉' to " chín ",
    'ᵢ' to " i ", 'ⱼ' to " j ", 'ₐ' to " a ", 'ₑ' to " e ", 'ₒ' to " o ", 'ₓ' to " x ",
    'ₕ' to " h ", 'ₖ' to " k ", 'ₗ' to " l ", 'ₘ' to " m ", 'ₙ' to " n ", 'ₚ' to " p ",
    'ₛ' to " s ", 'ₜ' to " t ", 'ᵣ' to " r ", 'ᵤ' to " u ", 'ᵥ' to " v ",
    '₊' to " cộng ", '₋' to " trừ ",
  )

  private fun buildWordLikeAcronyms(): Set<String> = setOf(
    "UNESCO", "NASA", "NATO", "ASEAN", "OPEC", "SARS", "FIFA", "UNIC", "RAM", "VRAM", "COVID", "IELTS", "STEM",
    "ROM", "ISO", "SEA", "UEFA", "EURO", "VAR", "ASIAD", "INTERPOL", "UNICEF",
    "TOEFL", "TOEIC", "PISA", "STEAM", "SAT", "GMAT", "EBITDA", "AIDS", "MERS", "ECMO", "LASIK",
    "FED", "NASDAQ", "UPCOM", "FOMO", "YOLO", "ASAP", "RADAR", "LASER", "LIDAR", "SONAR", "SCUBA", "GIF", "JPEG", "UNIX", "WIFI",
    "SIM", "LED", "VIP", "SPA", "GYM", "POS", "SWAT", "SEAL", "WASP", "COBOL", "BASIC", "OLED", "COVAX", "BRICS", "APEC", "VUCA", "PERMA", "DINK",
    "MENA", "EPIC", "OASIS", "BASE", "DART", "IDEA", "CHAOS", "SMART", "FANG", "BLEU", "REST", "ERROR",
    "SOTA", "BERT", "RAG", "ONNX", "ReLU", "ELO", "CAPTCHA", "ELISA", "SCADA", "MOSFET", "NEET", "REIT", "EBIT", "GINI", "NSAID", "PET",
    "SELECT", "FROM", "WHERE", "ORDER", "BY", "LIMIT", "OFFSET", "GROUP", "HAVING", "JOIN", "LEFT", "RIGHT",
    "INNER", "OUTER", "ON", "AS", "AND", "OR", "NOT", "IN", "BETWEEN", "LIKE", "IS", "NULL", "TRUE", "FALSE",
    "CASE", "WHEN", "THEN", "ELSE", "END", "UNION", "INTERSECT", "EXCEPT", "DESC",
  )

  private fun buildAcronymsSpellEn(): List<String> = listOf(
    "IT", "US", "UK", "AI", "ID", "IP", "PC", "TV", "CD", "DVD", "CI",
    "USB", "GPS", "SUV", "CEO", "CFO", "CTO", "GDP", "FBI", "CIA", "NBA",
    "DJ", "IQ", "EQ", "MV", "EP", "SEO", "AM", "PM", "NY", "HP",
    "MIT", "UCLA", "NYU", "USC", "RMIT", "NUS", "NTU", "ANU", "LSE",
    "UN", "IMF", "WB", "ADB", "OECD", "UNDP", "UNHCR", "ILO", "IAEA",
    "IBM", "BMW", "LG", "MSI", "AMD", "TSMC", "VW", "GM",
    "BBC", "CNN", "HBO", "MTV", "ESPN", "NFL", "MLB", "UFC", "PSG",
    "HSBC", "ANZ", "UOB", "DBS", "KFC",
    "API", "SDK", "CPU", "GPU", "SSD", "HDD", "OS", "SSL", "HTTP", "HTML",
    "CSS", "SQL", "XML", "DNS", "LAN", "HDMI", "UI", "UX", "QR", "NFC",
    "VR", "AR", "GPT", "LLM", "OCR", "SMS", "MMS", "CMS", "CRM", "ERP",
    "GB", "TB", "MB", "KB",
    "KPI", "OKR", "IPO", "NDA", "MOU", "SME", "CV", "MBA", "ROE",
    "USD", "EUR", "GBP", "JPY", "CNY",
    "MC", "VJ", "BTS", "ASMR", "AFK", "GPA", "CBRE", "KOL", "PT",
    "ATM", "VPN", "CNC", "PCR", "LCD", "RGB", "IPS", "VGA", "FPS",
    "FTP", "MRI", "CT", "ECG", "EEG", "ICU", "BMI", "IVF", "HPV",
    "CPI", "FDI", "ODA", "FTA", "ETF", "ROA", "EPS",
    "ASR", "TTS", "AQI", "CTR", "ROAS", "ML", "DB", "RTX", "MRSA", "ASQ",
    "LSTM", "RNN", "NLP", "TPU", "SLM", "WER", "CER", "VAE", "MoE",
    "LGBT", "PE", "DOP", "SOP", "OEM", "ODM", "OT",
  )

  private fun buildViTopSyllables(): Set<String> {
    val s = HashSet<String>(1200)
    addTopSyllablesChunk1(s)
    addTopSyllablesChunk2(s)
    return s
  }

  private fun addTopSyllablesChunk1(s: MutableSet<String>) {
    s.addAll(
      listOf(
        "toi", "khong", "la", "anh", "co", "ta", "cua", "di", "da", "do",
        "se", "chung", "gi", "mot", "duoc", "va", "lam", "phai", "roi", "nguoi",
        "nay", "cho", "em", "day", "con", "sao", "biet", "ong", "noi", "no",
        "the", "voi", "cau", "lai", "ra", "vay", "de", "nao", "ay", "cai",
        "dang", "muon", "trong", "ma", "nhu", "nhung", "khi", "den", "dau", "chuyen",
        "chi", "ca", "ve", "thi", "ho", "gio", "thoi", "thay", "cung", "vao",
        "cac", "bi", "nghi", "ai", "that", "han", "neu", "minh", "viec", "nua",
        "rat", "vi", "can", "chu", "dieu", "su", "xin", "thu", "chua", "nha",
        "len", "dung", "tu", "me", "nghe", "hon", "moi", "ban", "to", "nen",
        "chet", "may", "on", "tim", "tot", "tin", "hay", "qua", "nhieu", "truoc",
        "cam", "ba", "cong", "nhat", "tao", "bo", "tat", "bao", "tren", "ten",
        "loi", "tai", "thanh", "sau", "chau", "ngay", "khac", "xem", "theo", "chac",
        "gap", "bat", "yeu", "cu", "van", "thich", "cach", "nhin", "song", "bon",
        "luc", "giet", "quan", "chao", "dua", "goi", "het", "hai", "rang", "an",
        "giup", "hieu", "lay", "ngai", "lan", "chinh", "tay", "nhan", "cuoc", "nam",
        "mat", "ha", "vu", "xe", "cha", "khoi", "dinh", "tien", "nhe", "tro",
        "be", "duong", "vang", "gai", "luon", "gia", "nhau", "xuong", "bay", "thua",
        "so", "dong", "ngoai", "toan", "sat", "thuc", "tung", "phong", "thang", "ke",
        "hang", "bang", "chang", "chut", "nho", "nhien", "ly", "hoc", "nhanh", "quay",
        "si", "tuyet", "le", "chien", "hoi", "dai", "tiep", "tinh", "oi", "ben",
        "vui", "gian", "tam", "cuu", "sinh", "tra", "deu", "vai", "nuoc", "giong",
        "danh", "xay", "choi", "trai", "canh", "kia", "ko", "giu", "hanh", "vo",
        "ket", "boi", "hien", "gioi", "vua", "tieng", "tuong", "lo", "dep", "hom",
        "vien", "hinh", "binh", "du", "lon", "sang", "bac", "lau", "than", "thong",
        "giai", "phu", "thuong", "cuoi", "ro", "hop", "trung", "doi", "chay", "them",
        "mang", "xac", "ngu", "troi", "lien", "nghia", "dien", "nu", "phat", "dem",
        "tre", "benh", "gan", "hoan", "truong", "nhi", "dat", "ngoi", "chiec", "xa",
        "coi", "kho", "quyet", "chiu", "nang", "tap", "sung", "vong", "hoac", "sap",
        "xong", "dan", "san", "kiem", "mo", "cao", "uong", "it", "duoi", "chon",
        "vat", "phan", "bien", "long", "loai", "manh", "thuoc", "quai", "phia", "diem",
        "sai", "te", "chan", "khon", "quen", "phut", "ga", "mung", "ky", "kinh",
        "tuan", "mua", "dac", "duy", "tri", "tau", "suc", "quyen", "quy", "pho",
        "buoi", "bai", "mai", "phep", "phap", "khach", "mac", "yen", "quoc", "mau",
        "he", "don", "khien", "pha", "tuc", "tuoi", "chuan", "luat", "phuc", "hiem",
        "hoang", "sach", "tieu", "pham", "chuc", "nhiem", "thoai", "tranh", "gay", "khu",
        "cay", "xau", "xuat", "ao", "sep", "hy", "tiet", "cap", "xu", "tan",
        "thiet", "kha", "lieu", "dia", "lac", "trinh", "thoat", "ngon", "doan", "thien",
        "giao", "lenh", "hua", "som", "dich", "viet", "hoach", "giua", "bong", "nan",
        "nguy", "muc", "phim", "huong", "thuat", "nhoc", "doc", "kieu", "tron", "ruou",
        "buoc", "duc", "my", "hoa", "lap", "tong", "tac", "luong", "tui", "cang",
        "banh", "ngoc", "dam", "tham", "mong", "nghiep", "thuyen", "trang", "ne", "lu",
        "khoe", "hen", "gui", "tru", "khoang", "nhay", "giac", "khoan", "mon", "phi",
      ),
    )
  }

  private fun addTopSyllablesChunk2(s: MutableSet<String>) {
    s.addAll(
      listOf(
        "nghiem", "suy", "suot", "keo", "chong", "khung", "tiec", "bua", "kiep", "tran",
        "im", "buc", "trieu", "quanh", "buon", "rieng", "ngo", "dao", "linh", "chat",
        "hoat", "man", "lich", "gang", "khoa", "nguyen", "lua", "ghet", "ngan", "kien",
        "tha", "thieu", "chia", "cat", "lang", "nhap", "trach", "ghi", "lao", "am",
        "ngua", "huy", "phuong", "toa", "truyen", "ki", "vet", "nhac", "chap", "phien",
        "che", "uoc", "hi", "hat", "khan", "vuot", "thuyet", "nong", "vung", "giay",
        "tich", "thai", "rac", "xet", "kich", "thit", "toc", "thuan", "cham", "lanh",
        "cuc", "nhom", "kim", "ty", "cuon", "mieng", "soat", "tang", "ung", "trom",
        "sua", "ich", "khai", "vuong", "tho", "ti", "hau", "xuc", "bieu", "loan",
        "lop", "bom", "ac", "huynh", "chuong", "li", "dot", "rut", "thoa", "hung",
        "soc", "khau", "luyen", "chim", "xep", "mui", "ngac", "giau", "thuy", "thue",
        "ton", "hong", "vuc", "xanh", "ngung", "sieu", "dap", "diet", "truc", "sot",
        "luu", "say", "khap", "hut", "giam", "giuong", "hao", "xinh", "in", "nui",
        "nguon", "chup", "phe", "huu", "truy", "nem", "nuoi", "nham", "khoc", "keu",
        "hiep", "uy", "ap", "rung", "luan", "lung", "doa", "xung", "bau", "met",
        "nguc", "ham", "mi", "chieu", "sam", "um", "menh", "trien", "sac", "nghien",
        "sa", "vinh", "nga", "tom", "lui", "ninh", "ngoan", "kham", "mien", "ghe",
        "nguoc", "bung", "niem", "rong", "hap", "chiem", "chuot", "deo", "trao", "xuyen",
        "khiep", "meo", "tram", "diep", "xua", "khuyen", "hu", "rua", "tuy", "treo",
        "leo", "coc", "bam", "trua", "nhiet", "ep", "mach", "kip", "thap", "tuoc",
        "mom", "xam", "bia", "phieu", "muoi", "muu", "nat", "ngang", "chai", "lat",
        "bep", "doanh", "goc", "giang", "thao", "sy", "hoai", "huan", "gac", "nau",
        "thach", "guong", "dut", "mao", "mu", "tuyen", "luot", "thung", "om", "phau",
        "xoa", "ngot", "khieu", "gau", "gianh", "quang", "moc", "ran", "uc", "son",
        "huyet", "tach", "kin", "nien", "com", "phao", "khat", "suyt", "nhuc", "ray",
        "cut", "soi", "que", "luoi", "buong", "truot", "kem", "liet", "oc", "khuon",
        "cuong", "khang", "ngam", "nuong", "bop", "tiem", "bui", "map", "xoay", "re",
        "go", "nhot", "au", "choc", "men", "thinh", "chin", "nut", "by", "thoang",
        "dit", "boc", "ru", "xich", "vut", "gion", "ruot", "hit", "giat", "heo",
        "xom", "vuon", "cot", "thiep", "na", "bu", "uu", "mem", "giap", "ghen",
        "tia", "von", "nhip", "phoi", "khoac", "quet", "beo", "cui", "trum", "huyen",
        "kiet", "khich", "thac", "nop", "bach", "bot", "up", "ngui", "nghin", "dum",
        "gop", "xang", "loat", "gom", "guc", "lot", "suong", "ganh", "ngheo", "rot",
        "uot", "chui", "gat", "suat", "rau", "ua", "nguong", "xi", "xuan", "but",
        "khoanh", "khop", "sup", "trat", "chot", "buyt", "got", "nhang", "bap", "non",
        "luoc", "ngao", "rao", "not", "nganh", "cia", "get", "thiu", "chep", "nhet",
        "ngat", "huoc", "kenh", "ghep", "khuc", "chen", "xo", "ron", "nap", "xai",
        "ngap", "hac", "khen", "dech", "pin", "gon", "khoai", "doat", "chem", "ranh",
        "xiu", "chuoc", "viem", "nuot", "run", "ruoi", "trich", "vit", "gium", "dip",
        "let", "nhen", "phun", "cup", "thom", "seo", "chuy", "leu", "rui", "xon",
        "guom", "ri", "qui", "ken", "set", "rap", "diu", "chuon", "lun", "chop",
        "khao", "thieng", "yem", "ngau", "det", "thep", "sanh", "chuoi", "suu", "khinh",
        "bich", "ui", "vach", "suon", "bup", "loc", "at", "kep", "mia", "nhuong",
        "nghich", "giot", "xach", "ven", "rach", "him", "xui", "cheo", "nit", "ang",
        "duyen", "ren", "buom", "khuan", "choang", "kheo", "thau", "gen", "quac", "bun",
        "mieu", "net", "hep", "chun", "gach", "nhuan", "xuoi", "treu", "khuat", "nguyet",
        "nghiet", "soan", "buu", "liu", "hue", "ruc", "nhich", "thet", "nhai", "bit",
        "phung", "vac", "guy", "xot", "lech", "suoi", "dui", "chip", "bum", "nhao",
        "khe", "phet", "tue", "chom", "gam", "khiet",
      ),
    )
  }
}
