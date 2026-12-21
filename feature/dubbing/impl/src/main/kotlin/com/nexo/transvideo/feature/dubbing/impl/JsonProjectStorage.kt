package com.nexo.transvideo.feature.dubbing.impl

import com.nexo.transvideo.core.model.DubbingProject
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class JsonProjectStorage(
    private val projectsRootDir: File,
) {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val projectLocks = ConcurrentHashMap<String, Any>()

    private fun lockFor(projectId: String): Any =
        synchronized(projectLocks) {
            projectLocks.getOrPut(projectId) { Any() }
        }

    fun projectDir(projectId: String): File =
        File(projectsRootDir, projectId).apply { mkdirs() }

    fun saveProject(project: DubbingProject) {
        synchronized(lockFor(project.id)) {
            val dir = projectDir(project.id)
            val target = File(dir, "project.json")
            writeAtomic(target, json.encodeToString(DubbingProject.serializer(), project))
        }
    }

    fun loadAllProjects(): List<DubbingProject> {
        if (!projectsRootDir.exists()) return emptyList()
        return projectsRootDir.listFiles()
            ?.filter { it.isDirectory }
            ?.mapNotNull { dir ->
                synchronized(lockFor(dir.name)) {
                    val f = File(dir, "project.json")
                    if (!f.exists()) null
                    else runCatching {
                        val raw = json.decodeFromString(DubbingProject.serializer(), f.readText(Charsets.UTF_8))
                        ProjectSchemaMigrator.migrateToLatest(raw)
                    }.getOrNull()
                }
            }
            ?.sortedByDescending { it.updatedAtEpochMs }
            ?: emptyList()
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

    private fun writeAtomic(target: File, content: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.${UUID.randomUUID()}.tmp")
        try {
            tmp.writeText(content, Charsets.UTF_8)
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
            }
        } finally {
            runCatching { if (tmp.exists()) tmp.delete() }
        }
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
