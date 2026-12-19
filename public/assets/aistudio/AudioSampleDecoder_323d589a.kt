package com.nexo.tts.core.nativetts

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min

/**
 * Slices a [DecodedMonoAudio] buffer to `[startSec, endSec]` in seconds.
 * When `endSec <= startSec`, returns the original buffer unchanged.
 */
fun DecodedMonoAudio.sliceSeconds(startSec: Float, endSec: Float): DecodedMonoAudio {
  if (samples.isEmpty() || sampleRate <= 0 || endSec <= startSec) return this
  val startIdx = (startSec.coerceAtLeast(0f) * sampleRate).toInt().coerceIn(0, samples.size)
  val endIdx = (endSec.coerceAtLeast(0f) * sampleRate).toInt().coerceIn(startIdx, samples.size)
  if (endIdx - startIdx <= 0) return this
  return DecodedMonoAudio(samples.copyOfRange(startIdx, endIdx), sampleRate)
}

/**
 * Decodes local audio files or Android content URIs into mono float32 PCM (`DecodedMonoAudio`).
 * Supports fast RIFF WAV decoding and `MediaExtractor` + `MediaCodec` fallback for MP3/M4A/OGG/AAC/FLAC.
 */
object AudioSampleDecoder {
  private const val CODEC_TIMEOUT_US = 10_000L

  fun decodeAndPreclean(
    context: Context,
    uri: Uri,
    maxSeconds: Float = 32f,
    trimStartSec: Float = 0f,
    trimEndSec: Float = 0f,
  ): DecodedMonoAudio {
    val temp = File.createTempFile("nexo_ref_decode_", ".audio", context.cacheDir)
    return try {
      context.contentResolver.openInputStream(uri)?.use { input ->
        temp.outputStream().use { output -> input.copyTo(output) }
      } ?: error("Không thể đọc tệp âm thanh đã chọn.")
      decodeAndPreclean(temp, maxSeconds, trimStartSec, trimEndSec)
    } finally {
      temp.delete()
    }
  }

  fun decodeToMonoFloat(
    context: Context,
    uri: Uri,
    maxSeconds: Float = 60f,
  ): DecodedMonoAudio {
    val temp = File.createTempFile("nexo_raw_decode_", ".audio", context.cacheDir)
    return try {
      context.contentResolver.openInputStream(uri)?.use { input ->
        temp.outputStream().use { output -> input.copyTo(output) }
      } ?: error("Không thể đọc tệp âm thanh đã chọn.")
      decodeToMonoFloat(temp, maxSeconds)
    } finally {
      temp.delete()
    }
  }

  fun decodeToMonoFloat(
    file: File,
    maxSeconds: Float = 600f,
  ): DecodedMonoAudio {
    require(file.isFile && file.length() > 0L) { "Tệp âm thanh không tồn tại hoặc rỗng." }
    return tryDecodeWavFast(file, maxSeconds) ?: decodeWithMediaCodec(file, maxSeconds)
  }

  fun decodeAndPreclean(
    file: File,
    maxSeconds: Float = 32f,
    trimStartSec: Float = 0f,
    trimEndSec: Float = 0f,
  ): DecodedMonoAudio {
    require(file.isFile && file.length() > 0L) { "Tệp âm thanh không tồn tại hoặc rỗng." }
    val decodeCap = if (trimEndSec > trimStartSec) maxOf(maxSeconds, trimEndSec + 1f) else maxSeconds
    val raw = tryDecodeWavFast(file, decodeCap) ?: decodeWithMediaCodec(file, decodeCap)
    val ranged = if (trimEndSec > trimStartSec + 0.1f) {
      raw.sliceSeconds(trimStartSec, trimEndSec)
    } else {
      raw
    }
    val trimmed = VieNeuAudioDsp.trimEdgeSilence(ranged.samples, ranged.sampleRate, topDb = 30f)
    return DecodedMonoAudio(trimmed, ranged.sampleRate)
  }

