package com.nexo.transvideo.core.speech.vieneu

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

data class NpyArray(
  val data: FloatArray,
  val shape: LongArray,
)

/**
 * Pure Kotlin reader for uncompressed or compressed NumPy `.npz` archives (`.npy` v1.0/v2.0/v3.0).
 */
object NpzArchive {
  private val magic = byteArrayOf(0x93.toByte(), 'N'.code.toByte(), 'U'.code.toByte(), 'M'.code.toByte(), 'P'.code.toByte(), 'Y'.code.toByte())
  private val shapeRegex = Regex("""'shape'\s*:\s*\(([^)]*)\)""")
  private val descrRegex = Regex("""'descr'\s*:\s*'([^']+)'""")
  private val fortranRegex = Regex("""'fortran_order'\s*:\s*(True|False)""")

  fun readFloatArrays(npzFile: File): Map<String, NpyArray> {
    val result = mutableMapOf<String, NpyArray>()
    ZipFile(npzFile).use { zip ->
      val entries = zip.entries()
      while (entries.hasMoreElements()) {
        val entry = entries.nextElement()
        if (!entry.name.endsWith(".npy")) continue
        val key = entry.name.removeSuffix(".npy")
        val bytes = zip.getInputStream(entry).use { it.readBytes() }
        result[key] = parseNpy(bytes)
      }
    }
    return result
  }

  /**
   * Reads only the requested array keys from an `.npz` archive to avoid allocating huge unused
   * arrays (e.g., skipping the ~50 MB `audio_emb` table when only `xvec_*` projection weights are needed).
   */
  fun readFloatArraysByKeys(npzFile: File, keys: Set<String>): Map<String, NpyArray> {
    if (keys.isEmpty()) return emptyMap()
    val result = mutableMapOf<String, NpyArray>()
    ZipFile(npzFile).use { zip ->
      for (key in keys) {
        val entry = zip.getEntry("$key.npy") ?: continue
        val bytes = zip.getInputStream(entry).use { it.readBytes() }
        result[key] = parseNpy(bytes)
      }
    }
    return result
  }

  fun parseNpy(bytes: ByteArray): NpyArray {
    require(bytes.size >= 10) { "NPY buffer too small (${bytes.size} bytes)" }
    for (i in magic.indices) {
      require(bytes[i] == magic[i]) { "Invalid NPY magic header" }
    }
    val major = bytes[6].toInt() and 0xFF
    val headerLen: Int
    val headerStart: Int
    if (major == 1) {
      headerLen = ((bytes[9].toInt() and 0xFF) shl 8) or (bytes[8].toInt() and 0xFF)
      headerStart = 10
    } else {
      require(bytes.size >= 12) { "NPY v$major buffer too small" }
      headerLen = ((bytes[11].toInt() and 0xFF) shl 24) or
        ((bytes[10].toInt() and 0xFF) shl 16) or
        ((bytes[9].toInt() and 0xFF) shl 8) or
        (bytes[8].toInt() and 0xFF)
      headerStart = 12
    }

    val dataOffset = headerStart + headerLen
    require(dataOffset <= bytes.size) { "NPY header extends past EOF ($dataOffset > ${bytes.size})" }

    val charset = if (major >= 3) Charsets.UTF_8 else Charsets.ISO_8859_1
    val headerStr = String(bytes, headerStart, headerLen, charset)

    val descr = descrRegex.find(headerStr)?.groupValues?.get(1) ?: "<f4"
    val fortran = fortranRegex.find(headerStr)?.groupValues?.get(1) == "True"
    require(!fortran) { "Fortran-order NPY arrays are not supported" }

    val shapeTokens = shapeRegex.find(headerStr)?.groupValues?.get(1)
      ?.split(',')
      ?.map { it.trim() }
      ?.filter { it.isNotEmpty() }
      .orEmpty()
    val shape = shapeTokens.mapNotNull { it.toLongOrNull() }.toLongArray()

    val byteOrder = if (descr.startsWith('>')) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN
    val elemLen = bytes.size - dataOffset
    val buf = ByteBuffer.wrap(bytes, dataOffset, elemLen).order(byteOrder)

    val floats = when {
      descr.endsWith("f4") -> {
        val fb = buf.asFloatBuffer()
        FloatArray(fb.remaining()).also { fb.get(it) }
      }
      descr.endsWith("f8") -> {
        val db = buf.asDoubleBuffer()
        FloatArray(db.remaining()) { db.get().toFloat() }
      }
      descr.endsWith("f2") -> {
        val sb = buf.asShortBuffer()
        FloatArray(sb.remaining()) { halfToFloat(sb.get().toInt() and 0xFFFF) }
      }
      else -> error("Unsupported NPY dtype '$descr'")
    }

    return NpyArray(data = floats, shape = shape)
  }

  private fun halfToFloat(hbits: Int): Float {
    val mant = hbits and 0x03FF
    var exp = hbits and 0x7C00
    if (exp == 0x7C00) {
      exp = 0x3FC00
    } else if (exp != 0) {
      exp += 0x1C000
    } else if (mant != 0) {
      exp = 0x1C400
      var m = mant
      while ((m and 0x0400) == 0) {
        m = m shl 1
        exp -= 0x400
      }
      m = m and 0x03FF
      return java.lang.Float.intBitsToFloat(((hbits and 0x8000) shl 16) or ((exp or m) shl 13))
    }
    return java.lang.Float.intBitsToFloat(((hbits and 0x8000) shl 16) or ((exp or mant) shl 13))
  }
}
