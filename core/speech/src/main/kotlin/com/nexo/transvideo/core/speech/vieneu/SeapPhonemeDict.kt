package com.nexo.transvideo.core.speech.vieneu

import java.io.File

/**
 * Pure Kotlin reader for `sea_g2p.bin` ("SEAP" binary phoneme dictionary format v1 and v2),
 * faithfully ported from `sea-g2p/src/dict.rs`.
 */
class SeapPhonemeDict private constructor(
  private val data: ByteArray,
  val version: Int,
  val stringCount: Int,
  val mergedCount: Int,
  val commonCount: Int,
  private val stringOffsetsPos: Int,
  private val mergedPos: Int,
  private val commonPos: Int,
  private val stringBase: Int,
  private val sections: List<Section>,
) {
  data class Section(val kind: Int, val count: Int, val pos: Int)

  companion object {
    const val SECTION_TH = 3
    const val SECTION_TH_FREQ = 4
    const val SECTION_ID = 5

    fun load(file: File): SeapPhonemeDict {
      require(file.isFile && file.length() >= 32L) {
        "Tệp từ điển sea_g2p.bin không hợp lệ: ${file.absolutePath}"
      }
      return fromBytes(file.readBytes())
    }

    fun fromBytes(bytes: ByteArray): SeapPhonemeDict {
      require(
        bytes.size >= 32 &&
          bytes[0] == 'S'.code.toByte() &&
          bytes[1] == 'E'.code.toByte() &&
          bytes[2] == 'A'.code.toByte() &&
          bytes[3] == 'P'.code.toByte(),
      ) {
        "Định dạng SEAP không hợp lệ."
      }

      val version = u32(bytes, 4)
      val stringCount = u32(bytes, 8)
      val mergedCount = u32(bytes, 12)
      val commonCount = u32(bytes, 16)
      val stringOffsetsPos = u32(bytes, 20)
      val mergedPos = u32(bytes, 24)
      val commonPos = u32(bytes, 28)

      val stringBase: Int
      val sections: List<Section>
      if (version >= 2) {
        require(bytes.size >= 48) { "Tiêu đề SEAP v2 bị cắt cụt." }
        val sectionCount = u32(bytes, 32)
        val sectionsPos = u32(bytes, 36)
        val list = ArrayList<Section>(sectionCount)
        for (i in 0 until sectionCount) {
          val p = sectionsPos + i * 12
          require(p + 12 <= bytes.size) { "Bảng section SEAP v2 bị cắt cụt." }
          val kind = u32(bytes, p)
          val count = u32(bytes, p + 4)
          val pos = u32(bytes, p + 8)
          list.add(Section(kind, count, pos))
        }
        stringBase = 48
        sections = list
      } else {
        stringBase = 32
        sections = emptyList()
      }

      return SeapPhonemeDict(
        data = bytes,
        version = version,
        stringCount = stringCount,
        mergedCount = mergedCount,
        commonCount = commonCount,
        stringOffsetsPos = stringOffsetsPos,
        mergedPos = mergedPos,
        commonPos = commonPos,
        stringBase = stringBase,
        sections = sections,
      )
    }

    private fun u32(bytes: ByteArray, off: Int): Int {
      return (bytes[off].toInt() and 0xFF) or
        ((bytes[off + 1].toInt() and 0xFF) shl 8) or
        ((bytes[off + 2].toInt() and 0xFF) shl 16) or
        ((bytes[off + 3].toInt() and 0xFF) shl 24)
    }
  }

  private fun getStringSpan(id: Int): Pair<Int, Int> {
    if (id < 0 || id >= stringCount) return 0 to 0
    val offPtr = stringOffsetsPos + id * 4
    if (offPtr + 4 > data.size) return 0 to 0
    val offset = u32(data, offPtr)
    val start = stringBase + offset
    if (start < 0 || start >= data.size) return 0 to 0
    var end = start
    while (end < data.size && data[end] != 0.toByte()) {
      end++
    }
    return start to end
  }

  private fun getString(id: Int): String {
    val (start, end) = getStringSpan(id)
    if (end <= start) return ""
    return String(data, start, end - start, Charsets.UTF_8)
  }

  private fun compareSpanWithUtf8(start: Int, end: Int, keyUtf8: ByteArray): Int {
    val lenA = end - start
    val lenB = keyUtf8.size
    val minLen = minOf(lenA, lenB)
    for (i in 0 until minLen) {
      val a = data[start + i].toInt() and 0xFF
      val b = keyUtf8[i].toInt() and 0xFF
      if (a != b) return a - b
    }
    return lenA - lenB
  }

  fun lookupMerged(word: String): String? {
    if (mergedCount <= 0) return null
    val keyUtf8 = word.toByteArray(Charsets.UTF_8)
    var low = 0
    var high = mergedCount - 1
    while (low <= high) {
      val mid = (low + high) ushr 1
      val ptr = mergedPos + mid * 8
      if (ptr + 8 > data.size) return null
      val wId = u32(data, ptr)
      val (start, end) = getStringSpan(wId)
      val cmp = compareSpanWithUtf8(start, end, keyUtf8)
      when {
        cmp == 0 -> return getString(u32(data, ptr + 4))
        cmp < 0 -> low = mid + 1
        else -> high = mid - 1
      }
    }
    return null
  }

  fun lookupCommon(word: String): Pair<String, String>? {
    if (commonCount <= 0) return null
    val keyUtf8 = word.toByteArray(Charsets.UTF_8)
    var low = 0
    var high = commonCount - 1
    while (low <= high) {
      val mid = (low + high) ushr 1
      val ptr = commonPos + mid * 12
      if (ptr + 12 > data.size) return null
      val wId = u32(data, ptr)
      val (start, end) = getStringSpan(wId)
      val cmp = compareSpanWithUtf8(start, end, keyUtf8)
      when {
        cmp == 0 -> return getString(u32(data, ptr + 4)) to getString(u32(data, ptr + 8))
        cmp < 0 -> low = mid + 1
        else -> high = mid - 1
      }
    }
    return null
  }

  fun lookupSection(kind: Int, word: String): String? {
    val sec = sections.firstOrNull { it.kind == kind } ?: return null
    if (sec.count <= 0) return null
    val keyUtf8 = word.toByteArray(Charsets.UTF_8)
    var low = 0
    var high = sec.count - 1
    while (low <= high) {
      val mid = (low + high) ushr 1
      val ptr = sec.pos + mid * 8
      if (ptr + 8 > data.size) return null
      val wId = u32(data, ptr)
      val (start, end) = getStringSpan(wId)
      val cmp = compareSpanWithUtf8(start, end, keyUtf8)
      when {
        cmp == 0 -> return getString(u32(data, ptr + 4))
        cmp < 0 -> low = mid + 1
        else -> high = mid - 1
      }
    }
    return null
  }

  fun hasEnglish(word: String): Boolean {
    val merged = lookupMerged(word)
    if (merged != null && merged.startsWith("<en>")) return true
    return lookupCommon(word) != null
  }
}
