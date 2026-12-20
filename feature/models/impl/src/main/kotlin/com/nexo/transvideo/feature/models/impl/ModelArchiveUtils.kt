package com.nexo.transvideo.feature.models.impl

import com.nexo.transvideo.core.model.ModelCategory
import com.nexo.transvideo.core.model.ModelPack
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream

internal object ModelArchiveUtils {
    private val REQUIRED_ESPEAK_FILES = listOf("phontab", "phonindex", "phondata", "intonations")

    fun isBinaryModelExtension(name: String): Boolean {
        val lower = name.lowercase()
        return lower.endsWith(".onnx") ||
            lower.endsWith(".gguf") ||
            lower.endsWith(".data") ||
            lower.endsWith(".npz")
    }

    fun isValidEspeakDir(dir: File?): Boolean {
        if (dir == null || !dir.isDirectory) return false
        return REQUIRED_ESPEAK_FILES.all { name ->
            File(dir, name).let {
                it.isFile && it.length() > 0L && !ModelFileDownloader.looksLikeHtmlOrJson(it)
            }
        }
    }

    fun isPackInstalled(pack: ModelPack, dir: File): Boolean {
        if (!dir.isDirectory) return false
        if (pack.requiresLocalImport && pack.id == ModelCatalogDefaults.PACK_TTS_VIENEU_TURBO) {
            return ModelPathResolver.resolveVieNeuGgufFile(dir) != null &&
                ModelPathResolver.resolveVieNeuCodecFile(dir) != null
        }
        return pack.files.all { spec ->
            if (spec.optional) return@all true
            val marker = spec.extractedMarkerPath
            if (marker != null) {
                val required = spec.extractedRequiredPaths.ifEmpty { listOf(marker) }
                required.all { rel ->
                    val reqFile = File(dir, rel)
                    reqFile.isFile && reqFile.length() > 0L && !ModelFileDownloader.looksLikeHtmlOrJson(reqFile)
                }
            } else {
                val f = File(dir, spec.relativePath)
                if (spec.fileName.equals("tokens.txt", ignoreCase = true) &&
                    pack.category == ModelCategory.TTS &&
                    (!f.exists() || f.length() < spec.expectedMinBytes || ModelFileDownloader.looksLikeHtmlOrJson(f))
                ) {
                    val generated = ModelPathResolver.resolveOrGenerateTokensFile(dir)
                    return@all generated != null &&
                        generated.length() >= 1L &&
                        !ModelFileDownloader.looksLikeHtmlOrJson(generated)
                }
                if (!f.exists() || f.length() < spec.expectedMinBytes) {
                    false
                } else if (isBinaryModelExtension(spec.relativePath) &&
                    f.length() < ModelFileDownloader.MIN_BINARY_MODEL_BYTES
                ) {
                    f.delete()
                    false
                } else if (spec.expectedExactBytes != null && f.length() != spec.expectedExactBytes) {
                    f.delete()
                    false
                } else if (!spec.fileName.endsWith(".json", ignoreCase = true) &&
                    ModelFileDownloader.looksLikeHtmlOrJson(f)
                ) {
                    f.delete()
                    false
                } else {
                    true
                }
            }
        }
    }

