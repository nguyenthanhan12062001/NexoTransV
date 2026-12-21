package com.nexo.transvideo.feature.dubbing.impl

import com.nexo.transvideo.core.common.TimelineMapper
import com.nexo.transvideo.core.model.AudioOverlayTrack
import com.nexo.transvideo.core.model.CanvasSpec
import com.nexo.transvideo.core.model.DubSegment
import com.nexo.transvideo.core.model.DubbingAudioConfig
import com.nexo.transvideo.core.model.DubbingGlossaryEntry
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.MAIN_SOURCE_ID
import com.nexo.transvideo.core.model.MediaSource
import com.nexo.transvideo.core.model.OverlayItem
import com.nexo.transvideo.core.model.PipelineProgress
import com.nexo.transvideo.core.model.ProjectStage
import com.nexo.transvideo.core.model.SourceLanguage
import com.nexo.transvideo.core.model.SpeakerVoiceProfile
import com.nexo.transvideo.core.model.VideoClip
import com.nexo.transvideo.core.model.VideoExportConfig
import com.nexo.transvideo.feature.dubbing.api.DubbingRepository
import com.nexo.transvideo.feature.dubbing.api.ProjectEditSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

internal class EditFakeDubbingRepository(initialProjects: List<DubbingProject>) : DubbingRepository {
    private val _projects = MutableStateFlow(initialProjects)
    override val projects: StateFlow<List<DubbingProject>> = _projects
    var exportedCount = 0
    var savedEditCount = 0

    override fun observeProject(projectId: String): Flow<DubbingProject?> =
        _projects.map { list -> list.firstOrNull { it.id == projectId } }

    override fun observeProgress(projectId: String): Flow<PipelineProgress?> =
        MutableStateFlow(null)

    override fun observeWaveform(projectId: String): Flow<List<Float>> =
        MutableStateFlow(emptyList())

    override suspend fun refreshProjects() = Unit

    override suspend fun createProjectFromVideo(
        videoUriString: String,
        title: String,
        sourceLanguage: SourceLanguage,
    ): Result<DubbingProject> = Result.failure(UnsupportedOperationException())

    override suspend fun runPhase1AnalyzeAndTranslate(projectId: String): Result<DubbingProject> =
        Result.failure(UnsupportedOperationException())

    override suspend fun updateSegment(
        projectId: String,
        segmentId: String,
        translatedText: String,
        isMuted: Boolean,
    ): Result<DubbingProject> = Result.failure(UnsupportedOperationException())

    override suspend fun updateSpeakerVoiceProfile(
        projectId: String,
        profile: SpeakerVoiceProfile,
    ): Result<DubbingProject> = Result.failure(UnsupportedOperationException())

    override suspend fun updateGlossary(
        projectId: String,
        glossary: List<DubbingGlossaryEntry>,
    ): Result<DubbingProject> = Result.failure(UnsupportedOperationException())

    override suspend fun mergeWithNextSegment(projectId: String, segmentId: String): Result<DubbingProject> =
        Result.failure(UnsupportedOperationException())

    override suspend fun previewSegmentTts(projectId: String, segmentId: String): Result<String> =
        Result.failure(UnsupportedOperationException())

    override suspend fun updateAudioConfig(
        projectId: String,
        config: DubbingAudioConfig,
    ): Result<DubbingProject> = Result.failure(UnsupportedOperationException())

    override suspend fun runPhase2DubAndRemux(projectId: String): Result<DubbingProject> =
        Result.failure(UnsupportedOperationException())

