package com.nexo.transvideo.core.speech.vieneu

import java.util.concurrent.atomic.AtomicReference

/**
 * URLs, file paths, emails, toneless Vietnamese syllable splitting, and slash expressions
 * — ported from `sea-g2p/src/lang/vi/technical.rs`.
 */
internal object SeaViTechnical {
  private val normDictRef = AtomicReference<SeapPhonemeDict?>(null)

  fun initNormDict(dict: SeapPhonemeDict?) {
    if (dict != null) {
      normDictRef.compareAndSet(null, dict)
    }
  }

  fun setNormDictForTesting(dict: SeapPhonemeDict?) {
    normDictRef.set(dict)
  }

  fun dictHas(word: String): Boolean {
    val d = normDictRef.get() ?: return false
    return d.lookupMerged(word) != null || d.lookupCommon(word) != null
  }

  fun dictHasVi(word: String): Boolean {
    val d = normDictRef.get() ?: return false
    val merged = d.lookupMerged(word)
    if (merged != null && !merged.startsWith("<en>")) return true
    return d.lookupCommon(word) != null
  }

  fun dictHasEn(word: String): Boolean {
    val d = normDictRef.get() ?: return false
    return d.hasEnglish(word)
  }

  fun enMarked(s: String): String {
    val trimmed = s.trim()
    if (trimmed.isEmpty()) return s
    val toks = trimmed.split(Regex("""\s+"""))
    if (toks.isEmpty()) return s
    val need = toks.map { it.length == 1 }
    if (!need.any { it }) return toks.joinToString(" ")

    val out = ArrayList<String>(toks.size)
    val run = ArrayList<String>()
    for (i in toks.indices) {
      if (need[i]) {
        run.add(toks[i])
      } else {
        if (run.isNotEmpty()) {
          out.add("__start_en__${run.joinToString(" ")}__end_en__")
          run.clear()
        }
        out.add(toks[i])
      }
    }
    if (run.isNotEmpty()) {
      out.add("__start_en__${run.joinToString(" ")}__end_en__")
    }
    return out.joinToString(" ")
  }

  private val viOnsets = arrayOf(
    "ngh", "ch", "gh", "gi", "kh", "ng", "nh", "ph", "qu", "th", "tr",
    "b", "c", "d", "g", "h", "k", "l", "m", "n", "p", "r", "s", "t", "v", "x", "",
  )

  private val viRhymes = setOf(
    "a", "ac", "ach", "ai", "am", "an", "ang", "anh", "ao", "ap", "at", "au", "ay",
    "e", "ec", "ech", "em", "en", "eng", "enh", "eo", "ep", "et", "eu",
    "i", "ia", "ich", "iec", "iem", "ien", "ieng", "iep", "iet", "ieu",
    "im", "in", "inh", "ip", "it", "iu",
    "o", "oa", "oac", "oach", "oai", "oan", "oang", "oanh", "oap", "oat", "oay",
    "oc", "oe", "oen", "oeo", "oi", "om", "on", "ong", "ooc", "oong", "op", "ot",
    "u", "ua", "uan", "uat", "uay", "uc", "ue", "uech", "uenh", "ui", "um", "un",
    "ung", "uo", "uoc", "uoi", "uom", "uon", "uong", "uot", "uou", "up", "ut",
    "uu", "uy", "uya", "uych", "uyen", "uyet", "uynh", "uyt", "uyu",
    "y", "yem", "yen", "yet", "yeu",
  )

  private val fileExts = setOf(
    "txt", "log", "tar", "gz", "zip", "rar", "sh", "py", "js", "ts", "cpp",
    "c", "h", "rs", "go", "java", "php", "json", "xml", "yaml", "yml", "md",
    "csv", "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "exe", "dll",
    "so", "config", "ini", "bat", "jpg", "jpeg", "png", "gif", "bmp", "svg",
    "webp", "wav", "mp3", "mp4", "avi", "mkv", "html", "css", "sql", "db",
    "iso", "apk",
  )