    fun normalizeEspeakEntryPath(rawName: String): String {
        val parts = rawName.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.any { it == ".." }) {
            throw SecurityException("Đường dẫn lưu trữ không an toàn: $rawName")
        }
        val espeakIdx = parts.indexOf("espeak-ng-data")
        val effective = if (espeakIdx >= 0) {
            parts.subList(espeakIdx + 1, parts.size)
        } else {
            parts
        }
        return effective.joinToString("/")
    }

    fun extractEspeakTarBz2Atomic(
        archiveFile: File,
        packDir: File,
        requiredRelativePaths: List<String> = ModelCatalogDefaults.ESPEAK_REQUIRED_PATHS,
    ) {
        val espeakDir = File(packDir, "espeak-ng-data")
        val stagingDir = File(packDir, "espeak-ng-data.staging")
        try {
            stagingDir.deleteRecursively()
            stagingDir.mkdirs()
            val baseCanonical = stagingDir.canonicalPath
            val basePrefix = baseCanonical + File.separator
            archiveFile.inputStream().use { fis ->
                BufferedInputStream(fis, 64 * 1024).use { bis ->
                    BZip2CompressorInputStream(bis, true).use { bzis ->
                        TarArchiveInputStream(bzis).use { tis ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                @Suppress("DEPRECATION")
                                val entry = tis.nextTarEntry ?: break
                                if (entry.isSymbolicLink || entry.isLink) continue
                                val normalized = normalizeEspeakEntryPath(entry.name)
                                if (normalized.isBlank()) continue
                                val dest = File(stagingDir, normalized).canonicalFile
                                if (dest.path != baseCanonical && !dest.path.startsWith(basePrefix)) {
                                    throw SecurityException("Phát hiện đường dẫn thoát thư mục (Zip-Slip): ${entry.name}")
                                }
                                if (entry.isDirectory) {
                                    dest.mkdirs()
                                } else {
                                    dest.parentFile?.mkdirs()
                                    FileOutputStream(dest).use { out ->
                                        while (true) {
                                            val read = tis.read(buf)
                                            if (read == -1) break
                                            out.write(buf, 0, read)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            val requiredNames = requiredRelativePaths.map { it.substringAfter("espeak-ng-data/") }
            val missing = requiredNames.filter { name ->
                val f = File(stagingDir, name)
                !f.isFile || f.length() <= 0L
            }
            if (missing.isNotEmpty()) {
                throw IllegalStateException(
                    "Giải nén espeak-ng-data chưa đầy đủ, thiếu: ${missing.joinToString(", ")}"
                )
            }
            espeakDir.deleteRecursively()
            if (!stagingDir.renameTo(espeakDir)) {
                stagingDir.copyRecursively(espeakDir, overwrite = true)
                stagingDir.deleteRecursively()
            }
        } catch (t: Throwable) {
            stagingDir.deleteRecursively()
            if (!isValidEspeakDir(espeakDir)) {
                espeakDir.deleteRecursively()
            }
            throw t
        }
    }

    /**
     * Safely extracts a .tar.bz2 archive into [destDir] with Zip-Slip path-traversal protection.
     * Symlinks, hard links, and entries escaping [destDir] are rejected immediately.
     */
    fun extractTarBz2Archive(archiveFile: File, destDir: File) {
        destDir.mkdirs()
        val destCanonical = destDir.canonicalFile.path + File.separator
        archiveFile.inputStream().use { fis ->
            BufferedInputStream(fis).use { bis ->
                BZip2CompressorInputStream(bis, true).use { bzis ->
                    TarArchiveInputStream(bzis).use { tis ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            @Suppress("DEPRECATION")
                            val entry = tis.nextTarEntry ?: break
                            if (entry.isSymbolicLink || entry.isLink) {
                                continue
                            }
                            val entryName = entry.name.trimStart('/')
                            if (entryName.isEmpty() || entryName.contains("..")) {
                                throw SecurityException("Đường dẫn lưu trữ không an toàn: ${entry.name}")
                            }
                            val outFile = File(destDir, entryName).canonicalFile
                            if (!outFile.path.startsWith(destCanonical) && outFile.path != destDir.canonicalPath) {
                                throw SecurityException("Phát hiện đường dẫn thoát thư mục (Zip-Slip): ${entry.name}")
                            }
                            if (entry.isDirectory) {
                                outFile.mkdirs()
                            } else {
                                outFile.parentFile?.mkdirs()
                                FileOutputStream(outFile).use { fos ->
                                    while (true) {
                                        val read = tis.read(buf)
                                        if (read == -1) break
                                        fos.write(buf, 0, read)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
