package com.nexo.transvideo.feature.dubbing.impl

import com.nexo.transvideo.core.model.DubbingProject
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class CorruptProjectRecord(
    val projectId: String,
    val directory: File,
    val reason: String,
    val hasBackup: Boolean,
)

class JsonProjectStorage(
    private val projectsRootDir: File,
) {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val projectLocks = ConcurrentHashMap<String, Any>()

    @Volatile
    var lastCorruptProjects: List<CorruptProjectRecord> = emptyList()
        private set

    private fun lockFor(projectId: String): Any =
        synchronized(projectLocks) {
            projectLocks.getOrPut(projectId) { Any() }
        }

    fun projectDir(projectId: String): File =
        File(projectsRootDir, projectId).apply { mkdirs() }

    fun saveProject(project: DubbingProject) {
        synchronized(lockFor(project.id)) {
            val dir = projectDir(project.id)
            val target = File(dir, PROJECT_FILE_NAME)
            val encoded = json.encodeToString(DubbingProject.serializer(), project)
            writeAtomic(target, encoded, keepValidBackup = true)
        }
    }

    fun loadAllProjects(): List<DubbingProject> {
        if (!projectsRootDir.exists()) {
            lastCorruptProjects = emptyList()
            return emptyList()
        }
        val corrupt = ArrayList<CorruptProjectRecord>()
        val loaded = projectsRootDir.listFiles()
            ?.filter { it.isDirectory }
            ?.mapNotNull { dir ->
                synchronized(lockFor(dir.name)) {
                    val primary = File(dir, PROJECT_FILE_NAME)
                    val backup = File(dir, BACKUP_FILE_NAME)
                    if (!primary.exists() && !backup.exists()) return@synchronized null

                    val primaryAttempt = if (primary.exists()) {
                        runCatching { decodeAndMigrate(primary) }
                    } else {
                        null
                    }
                    if (primaryAttempt != null && primaryAttempt.isSuccess) {
                        return@synchronized primaryAttempt.getOrThrow()
                    }

                    // Primary JSON is missing or corrupted — try restoring from last known-good backup.
                    if (backup.exists()) {
                        val backupAttempt = runCatching { decodeAndMigrate(backup) }
                        if (backupAttempt.isSuccess) {
                            val recovered = backupAttempt.getOrThrow()
                            runCatching {
                                writeAtomic(
                                    primary,
                                    json.encodeToString(DubbingProject.serializer(), recovered),
                                    keepValidBackup = false,
                                )
                            }
                            return@synchronized recovered
                        }
                    }

                    val reason = primaryAttempt?.exceptionOrNull()?.message
                        ?: if (!primary.exists()) "Thiếu project.json" else "Không đọc được project.json"
                    corrupt += CorruptProjectRecord(
                        projectId = dir.name,
                        directory = dir,
                        reason = reason,
                        hasBackup = backup.exists(),
                    )
                    null
                }
            }
            ?.sortedByDescending { it.updatedAtEpochMs }
            ?: emptyList()
        lastCorruptProjects = corrupt
        return loaded
    }

    fun restoreProjectFromBackup(projectId: String): Result<DubbingProject> =
        synchronized(lockFor(projectId)) {
            val dir = File(projectsRootDir, projectId)
            val backup = File(dir, BACKUP_FILE_NAME)
            val primary = File(dir, PROJECT_FILE_NAME)
            if (!backup.exists()) {
                return@synchronized Result.failure(IllegalStateException("Không có bản sao lưu project.json.bak"))
            }
            runCatching {
                val recovered = decodeAndMigrate(backup)
                writeAtomic(
                    primary,
                    json.encodeToString(DubbingProject.serializer(), recovered),
                    keepValidBackup = false,
                )
                lastCorruptProjects = lastCorruptProjects.filterNot { it.projectId == projectId }
                recovered
            }
        }

    fun saveWaveform(projectId: String, peaks: List<Float>) {
        synchronized(lockFor(projectId)) {
            val dir = projectDir(projectId)
            val target = File(dir, "waveform.json")
            writeAtomic(target, peaks.joinToString(separator = ","))
        }
    }

    fun loadWaveform(projectId: String): List<Float> {
        synchronized(lockFor(projectId)) {
            val f = File(projectDir(projectId), "waveform.json")
            if (!f.exists()) return emptyList()
            return f.readText(Charsets.UTF_8)
                .split(',')
                .mapNotNull { it.trim().toFloatOrNull() }
        }
    }

    fun deleteProject(projectId: String) {
        synchronized(lockFor(projectId)) {
            File(projectsRootDir, projectId).deleteRecursively()
            lastCorruptProjects = lastCorruptProjects.filterNot { it.projectId == projectId }
        }
        synchronized(projectLocks) {
            projectLocks.remove(projectId)
        }
    }

    fun saveAsrCheckpoint(projectId: String, checkpoint: AsrCheckpointData) {
        synchronized(lockFor(projectId)) {
            writeAtomic(
                File(projectDir(projectId), "checkpoint_asr.json"),
                json.encodeToString(AsrCheckpointData.serializer(), checkpoint),
            )
        }
    }

    fun loadAsrCheckpoint(projectId: String): AsrCheckpointData? {
        synchronized(lockFor(projectId)) {
            val f = File(projectDir(projectId), "checkpoint_asr.json")
            if (!f.exists()) return null
            return runCatching {
                json.decodeFromString(AsrCheckpointData.serializer(), f.readText(Charsets.UTF_8))
            }.getOrNull()
        }
    }

    fun saveTranslationCheckpoint(projectId: String, checkpoint: TranslationCheckpointData) {
        synchronized(lockFor(projectId)) {
            writeAtomic(
                File(projectDir(projectId), "checkpoint_translations.json"),
                json.encodeToString(TranslationCheckpointData.serializer(), checkpoint),
            )
        }
    }

    fun loadTranslationCheckpoint(projectId: String): TranslationCheckpointData? {
        synchronized(lockFor(projectId)) {
            val f = File(projectDir(projectId), "checkpoint_translations.json")
            if (!f.exists()) return null
            return runCatching {
                json.decodeFromString(TranslationCheckpointData.serializer(), f.readText(Charsets.UTF_8))
            }.getOrNull()
        }
    }

    fun saveTranslationContentCache(projectId: String, cache: Map<String, String>) {
        if (cache.isEmpty()) return
        val capped = if (cache.size > 500) cache.entries.toList().takeLast(500).associate { it.toPair() } else cache
        synchronized(lockFor(projectId)) {
            writeAtomic(
                File(projectDir(projectId), "cache_translations.json"),
                json.encodeToString(TranslationContentCache.serializer(), TranslationContentCache(capped)),
            )
        }
    }

    fun loadTranslationContentCache(projectId: String): MutableMap<String, String> {
        synchronized(lockFor(projectId)) {
            val f = File(projectDir(projectId), "cache_translations.json")
            if (!f.exists()) return LinkedHashMap()
            return runCatching {
                json.decodeFromString(TranslationContentCache.serializer(), f.readText(Charsets.UTF_8))
                    .entries
                    .toMutableMap()
            }.getOrElse { LinkedHashMap() }
        }
    }

    fun clearPhase1Checkpoints(projectId: String) {
        synchronized(lockFor(projectId)) {
            val dir = File(projectsRootDir, projectId)
            File(dir, "checkpoint_asr.json").delete()
            File(dir, "checkpoint_translations.json").delete()
        }
    }

    private fun decodeAndMigrate(file: File): DubbingProject {
        val raw = json.decodeFromString(DubbingProject.serializer(), file.readText(Charsets.UTF_8))
        return ProjectSchemaMigrator.migrateToLatest(raw)
    }

    private fun writeAtomic(target: File, content: String, keepValidBackup: Boolean = false) {
        val parent = target.parentFile?.apply { mkdirs() }
        val bytes = content.toByteArray(Charsets.UTF_8)

        if (keepValidBackup && target.exists() && target.length() > 0L) {
            val existingValid = runCatching {
                json.decodeFromString(DubbingProject.serializer(), target.readText(Charsets.UTF_8))
            }.isSuccess
            if (existingValid) {
                val backup = File(parent, BACKUP_FILE_NAME)
                val backupTmp = File(parent, "$BACKUP_FILE_NAME.${UUID.randomUUID()}.tmp")
                try {
                    writeBytesSynced(backupTmp, target.readBytes())
                    replaceFileAtomically(backupTmp, backup)
                } finally {
                    runCatching { if (backupTmp.exists()) backupTmp.delete() }
                }
            }
        }

        val tmp = File(parent, "${target.name}.${UUID.randomUUID()}.tmp")
        try {
            writeBytesSynced(tmp, bytes)
            replaceFileAtomically(tmp, target)
        } finally {
            runCatching { if (tmp.exists()) tmp.delete() }
        }
    }

    private fun writeBytesSynced(file: File, bytes: ByteArray) {
        FileOutputStream(file).use { fos ->
            fos.write(bytes)
            fos.flush()
            runCatching { fos.fd.sync() }
        }
    }

    private fun replaceFileAtomically(tmp: File, target: File) {
        // On POSIX (Android/Linux) rename() atomically replaces an existing regular file
        // without unlinking target first, preventing data loss on crash mid-write.
        if (tmp.renameTo(target)) return
        // Cross-filesystem or non-POSIX fallback: never delete target first.
        tmp.copyTo(target, overwrite = true)
    }

    companion object {
        const val PROJECT_FILE_NAME = "project.json"
        const val BACKUP_FILE_NAME = "project.json.bak"
    }
}

@kotlinx.serialization.Serializable
data class AsrCheckpointSegment(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val tokens: List<String> = emptyList(),
    val timestampsSec: List<Float> = emptyList(),
)

@kotlinx.serialization.Serializable
data class AsrCheckpointData(
    val sourceUriString: String,
    val durationMs: Long,
    val sourceLanguageCode: String,
    val segments: List<AsrCheckpointSegment>,
    val schemaVersion: Int = 1,
    val pcmBytes: Long = 0L,
)

@kotlinx.serialization.Serializable
data class TranslationCheckpointData(
    val sourceUriString: String,
    val durationMs: Long,
    val sourceLanguageCode: String,
    val segmentCount: Int,
    val translatedByIndex: Map<Int, String>,
)

@kotlinx.serialization.Serializable
data class TranslationContentCache(
    val entries: Map<String, String> = emptyMap(),
)