  private fun isViSyllable(s: String): Boolean {
    for (onset in viOnsets) {
      if (s.startsWith(onset)) {
        val rhyme = s.substring(onset.length)
        if (rhyme in viRhymes) return true
      }
    }
    return false
  }

  private fun syllableViScore(w: String): Int {
    if (w in ViNormalizerResources.viTopSyllables) return 2
    val d = normDictRef.get()
    if (d != null) {
      val merged = d.lookupMerged(w)
      if (merged != null && !merged.startsWith("<en>")) return 1
      if (d.lookupCommon(w) != null) return 1
    }
    return 0
  }

  private class SplitPath(
    val jsegs: Int,
    val jletters: Int,
    val score: Int,
    val lens: List<Int>,
    val parts: List<Pair<String, Boolean>>,
  )

  private fun isBetterSplit(a: SplitPath, b: SplitPath): Boolean {
    if (a.jsegs != b.jsegs) return a.jsegs < b.jsegs
    if (a.jletters != b.jletters) return a.jletters < b.jletters
    if (a.lens.size != b.lens.size) return a.lens.size < b.lens.size
    if (a.score != b.score) return a.score > b.score
    val minLen = minOf(a.lens.size, b.lens.size)
    for (k in 0 until minLen) {
      val x = a.lens[a.lens.size - 1 - k]
      val y = b.lens[b.lens.size - 1 - k]
      if (x != y) return x > y
    }
    return false
  }

  internal fun splitViSyllables(s: String): List<Pair<String, Boolean>>? {
    if (s.isEmpty() || s.any { it.code >= 128 }) return null
    val n = s.length
    val dp = arrayOfNulls<SplitPath>(n + 1)
    dp[0] = SplitPath(0, 0, 0, emptyList(), emptyList())

    for (i in 0 until n) {
      val base = dp[i] ?: continue

      // Vietnamese syllable up to 7 chars
      val maxVi = minOf(n, i + 7)
      for (j in (i + 1)..maxVi) {
        val seg = s.substring(i, j)
        if (!isViSyllable(seg)) continue
        var sc = syllableViScore(seg)
        val lastPart = base.parts.lastOrNull()
        if (lastPart != null && lastPart.second) {
          if ("${lastPart.first} $seg" in ViNormalizerResources.viBigrams) {
            sc += 3
          }
        }
        val cand = SplitPath(
          jsegs = base.jsegs,
          jletters = base.jletters,
          score = base.score + sc,
          lens = base.lens + (j - i),
          parts = base.parts + (seg to true),
        )
        val old = dp[j]
        if (old == null || isBetterSplit(cand, old)) {
          dp[j] = cand
        }
      }

      // Common English words >= 3 chars
      for (j in (i + 3)..n) {
        val seg = s.substring(i, j)
        if (seg !in EnTopWords.words) continue
        val cand = SplitPath(
          jsegs = base.jsegs,
          jletters = base.jletters,
          score = base.score,
          lens = base.lens + (j - i).coerceAtMost(255),
          parts = base.parts + (seg to false),
        )
        val old = dp[j]
        if (old == null || isBetterSplit(cand, old)) {
          dp[j] = cand
        }
      }

      // Consonant-only foreign piece >= 3 chars
      for (j in (i + 3)..n) {
        val seg = s.substring(i, j)
        if (seg.any { it == 'a' || it == 'e' || it == 'i' || it == 'o' || it == 'u' }) continue
        val cand = SplitPath(
          jsegs = base.jsegs + 1,
          jletters = base.jletters + (j - i),
          score = base.score,
          lens = base.lens + (j - i).coerceAtMost(255),
          parts = base.parts + (seg to false),
        )
        val old = dp[j]
        if (old == null || isBetterSplit(cand, old)) {
          dp[j] = cand
        }
      }
    }

    val best = dp[n] ?: return null
    if (!best.parts.any { it.second }) return null
    return best.parts
  }

  private fun viLetterNames(s: String): String =
    s.map { c ->
      val cl = c.lowercaseChar().toString()
      ViNormalizerResources.viLetterNames[cl] ?: cl
    }.joinToString(" ")

