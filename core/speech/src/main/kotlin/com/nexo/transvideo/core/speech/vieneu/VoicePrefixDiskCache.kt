package com.nexo.transvideo.core.speech.vieneu

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Pure-JVM atomic binary disk cache for precomputed VieNeu Turbo voice prefixes
 * (`speakerAnchor` + `refEmbeds`) to skip redundant embedding recomputation across sessions.
 */
object VoicePrefixDiskCache {
    private val MAGIC = byteArrayOf('N'.code.toByte(), 'X'.code.toByte(), 'P'.code.toByte(), 'C'.code.toByte())
    private const val FORMAT_VERSION = 1

    data class Entry(
        val anchor: FloatArray?,
        val refRowsCount: Int,
        val refEmbeds: FloatArray?,
    )

    fun cacheFile(
        cacheDir: File,
        spkHash: Int,
        spkSize: Int,
        refHash: Int,
        refCount: Int,
        useRefCodes: Boolean,
        hiddenSize: Int,
    ): File = File(
        cacheDir,
        "prefix_${spkHash.toUInt()}_${spkSize}_${refHash.toUInt()}_${refCount}_${if (useRefCodes) 1 else 0}_h${hiddenSize}.bin",
    )

    fun read(file: File, expectedHiddenSize: Int, expectedRefCount: Int): Entry? {
        if (!file.isFile || file.length() < 16L) return null
        return runCatching {
            DataInputStream(BufferedInputStream(FileInputStream(file), 8192)).use { input ->
                val magic = ByteArray(4)
                input.readFully(magic)
                if (!magic.contentEquals(MAGIC)) return null
                val ver = input.readInt()
                if (ver != FORMAT_VERSION) return null
                val hasAnchor = input.readByte().toInt() != 0
                val anchorLen = input.readInt()
                val anchor = if (hasAnchor) {
                    if (anchorLen != expectedHiddenSize) return null
                    FloatArray(anchorLen) { input.readFloat() }
                } else {
                    if (anchorLen != 0) return null
                    null
                }
                val refRowsCount = input.readInt()
                val refEmbedsLen = input.readInt()
                if (refRowsCount != expectedRefCount) return null
                val expectedEmbedLen = refRowsCount * expectedHiddenSize
                if (refEmbedsLen != 0 && refEmbedsLen != expectedEmbedLen) return null
                val refEmbeds = if (refEmbedsLen > 0) {
                    FloatArray(refEmbedsLen) { input.readFloat() }
                } else {
                    null
                }
                Entry(anchor = anchor, refRowsCount = refRowsCount, refEmbeds = refEmbeds)
            }
        }.onFailure {
            runCatching { file.delete() }
        }.getOrNull()
    }

    fun write(file: File, entry: Entry) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            DataOutputStream(BufferedOutputStream(FileOutputStream(tmp), 8192)).use { out ->
                out.write(MAGIC)
                out.writeInt(FORMAT_VERSION)
                val anchor = entry.anchor
                if (anchor != null) {
                    out.writeByte(1)
                    out.writeInt(anchor.size)
                    for (v in anchor) out.writeFloat(v)
                } else {
                    out.writeByte(0)
                    out.writeInt(0)
                }
                val refEmbeds = entry.refEmbeds
                out.writeInt(entry.refRowsCount)
                if (refEmbeds != null && refEmbeds.isNotEmpty()) {
                    out.writeInt(refEmbeds.size)
                    for (v in refEmbeds) out.writeFloat(v)
                } else {
                    out.writeInt(0)
                }
            }
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }
    }
}