  private fun tryDecodeWavFast(file: File, maxSeconds: Float): DecodedMonoAudio? {
    return runCatching {
      RandomAccessFile(file, "r").use { raf ->
        if (raf.length() < 44L) return@use null
        val header12 = ByteArray(12)
        raf.readFully(header12)
        val riff = String(header12, 0, 4, Charsets.US_ASCII)
        val wave = String(header12, 8, 4, Charsets.US_ASCII)
        if (riff != "RIFF" || wave != "WAVE") return@use null

        var audioFormat = 0
        var channels = 1
        var sampleRate = 0
        var bitsPerSample = 16
        var dataOffset = -1L
        var dataSize = 0L

        val chunkHdr = ByteArray(8)
        while (raf.filePointer + 8 <= raf.length()) {
          raf.readFully(chunkHdr)
          val id = String(chunkHdr, 0, 4, Charsets.US_ASCII)
          val size = ByteBuffer.wrap(chunkHdr, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
          when (id) {
            "fmt " -> {
              if (size < 16) return@use null
              val fmtBytes = ByteArray(size.toInt())
              raf.readFully(fmtBytes)
              val bb = ByteBuffer.wrap(fmtBytes).order(ByteOrder.LITTLE_ENDIAN)
              audioFormat = bb.short.toInt() and 0xFFFF
              channels = bb.short.toInt() and 0xFFFF
              sampleRate = bb.int
              bb.int // byteRate
              bb.short // blockAlign
              bitsPerSample = bb.short.toInt() and 0xFFFF
            }
            "data" -> {
              dataOffset = raf.filePointer
              dataSize = min(size, raf.length() - dataOffset)
              break
            }
            else -> {
              val skip = size + (size and 1L)
              raf.seek(min(raf.length(), raf.filePointer + skip))
            }
          }
        }

        if (dataOffset < 0 || sampleRate <= 0 || channels <= 0) return@use null
        val isPcm = audioFormat == 1 && (bitsPerSample == 16 || bitsPerSample == 24 || bitsPerSample == 32)
        val isFloat = audioFormat == 3 && bitsPerSample == 32
        if (!isPcm && !isFloat) return@use null

        val bytesPerSample = bitsPerSample / 8
        val frameSize = bytesPerSample * channels
        val totalFrames = (dataSize / frameSize).toInt()
        val maxFrames = if (maxSeconds > 0f) (sampleRate * maxSeconds).toInt() else totalFrames
        val framesToRead = min(totalFrames, maxFrames)
        if (framesToRead <= 0) return@use null

        val dataBytes = ByteArray(framesToRead * frameSize)
        raf.seek(dataOffset)
        raf.readFully(dataBytes)
        val bb = ByteBuffer.wrap(dataBytes).order(ByteOrder.LITTLE_ENDIAN)

        val mono = FloatArray(framesToRead)
        for (i in 0 until framesToRead) {
          var sum = 0.0
          for (ch in 0 until channels) {
            sum += when {
              isFloat -> bb.float.toDouble()
              bitsPerSample == 16 -> bb.short.toDouble() / 32768.0
              bitsPerSample == 24 -> {
                val b0 = bb.get().toInt() and 0xFF
                val b1 = bb.get().toInt() and 0xFF
                val b2 = bb.get().toInt() // signed high byte
                ((b2 shl 16) or (b1 shl 8) or b0).toDouble() / 8388608.0
              }
              else -> bb.int.toDouble() / 2147483648.0
            }
          }
          mono[i] = (sum / channels).toFloat().coerceIn(-1f, 1f)
        }
        DecodedMonoAudio(mono, sampleRate)
      }
    }.getOrNull()
  }

  private fun decodeWithMediaCodec(file: File, maxSeconds: Float): DecodedMonoAudio {
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    try {
      extractor.setDataSource(file.absolutePath)
      var trackIdx = -1
      var trackFormat: MediaFormat? = null
      for (i in 0 until extractor.trackCount) {
        val fmt = extractor.getTrackFormat(i)
        val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
        if (mime.startsWith("audio/")) {
          trackIdx = i
          trackFormat = fmt
          break
        }
      }
      require(trackIdx >= 0 && trackFormat != null) { "Không tìm thấy luồng âm thanh hợp lệ." }

      extractor.selectTrack(trackIdx)
      val mime = trackFormat.getString(MediaFormat.KEY_MIME)!!
      var sampleRate = trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
      var channels = trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
      var pcmEncoding = if (trackFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
        trackFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
      } else {
        AudioFormat.ENCODING_PCM_16BIT
      }

      codec = MediaCodec.createDecoderByType(mime).apply {
        configure(trackFormat, null, null, 0)
        start()
      }

      val maxSamplesOut = if (maxSeconds > 0f) (sampleRate * maxSeconds).toInt() else Int.MAX_VALUE
      val floatList = ArrayList<Float>(min(sampleRate * 10, 1_000_000))
      val info = MediaCodec.BufferInfo()
      var inputDone = false
      var outputDone = false

      while (!outputDone && floatList.size < maxSamplesOut) {
        if (!inputDone) {
          val inIdx = codec.dequeueInputBuffer(CODEC_TIMEOUT_US)
          if (inIdx >= 0) {
            val buf = codec.getInputBuffer(inIdx)!!
            val read = extractor.readSampleData(buf, 0)
            if (read < 0) {
              codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
              inputDone = true
            } else {
              codec.queueInputBuffer(inIdx, 0, read, extractor.sampleTime, 0)
              extractor.advance()
            }
          }
        }

        val outIdx = codec.dequeueOutputBuffer(info, CODEC_TIMEOUT_US)
        when {
          outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
            val outFmt = codec.outputFormat
            if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
              sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            }
            if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
              channels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            }
            if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
              pcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
            }
          }
          outIdx >= 0 -> {
            val outBuf = codec.getOutputBuffer(outIdx)
            if (outBuf != null && info.size > 0) {
              outBuf.position(info.offset)
              outBuf.limit(info.offset + info.size)
              outBuf.order(ByteOrder.LITTLE_ENDIAN)
              appendPcmAsMono(outBuf, channels, pcmEncoding, floatList, maxSamplesOut)
            }
            codec.releaseOutputBuffer(outIdx, false)
            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
              outputDone = true
            }
          }
        }
      }

      require(floatList.isNotEmpty()) { "Không thể giải mã dữ liệu âm thanh." }
      val arr = FloatArray(floatList.size) { floatList[it] }
      return DecodedMonoAudio(arr, sampleRate)
    } finally {
      runCatching { codec?.stop() }
      runCatching { codec?.release() }
      runCatching { extractor.release() }
    }
  }

  private fun appendPcmAsMono(
    buf: ByteBuffer,
    channels: Int,
    pcmEncoding: Int,
    out: ArrayList<Float>,
    maxSamplesOut: Int,
  ) {
    val ch = channels.coerceAtLeast(1)
    when (pcmEncoding) {
      AudioFormat.ENCODING_PCM_FLOAT -> {
        val fb = buf.asFloatBuffer()
        val frames = fb.remaining() / ch
        for (i in 0 until frames) {
          if (out.size >= maxSamplesOut) break
          var sum = 0f
          for (c in 0 until ch) sum += fb.get()
          out.add((sum / ch).coerceIn(-1f, 1f))
        }
      }
      AudioFormat.ENCODING_PCM_8BIT -> {
        val frames = buf.remaining() / ch
        for (i in 0 until frames) {
          if (out.size >= maxSamplesOut) break
          var sum = 0f
          for (c in 0 until ch) sum += ((buf.get().toInt() and 0xFF) - 128) / 128f
          out.add((sum / ch).coerceIn(-1f, 1f))
        }
      }
      else -> {
        val sb = buf.asShortBuffer()
        val frames = sb.remaining() / ch
        for (i in 0 until frames) {
          if (out.size >= maxSamplesOut) break
          var sum = 0f
          for (c in 0 until ch) sum += sb.get().toFloat() / 32768f
          out.add((sum / ch).coerceIn(-1f, 1f))
        }
      }
    }
  }
}