  private fun renderViSplit(pieces: List<Pair<String, Boolean>>): String =
    pieces.joinToString(" ") { (txt, isVi) ->
      if (isVi) {
        txt
      } else if (!txt.any { it == 'a' || it == 'e' || it == 'i' || it == 'o' || it == 'u' }) {
        viLetterNames(txt)
      } else {
        txt
      }
    }

  private fun enChunk(t: String): String {
    var value = t.lowercase()
    if ((t.all { it.isUpperCase() } && t.length <= 4) || t.length <= 2) {
      value = value.map { it.toString() }.joinToString(" ")
    }
    return enMarked(value)
  }

  private fun normLetterChunkEmail(t: String, viCtx: Boolean): String {
    val lw = t.lowercase()
    if (!viCtx) return enMarked(lw)
    if (lw.length == 1 || !lw.any { it == 'a' || it == 'e' || it == 'i' || it == 'o' || it == 'u' || it == 'y' }) {
      return viLetterNames(lw)
    }
    if (dictHas(lw)) return lw
    splitViSyllables(lw)?.let { return renderViSplit(it) }
    return lw
  }

  private fun normLetterChunk(t: String, viCtx: Boolean, afterDot: Boolean): String {
    if (!viCtx) return enChunk(t)
    val lw = t.lowercase()
    if (afterDot && lw in fileExts) {
      if (lw.any { it == 'a' || it == 'e' || it == 'i' || it == 'o' || it == 'u' }) return lw
      return viLetterNames(lw)
    }
    if (t.all { it.isUpperCase() } && t.length in 2..4) {
      return viLetterNames(lw)
    }
    if (lw.length == 1 || !lw.any { it == 'a' || it == 'e' || it == 'i' || it == 'o' || it == 'u' || it == 'y' }) {
      return viLetterNames(lw)
    }
    if (t.any { it.isUpperCase() } && t.any { it.isLowerCase() }) {
      val pieces = ArrayList<String>()
      val cur = StringBuilder()
      for (c in t) {
        if (c.isUpperCase() && cur.isNotEmpty()) {
          pieces.add(cur.toString().lowercase())
          cur.clear()
        }
        cur.append(c)
      }
      if (cur.isNotEmpty()) pieces.add(cur.toString().lowercase())
      if (pieces.size > 1 && pieces.all { isViSyllable(it) }) {
        return pieces.joinToString(" ")
      }
    }
    if (dictHas(lw)) return lw
    splitViSyllables(lw)?.let { return renderViSplit(it) }
    return lw
  }

  private val reTechSplit = Regex("""([./:?&=/_ \-\\#@])""")
  private val reEmailSplit = Regex("""([._\-+])""")
  private val reSubTokens = Regex("""[a-zA-Z]+|\d+""")

  val reTechnical: Regex = Regex(
    listOf(
      """\b(?:https?|ftp)://[\p{L}0-9.\-_~:/?#\[\]@!$&'()*+,;=]+\b""",
      """\b(?:www\.)[\p{L}0-9.\-_~:/?#\[\]@!$&'()*+,;=]+\b""",
      """\b[A-Za-z0-9.\-]+(?:\.com|\.vn|\.net|\.org|\.gov|\.edu|\.io|\.biz|\.info|\.dev|\.shop|\.app|\.tech|\.studio|\.online|\.store|\.ai|\.ly|\.me|\.gle|\.cc|\.co|\.tv|\.xyz|\.site|\.link|\.page|\.blog|\.news|\.pro)(?:[/?#][\p{L}0-9.\-_~:/?#\[\]@!$&'()*+,;=]*)?\b""",
      """(?<![\w\\])\\\\[a-zA-Z0-9._\-]+(?:\\[\p{L}0-9._\-]+)*\\?""",
      """(?<![\w\\])\\[a-zA-Z0-9._\-]+(?:\\[\p{L}0-9._\-]+)+\\?""",
      """(?<!\w)/[a-zA-Z0-9._\-/]{2,}\b""",
      """\b[a-zA-Z]:\\[a-zA-Z0-9._\\\-]+\b""",
      """\b[a-zA-Z0-9._\-]+\.(?:txt|log|tar|gz|zip|sh|py|js|cpp|h|json|xml|yaml|yml|md|csv|pdf|docx|xlsx|exe|dll|so|config)\b""",
      """\b[a-zA-Z][a-zA-Z0-9]*(?:[._\-][a-zA-Z0-9]+){2,}\b""",
      """\b[a-fA-F0-9]{1,4}(?::[a-fA-F0-9]{1,4}){3,7}\b""",
    ).joinToString("|"),
    RegexOption.IGNORE_CASE,
  )

