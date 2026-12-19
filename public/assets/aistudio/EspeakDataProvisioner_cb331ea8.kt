package com.nexo.tts.core.data

import android.content.Context
import java.io.BufferedInputStream
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream

object EspeakDataProvisioner {
  private const val ESPEAK_ARCHIVE_URL =
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/espeak-ng-data.tar.bz2"

  private val REQUIRED_FILES = listOf("phontab", "phonindex", "phondata", "intonations")
  private val lock = Any()
  private val json = Json { ignoreUnknownKeys = true }

  private val client = OkHttpClient.Builder()
    .connectTimeout(30, TimeUnit.SECONDS)
    .readTimeout(60, TimeUnit.SECONDS)
    .followRedirects(true)
    .build()

  fun isValid(dir: File?): Boolean {
    if (dir == null || !dir.isDirectory) return false
    return REQUIRED_FILES.all { name ->
      File(dir, name).let { it.isFile && it.length() > 0L }
    }
  }

  fun ensureInstalled(context: Context): File {
    val espeakDir = File(context.filesDir, "espeak-ng-data")
    if (isValid(espeakDir)) return espeakDir

    synchronized(lock) {
      if (isValid(espeakDir)) return espeakDir

      val archiveFile = File(context.cacheDir, "espeak-ng-data.tar.bz2.part")
      val stagingDir = File(context.filesDir, "espeak-ng-data.staging")
      try {
        stagingDir.deleteRecursively()
        stagingDir.mkdirs()

        val req = Request.Builder()
          .url(ESPEAK_ARCHIVE_URL)
          .header("User-Agent", "NexoTTS-Android-App")
          .build()

        client.newCall(req).execute().use { resp ->
          check(resp.isSuccessful) { "HTTP ${resp.code} downloading espeak-ng-data" }
          val contentType = resp.header("Content-Type").orEmpty()
          if (contentType.contains("text/html", ignoreCase = true)) {
            error("espeak-ng-data download returned HTML instead of archive.")
          }
          resp.body?.byteStream()?.use { input ->
            archiveFile.outputStream().use { output -> input.copyTo(output) }
          } ?: error("Empty response body for espeak-ng-data")
        }

        extractTarBz2(archiveFile, stagingDir)
        check(isValid(stagingDir)) {
          "espeak-ng-data extraction incomplete: missing required phoneme tables"
        }

        espeakDir.deleteRecursively()
        if (!stagingDir.renameTo(espeakDir)) {
          stagingDir.copyRecursively(espeakDir, overwrite = true)
          stagingDir.deleteRecursively()
        }
        check(isValid(espeakDir)) {
          "Failed to finalize espeak-ng-data directory"
        }
        File(espeakDir, ".ok").writeText("ok=${System.currentTimeMillis()}\n")
        return espeakDir
      } catch (t: Throwable) {
        stagingDir.deleteRecursively()
        if (!isValid(espeakDir)) {
          espeakDir.deleteRecursively()
        }
        throw t
      } finally {
        archiveFile.delete()
      }
    }
  }

  private fun extractTarBz2(archiveFile: File, targetDir: File) {
    val baseCanonical = targetDir.canonicalPath
    BufferedInputStream(archiveFile.inputStream(), 64 * 1024).use { bis ->
      BZip2CompressorInputStream(bis).use { bzIn ->
        TarArchiveInputStream(bzIn).use { tarIn ->
          var entry = tarIn.nextEntry
          while (entry != null) {
            val normalized = normalizeEntryPath(entry.name)
            if (normalized.isNotBlank()) {
              val dest = File(targetDir, normalized).canonicalFile
              if (dest.path != baseCanonical && !dest.path.startsWith(baseCanonical + File.separator)) {
                throw SecurityException("Bad tar entry path: ${entry.name}")
              }
              if (entry.isDirectory) {
                dest.mkdirs()
              } else if (!entry.isSymbolicLink) {
                dest.parentFile?.mkdirs()
                dest.outputStream().use { out -> tarIn.copyTo(out) }
              }
            }
            entry = tarIn.nextEntry
          }
        }
      }
    }
  }

  private fun normalizeEntryPath(rawName: String): String {
    val parts = rawName.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
    val espeakIdx = parts.indexOf("espeak-ng-data")
    val effective = if (espeakIdx >= 0) {
      parts.subList(espeakIdx + 1, parts.size)
    } else {
      parts
    }
    return effective.joinToString("/")
  }

  /**
   * Resolves a valid sherpa-onnx `tokens.txt` file inside [modelDir].
   * If `tokens.txt` is missing and a Piper `.onnx.json` config exists, generates `tokens.txt`
   * from its `phoneme_id_map` field rather than passing raw JSON to sherpa-onnx.
   */
  fun resolveOrGenerateTokensFile(modelDir: File): File? {
    val tokensFile = File(modelDir, "tokens.txt")
    if (isValidTokensTxt(tokensFile)) {
      return tokensFile
    }

    val jsonConfig = modelDir.listFiles()?.firstOrNull {
      it.isFile && it.name.endsWith(".onnx.json") && it.length() > 0L
    } ?: return null

    return runCatching {
      val root = json.parseToJsonElement(jsonConfig.readText(Charsets.UTF_8)).jsonObject
      val idMap = root["phoneme_id_map"]?.jsonObject ?: return@runCatching null
      if (idMap.isEmpty()) return@runCatching null

      val sb = StringBuilder()
      for ((symbol, idArray) in idMap) {
        if (symbol.contains('\n') || symbol.contains('\r')) continue
        val id = idArray.jsonArray.firstOrNull()?.jsonPrimitive?.intOrNull ?: continue
        sb.append(symbol).append(' ').append(id).append('\n')
      }
      if (sb.isEmpty()) return@runCatching null

      val tmp = File(modelDir, "tokens.txt.tmp")
      tmp.writeText(sb.toString(), Charsets.UTF_8)
      if (!tmp.renameTo(tokensFile)) {
        tmp.copyTo(tokensFile, overwrite = true)
        tmp.delete()
      }
      tokensFile.takeIf { isValidTokensTxt(it) }
    }.getOrNull()
  }

  private fun isValidTokensTxt(file: File): Boolean {
    if (!file.isFile || file.length() <= 0L) return false
    val firstChar = runCatching {
      file.bufferedReader(Charsets.UTF_8).use { reader ->
        var ch = reader.read()
        while (ch != -1 && ch.toChar().isWhitespace()) {
          ch = reader.read()
        }
        if (ch == -1) null else ch.toChar()
      }
    }.getOrNull() ?: return false
    return firstChar != '{' && firstChar != '<'
  }
}
