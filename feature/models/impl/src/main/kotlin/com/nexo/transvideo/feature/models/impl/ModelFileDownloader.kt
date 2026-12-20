package com.nexo.transvideo.feature.models.impl

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.nexo.transvideo.core.model.ModelFileSpec
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

internal object ModelFileDownloader {
    const val USER_AGENT = "NexoTransV-Android-App"
    const val MIN_BINARY_MODEL_BYTES = 4096L

    private val HTML_PREFIXES = listOf(
        "<!doctype", "<!--", "<?xml", "<html", "<head", "<body", "<title",
        "<meta", "<script", "<style", "<link", "<div", "<pre", "<center",
        "<error", "<h1", "<h2", "<h3", "<p>", "<p ",
    )

    fun downloadFileFromUrl(
        client: OkHttpClient,
        spec: ModelFileSpec,
        url: String,
        partFile: File,
        allowResume: Boolean,
        fileIndex: Int,
        totalFiles: Int,
        onCallCreated: (Call) -> Unit,
        onProgress: (Float) -> Unit,
    ) {
        val existingBytes = if (allowResume && partFile.exists() && partFile.length() > 0L) partFile.length() else 0L
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
        if (existingBytes > 0L) {
            reqBuilder.header("Range", "bytes=$existingBytes-")
        }
        val call = client.newCall(reqBuilder.build())
        onCallCreated(call)

        var expectedTotalBytes: Long? = null
        var downloadedThisRequest = 0L
        var serverContentLength = -1L

        call.execute().use { response ->
            if (response.code == 416 && existingBytes > 0L) {
                expectedTotalBytes = parseTotalFromContentRange(response.header("Content-Range")) ?: existingBytes
            } else if (!response.isSuccessful) {
                throw IllegalStateException("Lỗi tải ${spec.fileName}: HTTP ${response.code}")
            } else {
                val contentType = response.header("Content-Type")?.lowercase().orEmpty()
                if (!spec.fileName.endsWith(".json", ignoreCase = true) &&
                    (contentType.contains("text/html") || contentType.contains("application/xhtml"))
                ) {
                    partFile.delete()
                    throw IllegalStateException("Lỗi tải ${spec.fileName}: máy chủ trả về trang HTML thay vì file model.")
                }
                val isResumed = response.code == 206 && existingBytes > 0L
                val startOffset = if (isResumed) existingBytes else 0L
                if (!isResumed && partFile.exists()) {
                    partFile.delete()
                }

                val body = response.body ?: throw IllegalStateException("Empty response body")
                serverContentLength = body.contentLength()
                val totalFromRange = if (isResumed) {
                    parseTotalFromContentRange(response.header("Content-Range"))
                } else {
                    null
                }
                expectedTotalBytes = totalFromRange ?: if (serverContentLength > 0L) {
                    startOffset + serverContentLength
                } else {
                    null
                }

                body.byteStream().use { input ->
                    FileOutputStream(partFile, isResumed).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var bytesCopied = startOffset
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            bytesCopied += read
                            downloadedThisRequest += read
                            val denom = expectedTotalBytes ?: -1L
                            val fileFrac = if (denom > 0L) {
                                (bytesCopied.toFloat() / denom.toFloat()).coerceIn(0f, 1f)
                            } else {
                                0.5f
                            }
                            val overall = ((fileIndex + fileFrac) / totalFiles.toFloat()).coerceIn(0f, 0.99f)
                            onProgress(overall)
                        }
                        output.fd.sync()
                    }
                }

                if (serverContentLength > 0L && downloadedThisRequest != serverContentLength) {
                    partFile.delete()
                    throw IllegalStateException(
                        "File ${spec.fileName} tải thiếu dữ liệu ($downloadedThisRequest/$serverContentLength bytes)."
                    )
                }
            }
        }

        validateDownloadedFile(spec, partFile, expectedTotalBytes)
    }

    private fun validateDownloadedFile(
        spec: ModelFileSpec,
        partFile: File,
        expectedTotalBytes: Long?,
    ) {
        val actualLen = partFile.length()
        if (ModelArchiveUtils.isBinaryModelExtension(spec.relativePath) && actualLen < MIN_BINARY_MODEL_BYTES) {
            partFile.delete()
            throw IllegalStateException(
                "File ${spec.fileName} quá nhỏ ($actualLen bytes, có thể là LFS pointer chưa giải quyết)."
            )
        }
        if (actualLen < spec.expectedMinBytes) {
            partFile.delete()
            throw IllegalStateException("File ${spec.fileName} tải về chưa đầy đủ ($actualLen bytes).")
        }
        if (expectedTotalBytes != null && expectedTotalBytes > 0L && actualLen != expectedTotalBytes) {
            partFile.delete()
            throw IllegalStateException(
                "File ${spec.fileName} sai kích thước ($actualLen/$expectedTotalBytes bytes)."
            )
        }
        if (spec.expectedExactBytes != null && actualLen != spec.expectedExactBytes) {
            partFile.delete()
            throw IllegalStateException(
                "File ${spec.fileName} sai kích thước mong đợi ($actualLen/${spec.expectedExactBytes} bytes)."
            )
        }
        if (!spec.fileName.endsWith(".json", ignoreCase = true) && looksLikeHtmlOrJson(partFile)) {
            partFile.delete()
            throw IllegalStateException("File ${spec.fileName} tải về không hợp lệ (HTML/JSON).")
        }
        val expectedHash = spec.sha256?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (expectedHash != null) {
            val actualHash = computeSha256Hex(partFile)
            if (actualHash != expectedHash) {
                partFile.delete()
                throw IllegalStateException(
                    "File ${spec.fileName} sai mã kiểm tra SHA-256 (tải bị hỏng)."
                )
            }
        }
    }

    fun queryDisplayName(context: Context, uri: Uri): String? {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return cursor.getString(idx)
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    fun sanitizeFileName(rawName: String): String =
        rawName.substringAfterLast('/')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trimStart('.')
            .ifBlank { "imported_model.bin" }

    fun looksLikeHtmlOrJson(file: File): Boolean {
        val raw = runCatching {
            file.inputStream().use { stream ->
                val buf = ByteArray(512)
                val read = stream.read(buf)
                if (read <= 0) return false
                buf.copyOf(read)
            }
        }.getOrNull() ?: return false

        var start = 0
        if (raw.size >= 3 &&
            raw[0] == 0xEF.toByte() &&
            raw[1] == 0xBB.toByte() &&
            raw[2] == 0xBF.toByte()
        ) {
            start = 3
        }
        while (start < raw.size && raw[start].toInt().toChar().isWhitespace()) {
            start++
        }
        if (start >= raw.size) return false

        val trimmed = String(raw, start, raw.size - start, Charsets.UTF_8).lowercase()
        if (HTML_PREFIXES.any { trimmed.startsWith(it) }) {
            return true
        }

        val first = trimmed[0]
        if (first == '{' || first == '[') {
            var j = 1
            while (j < trimmed.length && trimmed[j].isWhitespace()) {
                j++
            }
            if (j < trimmed.length) {
                val next = trimmed[j]
                if (first == '{' && (next == '"' || next == '}')) return true
                if (first == '[' && (next == '"' || next == '{' || next == '[' || next == ']')) return true
            }
        }
        return false
    }

    fun parseTotalFromContentRange(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        val slash = header.lastIndexOf('/')
        if (slash < 0 || slash + 1 >= header.length) return null
        val totalStr = header.substring(slash + 1).trim()
        if (totalStr == "*") return null
        return totalStr.toLongOrNull()
    }

    fun computeSha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read == -1) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