  val reEmail: Regex = Regex(
    """\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b""",
    RegexOption.IGNORE_CASE,
  )

  private val reSlashNumber = Regex("""(?<![a-zA-Z\d,.])(\d+)/(\d+)(?![\d,.])""")
  private val reNegFrac = Regex("""(?:=|\s)-((\d+)/(\d+))""")
  private val reSlashAlnum = Regex("""(?<![a-zA-Z\d,.])(\d+)/(\d+[a-zA-Z][a-zA-Z0-9]*)""")

  private fun isAsciiAlphaNum(c: Char): Boolean =
    c in '0'..'9' || c in 'a'..'z' || c in 'A'..'Z'

  private fun splitKeepingMatches(text: String, regex: Regex): List<String> {
    val segments = ArrayList<String>()
    var last = 0
    for (mat in regex.findAll(text)) {
      segments.add(text.substring(last, mat.range.first))
      segments.add(mat.value)
      last = mat.range.last + 1
    }
    segments.add(text.substring(last))
    return segments
  }

  fun normalizeTechnical(text: String, viCtx: Boolean, enCtx: Boolean): String {
    val slashName = if (enCtx) "slash" else if (viCtx) "gạch chéo" else "gạch"
    val hyphenName = if (enCtx) "dash" else if (viCtx) "gạch nối" else "gạch ngang"
    val dotName = if (enCtx) "dot" else "chấm"
    val underscoreName = if (enCtx) "underscore" else "gạch dưới"
    val colonName = if (enCtx) "colon" else "hai chấm"

    return reTechnical.replace(text) { m ->
      val orig = m.value
      var rest = orig
      val res = ArrayList<String>()

      val pIdx = orig.lowercase().indexOf("://")
      if (pIdx >= 0) {
        val protocol = orig.substring(0, pIdx)
        if (viCtx) {
          res.add(viLetterNames(protocol.lowercase()))
          res.add("hai chấm gạch chéo gạch chéo")
        } else {
          val pNorm = if ((protocol.all { it.isUpperCase() } && protocol.length <= 4) || protocol.length <= 3) {
            protocol.lowercase().map { it.toString() }.joinToString(" ")
          } else {
            protocol.lowercase()
          }
          res.add(enMarked(pNorm))
          if (enCtx) res.add("colon slash slash")
        }
        rest = orig.substring(pIdx + 3)
      } else if (orig.startsWith('/')) {
        res.add(slashName)
        rest = orig.substring(1)
      }

      val segments = splitKeepingMatches(rest, reTechSplit)
      var idx = 0
      var afterDot = false
      while (idx < segments.size) {
        val s = segments[idx]
        if (s.isEmpty()) {
          idx++
          continue
        }
        var nextAfterDot = false
        when (s) {
          "." -> {
            var nextSeg = ""
            for (j in (idx + 1) until segments.size) {
              val sj = segments[j]
              if (sj.isNotEmpty() && !("./:?&=/_ -\\".contains(sj))) {
                nextSeg = sj
                break
              }
            }
            val nextLower = nextSeg.lowercase()
            val mappedSuffix = if (!enCtx && nextSeg.isNotEmpty()) {
              ViNormalizerResources.domainSuffixMap[nextLower]
            } else {
              null
            }
            if (mappedSuffix != null) {
              res.add("chấm")
              res.add(mappedSuffix)
              idx++
              while (idx < segments.size && (segments[idx].isEmpty() || segments[idx].lowercase() != nextLower)) {
                idx++
              }
              idx++
              continue
            }
            res.add(dotName)
            nextAfterDot = true
          }
          "/", "\\" -> res.add(slashName)
          "-" -> res.add(hyphenName)
          "_" -> res.add(underscoreName)
          ":" -> res.add(colonName)
          "?" -> res.add(if (enCtx) "question mark" else "hỏi chấm")
          "&" -> res.add(if (enCtx) "and" else "và")
          "=" -> res.add(if (enCtx) "equals" else "bằng")
          "#" -> res.add(if (enCtx) "hash" else "thăng")
          "@" -> res.add(if (enCtx) "at" else "a còng")
          else -> {
            if (s.any { it.isLetter() && it.code >= 128 }) {
              res.add(s.lowercase())
            } else if (!enCtx && ViNormalizerResources.domainSuffixMap.containsKey(s.lowercase())) {
              res.add(ViNormalizerResources.domainSuffixMap.getValue(s.lowercase()))
            } else if (s.all { isAsciiAlphaNum(it) }) {
              fun digits(d: String): String = if (enCtx) {
                EnNumberWords.n2wEnDigits(d)
              } else {
                d.map { ViNumberWords.n2wSingle(it.toString()) }.joinToString(" ")
              }

              if (s.all { it in '0'..'9' }) {
                res.add(digits(s))
              } else {
                val subTokens = reSubTokens.findAll(s).map { it.value }.toList()
                if (subTokens.size > 1) {
                  for (t in subTokens) {
                    if (t.all { it in '0'..'9' }) {
                      res.add(digits(t))
                    } else {
                      res.add(normLetterChunk(t, viCtx, afterDot))
                    }
                  }
                } else {
                  res.add(normLetterChunk(s, viCtx, afterDot))
                }
              }
            } else {
              for (ch in s.lowercase()) {
                when {
                  ch in '0'..'9' -> res.add(ViNumberWords.n2wSingle(ch.toString()))
                  ch.isLetterOrDigit() -> {
                    val key = ch.toString()
                    res.add(ViNormalizerResources.viLetterNames[key] ?: key)
                  }
                  else -> res.add(ch.toString())
                }
              }
            }
          }
        }
        afterDot = nextAfterDot
        idx++
      }
      res.joinToString(" ").replace("  ", " ").trim()
    }
  }

