package com.nexo.transvideo.feature.dubbing.impl

import com.nexo.transvideo.core.model.DubbingProject
import kotlinx.serialization.json.Json
import java.io.File

class JsonProjectStorage(
    private val projectsRootDir: File,
) {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun projectDir(projectId: String): File =
        File(projectsRootDir, projectId).apply { mkdirs() }

    fun saveProject(project: DubbingProject) {
        val dir = projectDir(project.id)
        val target = File(dir, "project.json")
        val tmp = File(dir, "project.json.tmp")
        tmp.writeText(json.encodeToString(DubbingProject.serializer(), project), Charsets.UTF_8)
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    fun loadAllProjects(): List<DubbingProject> {
        if (!projectsRootDir.exists()) return emptyList()
        return projectsRootDir.listFiles()
            ?.filter { it.isDirectory }
            ?.mapNotNull { dir ->
                val f = File(dir, "project.json")
                if (!f.exists()) null
                else runCatching {
                    json.decodeFromString(DubbingProject.serializer(), f.readText(Charsets.UTF_8))
                }.getOrNull()
            }
            ?.sortedByDescending { it.updatedAtEpochMs }
            ?: emptyList()
    }

    fun saveWaveform(projectId: String, peaks: List<Float>) {
        val dir = projectDir(projectId)
        val target = File(dir, "waveform.json")
        target.writeText(peaks.joinToString(separator = ","), Charsets.UTF_8)
    }

    fun loadWaveform(projectId: String): List<Float> {
        val f = File(projectDir(projectId), "waveform.json")
        if (!f.exists()) return emptyList()
        return f.readText(Charsets.UTF_8)
            .split(',')
            .mapNotNull { it.trim().toFloatOrNull() }
    }

    fun deleteProject(projectId: String) {
        File(projectsRootDir, projectId).deleteRecursively()
    }
}
