package com.nexo.transvideo.feature.dubbing.impl

import android.content.Context
import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.media.HardcodedSubtitleOcrGateway
import com.nexo.transvideo.core.media.MediaProcessor
import com.nexo.transvideo.core.media.edit.VideoEditGateway
import com.nexo.transvideo.core.model.AudioOverlayTrack
import com.nexo.transvideo.core.model.CanvasSpec
import com.nexo.transvideo.core.model.ClonedNanoVoiceInfo
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingAudioConfig
import com.nexo.transvideo.core.model.DubbingGlossaryEntry
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.MediaSource
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.PronunciationDictEntry
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.SpeakerVoiceProfile
import com.nexo.transvideo.core.model.SubtitleLane
import com.nexo.transvideo.core.model.TranslationProvider
import com.nexo.transvideo.core.model.TtsEngineKind
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.core.model.VideoExportConfig
import com.nexo.transvideo.core.speech.HardwareProbeGateway
import com.nexo.transvideo.core.speech.SpeakerDiarizationGateway
import com.nexo.transvideo.core.speech.TtsEngine
import com.nexo.transvideo.core.speech.VadAsrEngine
import com.nexo.transvideo.core.speech.VocalSeparatorGateway
import com.nexo.transvideo.core.translate.TranslationEngine
import com.nexo.transvideo.feature.dubbing.api.DubbingRepository
import com.nexo.transvideo.feature.dubbing.api.NoOpPipelineLifecycleNotifier
import com.nexo.transvideo.feature.dubbing.api.PipelineLifecycleNotifier
import com.nexo.transvideo.feature.dubbing.api.ProjectEditSnapshot
import com.nexo.transvideo.feature.dubbing.impl.repository.DubbingProjectManager
import com.nexo.transvideo.feature.dubbing.impl.repository.DubbingStateCoordinator
import com.nexo.transvideo.feature.dubbing.impl.repository.DubbingSubtitleExportManager
import com.nexo.transvideo.feature.dubbing.impl.repository.DubbingTtsPreviewManager
import com.nexo.transvideo.feature.dubbing.impl.repository.DubbingVoiceDictManager
import com.nexo.transvideo.feature.dubbing.impl.repository.Phase1AnalyzeTranslateRunner
import com.nexo.transvideo.feature.dubbing.impl.repository.Phase1ExtractTranscribeRunner
import com.nexo.transvideo.feature.dubbing.impl.repository.Phase2DubRemuxRunner
import com.nexo.transvideo.feature.dubbing.impl.repository.Phase2OverflowRewriter
import com.nexo.transvideo.feature.dubbing.impl.repository.PipelineJobPhase
import com.nexo.transvideo.feature.dubbing.impl.repository.SelectiveRetranslateRunner
import com.nexo.transvideo.feature.models.api.ModelCatalogRepository
import com.nexo.transvideo.feature.settings.api.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/**
 * Facade implementing [DubbingRepository] by delegating each business boundary
 * to focused internal collaborators under `repository/`.
 */