  fun normalizeEmails(text: String, viCtx: Boolean, enCtx: Boolean): String {
    val hyphenName = if (enCtx) "dash" else if (viCtx) "gạch nối" else "gạch ngang"
    val dotName = if (enCtx) "dot" else "chấm"
    val atName = if (enCtx) "at" else "a còng"

    return reEmail.replace(text) { m ->
      val email = m.value
      val parts = email.split('@')
      if (parts.size != 2) return@replace email

      val userPart = parts[0]
      val domainPart = parts[1]

      fun normSegment(s: String): String {
        if (s.isEmpty()) return ""
        if (s.all { it in '0'..'9' }) {
          return if (enCtx) EnNumberWords.n2wEn(s) else ViNumberWords.n2w(s)
        }
        if (s.all { isAsciiAlphaNum(it) }) {
          val subTokens = reSubTokens.findAll(s).map { it.value }.toList()
          if (subTokens.size > 1) {
            return subTokens.joinToString(" ") { t ->
              if (t.all { it in '0'..'9' }) {
                if (enCtx) EnNumberWords.n2wEn(t) else ViNumberWords.n2w(t)
              } else {
                normLetterChunkEmail(t, viCtx)
              }
            }
          }
          return normLetterChunkEmail(s, viCtx)
        }
        val res = ArrayList<String>()
        for (ch in s.lowercase()) {
          when {
            ch in '0'..'9' -> res.add(ViNumberWords.n2wSingle(ch.toString()))
            ch.isLetterOrDigit() -> {
              val key = ch.toString()
              res.add(ViNormalizerResources.viLetterNames[key] ?: key)
            }
            else -> res.add(ch.toString())
          }
        }
        return res.joinToString(" ")
      }

      fun processPart(p: String, isDomain: Boolean): String {
        val segments = splitKeepingMatches(p, reEmailSplit)
        val res = ArrayList<String>()
        var idx = 0
        while (idx < segments.size) {
          val s = segments[idx]
          if (s.isEmpty()) {
            idx++
            continue
          }
          when (s) {
            "." -> {
              if (isDomain) {
                var nextSeg = ""
                var peekIdx = -1
                for (j in (idx + 1) until segments.size) {
                  val sj = segments[j]
                  if (sj.isNotEmpty() && !("._-+".contains(sj))) {
                    nextSeg = sj
                    peekIdx = j
                    break
                  }
                }
                val suffixVal = if (!enCtx && nextSeg.isNotEmpty()) {
                  ViNormalizerResources.domainSuffixMap[nextSeg.lowercase()]
                } else {
                  null
                }
                if (suffixVal != null) {
                  res.add("chấm")
                  res.add(suffixVal)
                  idx = peekIdx + 1
                  continue
                }
              }
              res.add(dotName)
            }
            "_" -> res.add(if (enCtx) "underscore" else "gạch dưới")
            "-" -> res.add(hyphenName)
            "+" -> res.add(if (enCtx) "plus" else "cộng")
            else -> res.add(normSegment(s))
          }
          idx++
        }
        return res.joinToString(" ")
      }

      val userNorm = processPart(userPart, false)
      val domainPartLower = domainPart.lowercase()
      val domainNorm = if (!enCtx) {
        ViNormalizerResources.commonEmailDomains[domainPartLower] ?: processPart(domainPart, true)
      } else {
        processPart(domainPart, true)
      }
      "$userNorm $atName $domainNorm".replace("  ", " ").trim()
    }
  }