    override suspend fun exportToGallery(projectId: String): Result<String> =
        Result.failure(UnsupportedOperationException())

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
    ): Result<DubbingProject> {
        savedEditCount++
        val current = _projects.value.firstOrNull { it.id == projectId }
            ?: return Result.failure(IllegalArgumentException("Missing project"))
        val totalMs = TimelineMapper.totalDurationMs(videoClips, current.durationMs)
        val nextSegments = segments ?: current.segments
        val updated = current.copy(
            videoClips = videoClips,
            mediaSources = mediaSources ?: current.mediaSources,
            segments = nextSegments,
            importedSegments = importedSegments ?: current.importedSegments,
            canvas = canvas ?: current.canvas,
            overlays = overlays ?: current.overlays,
            musicTracks = musicTracks ?: current.musicTracks,
            exportConfig = exportConfig ?: current.exportConfig,
            tracks = tracks ?: current.tracks,
            markers = markers ?: current.markers,
            effectClips = effectClips ?: current.effectClips,
            mainTrackMagnet = mainTrackMagnet ?: current.mainTrackMagnet,
            coverFrameMs = coverFrameMs ?: current.coverFrameMs,
            subtitleTextStyle = subtitleTextStyle ?: current.subtitleTextStyle,
            audioConfig = audioConfig ?: current.audioConfig,
            speakerProfiles = speakerProfiles ?: current.speakerProfiles,
            glossary = glossary ?: current.glossary,
            durationMs = totalMs,
            stage = if (nextSegments.isNotEmpty()) ProjectStage.REVIEW_READY else ProjectStage.CREATED,
            outputVideoPath = null,
            editRevision = current.editRevision + 1,
            updatedAtEpochMs = System.currentTimeMillis(),
        )
        _projects.update { list -> list.map { if (it.id == projectId) updated else it } }
        return Result.success(updated)
    }

    override suspend fun restoreEditSnapshot(
        projectId: String,
        snapshot: ProjectEditSnapshot,
    ): Result<DubbingProject> = saveProjectEdit(
        projectId = projectId,
        videoClips = snapshot.videoClips,
        mediaSources = snapshot.mediaSources,
        segments = snapshot.segments,
        importedSegments = snapshot.importedSegments,
        canvas = snapshot.canvas,
        overlays = snapshot.overlays,
        musicTracks = snapshot.musicTracks,
        exportConfig = snapshot.exportConfig,
        tracks = snapshot.tracks,
        markers = snapshot.markers,
        effectClips = snapshot.effectClips,
        mainTrackMagnet = snapshot.mainTrackMagnet,
        coverFrameMs = snapshot.coverFrameMs,
        subtitleTextStyle = snapshot.subtitleTextStyle,
        audioConfig = snapshot.audioConfig,
        speakerProfiles = snapshot.speakerProfiles,
        glossary = snapshot.glossary,
    )

    override suspend fun exportEditedVideoOnly(projectId: String): Result<DubbingProject> {
        exportedCount++
        val current = _projects.value.firstOrNull { it.id == projectId }
            ?: return Result.failure(IllegalArgumentException("Missing project"))
        val updated = current.copy(
            outputVideoPath = "/tmp/edited_${projectId}.mp4",
            stage = if (current.segments.isEmpty()) ProjectStage.COMPLETED else current.stage,
        )
        _projects.update { list -> list.map { if (it.id == projectId) updated else it } }
        return Result.success(updated)
    }

    override suspend fun deleteProject(projectId: String): Result<Unit> = Result.success(Unit)
    override fun cancelActivePipeline(projectId: String) = Unit
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EditModeViewModelTest {
    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun sampleProject() = DubbingProject(
        id = "p_edit",
        title = "Demo",
        sourceUriString = "content://video/1",
        durationMs = 10_000L,
        stage = ProjectStage.COMPLETED,
        outputVideoPath = "/tmp/out.mp4",
        vocalsStemPath = "/tmp/stems/vocals.wav",
        accompanimentStemPath = "/tmp/stems/accompaniment.wav",
        segments = listOf(
            DubSegment(id = "s0", index = 0, startMs = 1_000L, endMs = 3_000L, sourceText = "A", translatedText = "B"),
        ),
    )

    private fun TestScope.collectUi(vm: DubbingStudioViewModel) =
        backgroundScope.launch { vm.uiState.collect {} }

    @Test
    fun `split preserves stems invalidates output bumps editRevision and supports undo redo`() = runTest(testDispatcher) {
        val repo = EditFakeDubbingRepository(listOf(sampleProject()))
        val vm = DubbingStudioViewModel("p_edit", repo, FakeModelCatalogRepository(ready = true))
        collectUi(vm)
        advanceUntilIdle()

        vm.onEvent(DubbingStudioUiEvent.SelectClip(VIRTUAL_MAIN_CLIP_ID))
        vm.onEvent(DubbingStudioUiEvent.ScrubTo(4_000L))
        advanceUntilIdle()
        assertTrue(vm.uiState.value.canSplitAtPlayhead)

        vm.onEvent(DubbingStudioUiEvent.SplitClipAtPlayhead)
        advanceUntilIdle()

        val afterSplit = repo.projects.value.first()
        assertEquals(2, afterSplit.videoClips.size)
        assertEquals(1, afterSplit.editRevision)
        assertEquals("/tmp/stems/vocals.wav", afterSplit.vocalsStemPath)
        assertEquals("/tmp/stems/accompaniment.wav", afterSplit.accompanimentStemPath)
        assertNull(afterSplit.outputVideoPath)
        assertEquals(ProjectStage.REVIEW_READY, afterSplit.stage)
        assertTrue(vm.uiState.value.canUndo)
        assertFalse(vm.uiState.value.canRedo)
        assertTrue(vm.uiState.value.needsReexportBanner)

        vm.onEvent(DubbingStudioUiEvent.UndoEdit)
        advanceUntilIdle()
        assertEquals(1, repo.projects.value.first().videoClips.size)
        assertEquals(2, repo.projects.value.first().editRevision)
        assertTrue(vm.uiState.value.canRedo)

        vm.onEvent(DubbingStudioUiEvent.RedoEdit)
        advanceUntilIdle()
        assertEquals(2, repo.projects.value.first().videoClips.size)
        assertEquals(3, repo.projects.value.first().editRevision)
    }

    @Test
    fun `auto mode switch between video clip and subtitle segment`() = runTest(testDispatcher) {
        val repo = EditFakeDubbingRepository(listOf(sampleProject()))
        val vm = DubbingStudioViewModel("p_edit", repo, FakeModelCatalogRepository(ready = true))
        collectUi(vm)
        advanceUntilIdle()

        assertEquals(StudioMode.DUB, vm.uiState.value.studioMode)

        vm.onEvent(DubbingStudioUiEvent.SelectClip(VIRTUAL_MAIN_CLIP_ID))
        advanceUntilIdle()
        assertEquals(StudioMode.EDIT, vm.uiState.value.studioMode)
        assertEquals(VIRTUAL_MAIN_CLIP_ID, vm.uiState.value.selectedClipId)
        assertNull(vm.uiState.value.selectedSegmentId)

        vm.onEvent(DubbingStudioUiEvent.SelectSegment("s0", seekToSegment = false))
        advanceUntilIdle()
        assertEquals(StudioMode.DUB, vm.uiState.value.studioMode)
        assertNull(vm.uiState.value.selectedClipId)
        assertEquals("s0", vm.uiState.value.selectedSegmentId)
    }

    @Test
    fun `duplicate delete trim commit and move clip update timeline properly`() = runTest(testDispatcher) {
        val repo = EditFakeDubbingRepository(listOf(sampleProject()))
        val vm = DubbingStudioViewModel("p_edit", repo, FakeModelCatalogRepository(ready = true))
        collectUi(vm)
        advanceUntilIdle()

        vm.onEvent(DubbingStudioUiEvent.SelectClip(VIRTUAL_MAIN_CLIP_ID))
        vm.onEvent(DubbingStudioUiEvent.DuplicateSelectedClip)
        advanceUntilIdle()
        val afterDup = repo.projects.value.first()
        assertEquals(2, afterDup.videoClips.size)
        assertEquals(20_000L, afterDup.durationMs)

        // Trim preview should not persist until CommitTrim
        val secondId = afterDup.videoClips[1].id
        val savedBeforeTrim = repo.savedEditCount
        vm.onEvent(DubbingStudioUiEvent.PreviewTrimClipEnd(secondId, 6_000L))
        advanceUntilIdle()
        assertEquals(savedBeforeTrim, repo.savedEditCount)
        assertEquals(16_000L, TimelineMapper.totalDurationMs(vm.uiState.value.displayVideoClips))

        vm.onEvent(DubbingStudioUiEvent.CommitTrim)
        advanceUntilIdle()
        assertEquals(savedBeforeTrim + 1, repo.savedEditCount)
        assertEquals(16_000L, repo.projects.value.first().durationMs)

        // Move clip 1 to index 0
        val beforeFirstId = repo.projects.value.first().videoClips[0].id
        vm.onEvent(DubbingStudioUiEvent.MoveClip(1, 0))
        advanceUntilIdle()
        assertEquals(beforeFirstId, repo.projects.value.first().videoClips[1].id)

        // Delete selected clip
        vm.onEvent(DubbingStudioUiEvent.SelectClip(secondId))
        vm.onEvent(DubbingStudioUiEvent.DeleteSelectedClip)
        advanceUntilIdle()
        assertEquals(1, repo.projects.value.first().videoClips.size)
    }

    @Test
    fun `export edited video clears reexport banner`() = runTest(testDispatcher) {
        val repo = EditFakeDubbingRepository(listOf(sampleProject().copy(segments = emptyList())))
        val vm = DubbingStudioViewModel("p_edit", repo, FakeModelCatalogRepository(ready = true))
        collectUi(vm)
        advanceUntilIdle()

        vm.onEvent(DubbingStudioUiEvent.SelectClip(VIRTUAL_MAIN_CLIP_ID))
        vm.onEvent(DubbingStudioUiEvent.DuplicateSelectedClip)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.needsReexportBanner)

        vm.onEvent(DubbingStudioUiEvent.ExportEditedVideo)
        advanceUntilIdle()
        assertEquals(1, repo.exportedCount)
        assertFalse(vm.uiState.value.needsReexportBanner)
    }

    @Test
    fun `undo stack enforces max depth of 50`() {
        val stack = EditUndoStack(maxDepth = 50)
        val snap = ProjectEditSnapshot(
            videoClips = emptyList(),
            mediaSources = listOf(MediaSource(MAIN_SOURCE_ID, "u")),
            segments = emptyList(),
            importedSegments = emptyList(),
            canvas = CanvasSpec(),
            overlays = emptyList(),
        )
        repeat(60) { stack.pushBeforeEdit(snap) }
        assertEquals(50, stack.undoSize)
        assertTrue(stack.canUndo)
        assertFalse(stack.canRedo)
    }
}