class DefaultDubbingRepository(
    context: Context,
    private val storage: JsonProjectStorage,
    mediaProcessor: MediaProcessor,
    vadAsrEngine: VadAsrEngine,
    translationEngine: TranslationEngine,
    ttsEngine: TtsEngine,
    hardwareProbe: HardwareProbeGateway,
    modelCatalog: ModelCatalogRepository,
    private val dispatchers: DispatcherProvider,
    pipelineNotifier: PipelineLifecycleNotifier = NoOpPipelineLifecycleNotifier,
    backgroundScope: CoroutineScope = CoroutineScope(SupervisorJob() + dispatchers.io),
    settingsRepository: SettingsRepository? = null,
    vocalSeparator: VocalSeparatorGateway? = null,
    diarizationGateway: SpeakerDiarizationGateway? = null,
    ocrGateway: HardcodedSubtitleOcrGateway? = null,
    videoEditGateway: VideoEditGateway? = null,
) : DubbingRepository {

    companion object {
        const val MAX_VIDEO_DURATION_MS = Long.MAX_VALUE
        const val ASR_CHECKPOINT_SCHEMA_VERSION = 2

        /**
         * Sanity-checks cached 16kHz mono PCM16 byte length against video duration.
         * Catches corrupted double-length float-as-short or truncated partial extractions.
         */
        internal fun isCachedAsrPcmPlausible(pcmBytes: Long, videoDurationMs: Long): Boolean {
            if (pcmBytes < 16_000L) return false // < 0.5s of 16kHz PCM16
            if (videoDurationMs < 3_000L) return true
            val expectedBytes = videoDurationMs * 32L // 16_000 samples/sec * 2 bytes / 1000 ms
            val minBytes = (expectedBytes * 65L) / 100L
            val maxBytes = (expectedBytes * 135L) / 100L
            return pcmBytes in minBytes..maxBytes
        }
    }

    private val state = DubbingStateCoordinator(
        storage = storage,
        mediaProcessor = mediaProcessor,
        vadAsrEngine = vadAsrEngine,
        translationEngine = translationEngine,
        ttsEngine = ttsEngine,
        dispatchers = dispatchers,
        pipelineNotifier = pipelineNotifier,
        backgroundScope = backgroundScope,
        videoEditGateway = videoEditGateway,
    )

    private val voiceDictManager = DubbingVoiceDictManager(
        context = context,
        ttsEngine = ttsEngine,
        hardwareProbe = hardwareProbe,
        modelCatalog = modelCatalog,
        dispatchers = dispatchers,
        state = state,
    )

    private val projectManager = DubbingProjectManager(
        storage = storage,
        mediaProcessor = mediaProcessor,
        dispatchers = dispatchers,
        settingsRepository = settingsRepository,
        state = state,
        videoEditGateway = videoEditGateway,
        context = context,
    )

    private val subtitleExportManager = DubbingSubtitleExportManager(
        storage = storage,
        mediaProcessor = mediaProcessor,
        dispatchers = dispatchers,
        state = state,
    )

    private val ttsPreviewManager = DubbingTtsPreviewManager(
        context = context,
        ttsEngine = ttsEngine,
        hardwareProbe = hardwareProbe,
        modelCatalog = modelCatalog,
        dispatchers = dispatchers,
        state = state,
        voiceDict = voiceDictManager,
    )

    private val phase1Runner = Phase1AnalyzeTranslateRunner(
        storage = storage,
        translationEngine = translationEngine,
        hardwareProbe = hardwareProbe,
        modelCatalog = modelCatalog,
        dispatchers = dispatchers,
        pipelineNotifier = pipelineNotifier,
        settingsRepository = settingsRepository,
        state = state,
        extractTranscribeRunner = Phase1ExtractTranscribeRunner(
            storage = storage,
            mediaProcessor = mediaProcessor,
            vadAsrEngine = vadAsrEngine,
            modelCatalog = modelCatalog,
            state = state,
            vocalSeparator = vocalSeparator,
            diarizationGateway = diarizationGateway,
            ocrGateway = ocrGateway,
            asrCheckpointSchemaVersion = ASR_CHECKPOINT_SCHEMA_VERSION,
            isCachedAsrPcmPlausible = Companion::isCachedAsrPcmPlausible,
        ),
    )

    private val phase2Runner = Phase2DubRemuxRunner(
        storage = storage,
        mediaProcessor = mediaProcessor,
        ttsEngine = ttsEngine,
        hardwareProbe = hardwareProbe,
        modelCatalog = modelCatalog,
        dispatchers = dispatchers,
        pipelineNotifier = pipelineNotifier,
        state = state,
        voiceDict = voiceDictManager,
        overflowRewriter = Phase2OverflowRewriter(
            translationEngine = translationEngine,
            modelCatalog = modelCatalog,
            settingsRepository = settingsRepository,
            state = state,
        ),
        videoEditGateway = videoEditGateway,
    )

    private val selectiveRetranslateRunner = SelectiveRetranslateRunner(
        translationEngine = translationEngine,
        hardwareProbe = hardwareProbe,
        modelCatalog = modelCatalog,
        dispatchers = dispatchers,
        settingsRepository = settingsRepository,
        state = state,
    )

    override val projects = state.projects
    override val pronunciationDict = voiceDictManager.pronunciationDict
    override val nanoClonedVoices = voiceDictManager.nanoClonedVoices

    override fun observeProject(projectId: String): Flow<DubbingProject?> =
        state.observeProject(projectId)

    override fun observeProgress(projectId: String): Flow<PipelineProgress?> =
        state.observeProgress(projectId)

    override fun observeWaveform(projectId: String): Flow<List<Float>> =
        state.observeWaveform(projectId)

    override suspend fun refreshProjects() = withContext(dispatchers.io) {
        state.loadProjectsFromStorage()
        voiceDictManager.loadFromDisk()
    }

    override suspend fun refreshNanoClonedVoices() =
        voiceDictManager.refreshNanoClonedVoices()

    override suspend fun enrollNanoClonedVoice(
        audioFilePath: String,
        name: String,
        gender: String,
    ): Result<ClonedNanoVoiceInfo> =
        voiceDictManager.enrollNanoClonedVoice(audioFilePath, name, gender)

    override suspend fun renameNanoClonedVoice(
        voiceId: String,
        newName: String,
    ): Result<Unit> =
        voiceDictManager.renameNanoClonedVoice(voiceId, newName)

    override suspend fun deleteNanoClonedVoice(
        voiceId: String,
    ): Result<Unit> =
        voiceDictManager.deleteNanoClonedVoice(voiceId)

    override suspend fun createProjectFromVideo(
        videoUriString: String,
        title: String,
        sourceLanguage: SourceLanguage,
    ): Result<DubbingProject> =
        projectManager.createProjectFromVideo(videoUriString, title, sourceLanguage)

    override suspend fun runPhase1AnalyzeAndTranslate(projectId: String): Result<DubbingProject> =
        state.launchOrAwaitPipeline(projectId, PipelineJobPhase.PHASE1) {
            phase1Runner.execute(projectId)
        }

    override suspend fun updateSegment(
        projectId: String,
        segmentId: String,
        translatedText: String,
        isMuted: Boolean,
    ): Result<DubbingProject> =
        projectManager.updateSegment(projectId, segmentId, translatedText, isMuted)

    override suspend fun updateSegmentSpeed(
        projectId: String,
        segmentId: String,
        speed: Float?,
    ): Result<DubbingProject> =
        projectManager.updateSegmentSpeed(projectId, segmentId, speed)

    override suspend fun thumbnailAt(
        projectId: String,
        timeMs: Long,
        targetHeightPx: Int,
    ): Result<String> =
        projectManager.thumbnailAt(projectId, timeMs, targetHeightPx)

    override suspend fun thumbnailAtSource(
        projectId: String,
        sourceId: String,
        timeMs: Long,
        targetHeightPx: Int,
    ): Result<String> =
        projectManager.thumbnailAtSource(projectId, sourceId, timeMs, targetHeightPx)

    override suspend fun updateSegmentSpeaker(
        projectId: String,
        segmentId: String,
        speakerLabel: String,
    ): Result<DubbingProject> =
        projectManager.updateSegmentSpeaker(projectId, segmentId, speakerLabel)

    override suspend fun updateSpeakerVoiceProfile(
        projectId: String,
        profile: SpeakerVoiceProfile,
    ): Result<DubbingProject> =
        projectManager.updateSpeakerVoiceProfile(projectId, profile)

    override suspend fun updateGlossary(
        projectId: String,
        glossary: List<DubbingGlossaryEntry>,
    ): Result<DubbingProject> =
        projectManager.updateGlossary(projectId, glossary)

    override suspend fun updatePronunciationDict(
        entries: List<PronunciationDictEntry>,
    ): Result<List<PronunciationDictEntry>> =
        voiceDictManager.updatePronunciationDict(entries)

    override suspend fun mergeWithNextSegment(projectId: String, segmentId: String): Result<DubbingProject> =
        projectManager.mergeWithNextSegment(projectId, segmentId)

    override suspend fun previewSegmentTts(projectId: String, segmentId: String): Result<String> =
        ttsPreviewManager.previewSegmentTts(projectId, segmentId)

    override suspend fun previewVoiceTts(
        projectId: String,
        packId: String?,
        engineKind: TtsEngineKind,
        speakerId: Int,
        voiceKey: String,
        sampleText: String,
        audioConfig: DubbingAudioConfig,
    ): Result<String> =
        ttsPreviewManager.previewVoiceTts(packId, engineKind, speakerId, voiceKey, sampleText, audioConfig)

    override suspend fun previewPronunciationTts(
        projectId: String,
        sourceText: String,
        replacementText: String,
        audioConfig: DubbingAudioConfig,
    ): Result<String> =
        ttsPreviewManager.previewPronunciationTts(sourceText, replacementText, audioConfig)

    override suspend fun updateAudioConfig(
        projectId: String,
        config: DubbingAudioConfig,
    ): Result<DubbingProject> =
        projectManager.updateAudioConfig(projectId, config)

    override suspend fun runPhase2DubAndRemux(projectId: String): Result<DubbingProject> =
        state.launchOrAwaitPipeline(projectId, PipelineJobPhase.PHASE2) {
            phase2Runner.execute(projectId)
        }

    override suspend fun exportToGallery(projectId: String): Result<String> =
        subtitleExportManager.exportToGallery(projectId)

    override suspend fun exportSrtToDevice(
        projectId: String,
        bilingual: Boolean?,
    ): Result<String> =
        subtitleExportManager.exportSrtToDevice(projectId, bilingual)

    override suspend fun exportSourceSrtToDevice(
        projectId: String,
    ): Result<String> =
        subtitleExportManager.exportSourceSrtToDevice(projectId)

    override suspend fun importSubtitlesFromSrt(
        projectId: String,
        srtContent: String,
    ): Result<DubbingProject> =
        subtitleExportManager.importSubtitlesFromSrt(projectId, srtContent)

    override suspend fun clearSubtitleLane(
        projectId: String,
        lane: SubtitleLane,
    ): Result<DubbingProject> =
        subtitleExportManager.clearSubtitleLane(projectId, lane)

    override suspend fun commitPrimarySubtitleLane(
        projectId: String,
    ): Result<DubbingProject> =
        subtitleExportManager.commitPrimarySubtitleLane(projectId)

    override suspend fun retranslateSegments(
        projectId: String,
        segmentIds: Set<String>,
        providerOverride: TranslationProvider?,
        customInstruction: String?,
    ): Result<DubbingProject> =
        selectiveRetranslateRunner.retranslateSegments(
            projectId = projectId,
            segmentIds = segmentIds,
            providerOverride = providerOverride,
            customInstruction = customInstruction,
        )

    override suspend fun saveProjectEdit(
        projectId: String,
        videoClips: List<VideoClip>,
        mediaSources: List<MediaSource>?,
        segments: List<DubSegment>?,
        importedSegments: List<DubSegment>?,
        canvas: CanvasSpec?,
        overlays: List<OverlayItem>?,
        musicTracks: List<AudioOverlayTrack>?,
        exportConfig: VideoExportConfig?,
        tracks: List<com.nexo.transvideo.core.model.Track>?,
        markers: List<com.nexo.transvideo.core.model.TimelineMarker>?,
        effectClips: List<com.nexo.transvideo.core.model.EffectInstance>?,
        mainTrackMagnet: Boolean?,
        coverFrameMs: Long?,
        subtitleTextStyle: com.nexo.transvideo.core.model.TextStyleSpec?,
        audioConfig: DubbingAudioConfig?,
        speakerProfiles: List<SpeakerVoiceProfile>?,
        glossary: List<DubbingGlossaryEntry>?,
    ): Result<DubbingProject> =
        projectManager.saveProjectEdit(
            projectId = projectId,
            videoClips = videoClips,
            mediaSources = mediaSources,
            segments = segments,
            importedSegments = importedSegments,
            canvas = canvas,
            overlays = overlays,
            musicTracks = musicTracks,
            exportConfig = exportConfig,
            tracks = tracks,
            markers = markers,
            effectClips = effectClips,
            mainTrackMagnet = mainTrackMagnet,
            coverFrameMs = coverFrameMs,
            subtitleTextStyle = subtitleTextStyle,
            audioConfig = audioConfig,
            speakerProfiles = speakerProfiles,
            glossary = glossary,
        )

    override suspend fun restoreEditSnapshot(
        projectId: String,
        snapshot: ProjectEditSnapshot,
    ): Result<DubbingProject> =
        projectManager.restoreEditSnapshot(projectId, snapshot)

    override suspend fun addMediaSourceAndClip(
        projectId: String,
        videoUriString: String,
        displayName: String,
        insertAtTimelineMs: Long?,
    ): Result<DubbingProject> =
        projectManager.addMediaSourceAndClip(projectId, videoUriString, displayName, insertAtTimelineMs)

    override suspend fun addMediaOverlay(
        projectId: String,
        mediaUriString: String,
        displayName: String,
        startMs: Long,
    ): Result<DubbingProject> =
        projectManager.addMediaOverlay(projectId, mediaUriString, displayName, startMs)

    override suspend fun exportEditedVideoOnly(projectId: String): Result<DubbingProject> =
        projectManager.exportEditedVideoOnly(projectId)

    override suspend fun exportEditedAudioOnly(projectId: String): Result<String> =
        projectManager.exportEditedAudioOnly(projectId)

    override suspend fun extractClipAudio(
        projectId: String,
        clipId: String,
        linkToClip: Boolean,
    ): Result<DubbingProject> =
        projectManager.extractClipAudio(projectId, clipId, linkToClip)

    override suspend fun setCoverFrame(projectId: String, frameMs: Long): Result<DubbingProject> =
        projectManager.setCoverFrame(projectId, frameMs)

    override suspend fun detectMusicBeatMarkers(
        projectId: String,
        trackId: String,
    ): Result<DubbingProject> =
        projectManager.detectMusicBeatMarkers(projectId, trackId)

    override suspend fun deleteProject(projectId: String): Result<Unit> =
        state.deleteProject(projectId)

    override fun cancelActivePipeline(projectId: String) =
        state.cancelActivePipeline(projectId)
}