  private val reWordSlash = Regex("""\p{L}+(?:/\p{L}+)+""")

  private val alternativeWords = setOf(
    "anh", "chị", "em", "ông", "bà", "cô", "chú", "bác", "cậu", "mợ", "dì",
    "thím", "cháu", "con", "bố", "mẹ", "ba", "má", "cha", "bạn", "thầy",
    "vợ", "chồng", "nội", "ngoại",
    "nam", "nữ", "trai", "gái",
    "và", "hoặc", "hay",
    "có", "không", "đúng", "sai", "được", "chưa", "rồi",
    "and", "or", "yes", "no", "he", "she", "his", "her", "him",
  )

  private fun slashBetweenWords(text: String): String {
    return reWordSlash.replace(text) { m ->
      val word = m.value
      fun glued(c: Char?): Boolean = c != null && ((c in '0'..'9') || c == '/' || c == '.' || c == '_')
      val prevChar = if (m.range.first > 0) text[m.range.first - 1] else null
      val nextIdx = m.range.last + 1
      val nextChar = if (nextIdx < text.length) text[nextIdx] else null
      if (glued(prevChar) || glued(nextChar)) {
        return@replace word
      }
      val parts = word.split('/')
      if (parts.all { it.lowercase() in alternativeWords }) {
        parts.joinToString(" ")
      } else {
        word
      }
    }
  }

  fun normalizeSlashes(text: String): String {
    val unslashed = slashBetweenWords(text)
    val res = reNegFrac.replace(unslashed) { m ->
      val prefix = if (m.value.startsWith('=')) "= âm " else " âm "
      "$prefix${m.groupValues[1]}"
    }

    val res2 = reSlashAlnum.replace(res) { m ->
      val n1 = m.groupValues[1]
      val alnum = m.groupValues[2]
      val spoken = reSubTokens.findAll(alnum).map { sub ->
        val t = sub.value
        if (t.all { it in '0'..'9' }) {
          ViNumberWords.n2w(t)
        } else {
          t.map { c ->
            val cl = c.lowercaseChar().toString()
            ViNormalizerResources.viLetterNames[cl] ?: cl
          }.joinToString(" ")
        }
      }.joinToString(" ")
      "${ViNumberWords.n2w(n1)} trên $spoken"
    }

    return reSlashNumber.replace(res2) { m ->
      "${ViNumberWords.n2w(m.groupValues[1])} trên ${ViNumberWords.n2w(m.groupValues[2])}"
    }
  }
}
