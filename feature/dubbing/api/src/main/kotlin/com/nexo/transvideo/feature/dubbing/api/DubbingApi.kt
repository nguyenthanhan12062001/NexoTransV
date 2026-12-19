package com.nexo.transvideo.feature.dubbing.api

import com.nexo.transvideo.core.model.ClonedNanoVoiceInfo
import com.nexo.transvideo.core.model.DubbingAudioConfig
import com.nexo.transvideo.core.model.DubbingGlossaryEntry
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.PronunciationDictEntry
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.SpeakerVoiceProfile
import com.nexo.transvideo.core.model.SubtitleLane
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

@Serializable
data object DubbingHomeRoute

@Serializable
data class DubbingStudioRoute(val projectId: String)

@Serializable
data class WorkflowSetupRoute(val projectId: String? = null)

interface DubbingRepository {
    val projects: StateFlow<List<DubbingProject>>
    val pronunciationDict: StateFlow<List<PronunciationDictEntry>>
        get() = MutableStateFlow(emptyList())
    val nanoClonedVoices: StateFlow<List<ClonedNanoVoiceInfo>>
        get() = MutableStateFlow(emptyList())

    fun observeProject(projectId: String): Flow<DubbingProject?>
    fun observeProgress(projectId: String): Flow<PipelineProgress?>
    fun observeWaveform(projectId: String): Flow<List<Float>>

    suspend fun refreshProjects()
    suspend fun refreshNanoClonedVoices() = Unit

    suspend fun enrollNanoClonedVoice(
        audioFilePath: String,
        name: String,
        gender: String = "Đa dạng",
    ): Result<ClonedNanoVoiceInfo> = Result.failure(UnsupportedOperationException("Not implemented"))

    suspend fun renameNanoClonedVoice(
        voiceId: String,
        newName: String,
    ): Result<Unit> = Result.failure(UnsupportedOperationException("Not implemented"))

    suspend fun deleteNanoClonedVoice(
        voiceId: String,
    ): Result<Unit> = Result.failure(UnsupportedOperationException("Not implemented"))

    suspend fun createProjectFromVideo(
        videoUriString: String,
        title: String,
        sourceLanguage: SourceLanguage = SourceLanguage.CHINESE,
    ): Result<DubbingProject>

    suspend fun runPhase1AnalyzeAndTranslate(projectId: String): Result<DubbingProject>

    suspend fun updateSegment(
        projectId: String,
        segmentId: String,
        translatedText: String,
        isMuted: Boolean,
    ): Result<DubbingProject>

    suspend fun updateSegmentSpeed(
        projectId: String,
        segmentId: String,
        speed: Float?,
    ): Result<DubbingProject> = Result.failure(UnsupportedOperationException("Not implemented"))

    suspend fun thumbnailAt(
        projectId: String,
        timeMs: Long,
        targetHeightPx: Int = 160,
    ): Result<String> = Result.failure(UnsupportedOperationException("Not implemented"))

    suspend fun updateSegmentSpeaker(
        projectId: String,
        segmentId: String,
        speakerLabel: String,
    ): Result<DubbingProject> = Result.failure(UnsupportedOperationException("Not implemented"))

    suspend fun updateSpeakerVoiceProfile(
        projectId: String,
        profile: SpeakerVoiceProfile,
    ): Result<DubbingProject> = Result.failure(UnsupportedOperationException("Not implemented"))

    suspend fun updateGlossary(
        projectId: String,
        glossary: List<DubbingGlossaryEntry>,
    ): Result<DubbingProject> = Result.failure(UnsupportedOperationException("Not implemented"))

    suspend fun updatePronunciationDict(
        entries: List<PronunciationDictEntry>,
    ): Result<List<PronunciationDictEntry>> = Result.failure(UnsupportedOperationException("Not implemented"))

    suspend fun mergeWithNextSegment(projectId: String, segmentId: String): Result<DubbingProject>

    suspend fun previewSegmentTts(projectId: String, segmentId: String): Result<String>

    suspend fun previewVoiceTts(
        projectId: String,
        packId: String?,
        engineKind: com.nexo.transvideo.core.model.TtsEngineKind,
        speakerId: Int,
        voiceKey: String,
        sampleText: String,
        audioConfig: DubbingAudioConfig,
    ): Result<String> = Result.failure(UnsupportedOperationException("Not implemented"))

    suspend fun previewPronunciationTts(
        projectId: String,
        sourceText: String,
        replacementText: String,
        audioConfig: DubbingAudioConfig,
    ): Result<String> = Result.failure(UnsupportedOperationException("Not implemented"))

    suspend fun updateAudioConfig(
        projectId: String,
        config: DubbingAudioConfig,
    ): Result<DubbingProject>

    suspend fun runPhase2DubAndRemux(projectId: String): Result<DubbingProject>

    suspend fun exportToGallery(projectId: String): Result<String>

    suspend fun exportSrtToDevice(
        projectId: String,
        bilingual: Boolean? = null,
    ): Result<String> = Result.failure(UnsupportedOperationException("Not implemented"))

    suspend fun exportSourceSrtToDevice(
        projectId: String,
    ): Result<String> = Result.failure(UnsupportedOperationException("Not implemented"))

    suspend fun importSubtitlesFromSrt(
        projectId: String,
        srtContent: String,
    ): Result<DubbingProject> = Result.failure(UnsupportedOperationException("Not implemented"))

    suspend fun clearSubtitleLane(
        projectId: String,
        lane: SubtitleLane,
    ): Result<DubbingProject> = Result.failure(UnsupportedOperationException("Not implemented"))

    suspend fun commitPrimarySubtitleLane(
        projectId: String,
    ): Result<DubbingProject> = Result.failure(UnsupportedOperationException("Not implemented"))

    suspend fun retranslateSegments(
        projectId: String,
        segmentIds: Set<String>,
        providerOverride: com.nexo.transvideo.core.model.TranslationProvider? = null,
        customInstruction: String? = null,
    ): Result<DubbingProject> = Result.failure(UnsupportedOperationException("Not implemented"))

    suspend fun deleteProject(projectId: String): Result<Unit>

    fun cancelActivePipeline(projectId: String)
}

interface PipelineLifecycleNotifier {
    fun onPipelineStarted(projectId: String, title: String, stageLabel: String)
    fun onPipelineProgress(projectId: String, title: String, progress: PipelineProgress)
    fun onPipelineSucceeded(projectId: String, title: String, summary: String)
    fun onPipelineFailed(projectId: String, title: String, errorMessage: String)
    fun onPipelineCancelled(projectId: String, title: String)
}

object NoOpPipelineLifecycleNotifier : PipelineLifecycleNotifier {
    override fun onPipelineStarted(projectId: String, title: String, stageLabel: String) = Unit
    override fun onPipelineProgress(projectId: String, title: String, progress: PipelineProgress) = Unit
    override fun onPipelineSucceeded(projectId: String, title: String, summary: String) = Unit
    override fun onPipelineFailed(projectId: String, title: String, errorMessage: String) = Unit
    override fun onPipelineCancelled(projectId: String, title: String) = Unit
}
