package com.nexo.transvideo.feature.dubbing.impl.repository

import com.nexo.transvideo.core.common.AnchorTimeAligner
import com.nexo.transvideo.core.media.AudioTimelinePlacement
import com.nexo.transvideo.core.media.MediaProcessor
import com.nexo.transvideo.core.media.WavFileUtil
import com.nexo.transvideo.core.media.edit.EditPlanAudio
import com.nexo.transvideo.core.media.edit.VideoEditGateway
import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.MAIN_SOURCE_ID
import com.nexo.transvideo.core.model.TrackKind
import com.nexo.transvideo.core.model.VocalMixMode
import java.io.File
import kotlin.math.abs

/**
 * Shared timeline + dubbing audio mixer helper used by both Phase 2 dubbing (B09)
 * and edited-video export (B03) so edited cuts, speeds, fades, and music tracks
 * always stay in sync with dubbed voice placements.
 */
internal object TimelineDubMixHelper {

    data class MixResult(
        val mixedWavFile: File,
        val reusedCache: Boolean,
        val effectiveMixMode: VocalMixMode,
        val usedTimelineBaseAudio: Boolean,
    )

    fun hasTimelineAudioEdits(project: DubbingProject): Boolean {
        if (project.musicTracks.isNotEmpty()) return true
        if (project.tracks.any { it.muted && it.kind == TrackKind.AUDIO }) return true
        val clips = project.videoClips
        if (clips.isEmpty()) return false
        if (clips.size != 1) return true
        val mainDur = EditPlanBuilder.mainSourceDurationMs(project)
        val c = clips[0]
        if (c.sourceId != MAIN_SOURCE_ID) return true
        if (c.srcStartMs != 0L) return true
        if (mainDur > 0L && abs(c.srcEndMs - mainDur) > 50L) return true
        if (abs(c.speed - 1f) > 0.001f) return true
        if (c.speedCurve?.isActive() == true) return true
        if (c.reversed) return true
        if (c.freezeFrame) return true
        if (abs(c.volume - 1f) > 0.001f) return true
        if (c.fadeInMs > 0L || c.fadeOutMs > 0L) return true
        if (c.volumeKeyframes.isNotEmpty()) return true
        return false
    }

    fun collectSynthesizedPlacements(project: DubbingProject): List<AudioTimelinePlacement> {
        val activeSegments = project.segments.filter { seg ->
            !seg.isMuted && seg.translatedText.isNotBlank() && !seg.synthesizedAudioPath.isNullOrBlank()
        }
        if (activeSegments.isEmpty()) return emptyList()
        val placements = ArrayList<AudioTimelinePlacement>(activeSegments.size)
        var lastPlacedEndMs: Long? = null
        activeSegments.forEachIndexed { idx, seg ->
            val path = seg.synthesizedAudioPath ?: return@forEachIndexed
            val file = File(path)
            if (!file.isFile || file.length() <= 44L) return@forEachIndexed
            val wavDurationMs = runCatching { WavFileUtil.readHeader(file).durationMs }
                .getOrNull()
                ?.takeIf { it > 0L }
                ?: (seg.endMs - seg.startMs).coerceAtLeast(100L)
            val nextStart = activeSegments.getOrNull(idx + 1)?.startMs
            val placement = AnchorTimeAligner.planFinalPlacement(
                segmentStartMs = seg.startMs,
                segmentEndMs = seg.endMs,
                nextActiveSegmentStartMs = nextStart,
                synthesizedAudioMs = wavDurationMs,
                speedOverride = seg.speedOverride,
                maxSpeedCap = project.audioConfig.maxSpeedCap,
                totalVideoDurationMs = project.durationMs,
                prevActiveSegmentEndMs = lastPlacedEndMs,
            )
            placements.add(
                AudioTimelinePlacement(
                    wavPath = file.absolutePath,
                    startMs = placement.anchorStartMs,
                    maxDurationMs = placement.maxOutputDurationMs,
                    dubVolume = project.audioConfig.dubVolume,
                )
            )
            val effectiveMs = wavDurationMs.coerceAtMost(placement.maxOutputDurationMs)
            lastPlacedEndMs = placement.anchorStartMs + effectiveMs
        }
        return placements
    }

    suspend fun mixTimelineWithDub(
        project: DubbingProject,
        workDir: File,
        origMixWav: File,
        placements: List<AudioTimelinePlacement>,
        mediaProcessor: MediaProcessor,
        videoEditGateway: VideoEditGateway?,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): Result<MixResult> {
        val mixedWav = File(workDir, "dubbed_mix.wav")
        val mixSigFile = File(workDir, "dubbed_mix.sig")

        val timelineAudioEdited = hasTimelineAudioEdits(project)
        val accompanimentFile = project.accompanimentStemPath?.let(::File)?.takeIf { it.exists() && it.length() > 44L }
        val vocalsFile = project.vocalsStemPath?.let(::File)?.takeIf { it.exists() && it.length() > 44L }

        val mixBaseWav: File
        val effectiveMixMode: VocalMixMode
        val isStemMix: Boolean
        val mixOrigVol: Float
        val mixVocalsPath: String?
        val mixVocalsVol: Float
        var usedTimelineBase = false

        if (timelineAudioEdited && videoEditGateway != null) {
            val timelineMixWav = File(workDir, "audio/timeline_mix.wav").apply { parentFile?.mkdirs() }
            val audioPlan = EditPlanBuilder.build(
                project = project,
                outputMp4Path = "",
                audioWavOverridePath = null,
            ).copy(
                audio = EditPlanAudio(outputWavPath = timelineMixWav.absolutePath),
            )
            val rendered = videoEditGateway.renderAudio(audioPlan) { frac, stage ->
                onProgress(frac.coerceIn(0f, 1f) * 0.4f, stage.ifBlank { "Đang dựng âm thanh timeline..." })
            }
            if (rendered.isSuccess && timelineMixWav.isFile && timelineMixWav.length() > 44L) {
                mixBaseWav = timelineMixWav
                effectiveMixMode = VocalMixMode.AUTO_DUCK
                isStemMix = false
                mixOrigVol = project.audioConfig.originalVolume
                mixVocalsPath = null
                mixVocalsVol = 0f
                usedTimelineBase = true
            } else {
                return Result.failure(
                    rendered.exceptionOrNull()
                        ?: IllegalStateException("Không thể dựng âm thanh timeline để trộn lồng tiếng.")
                )
            }
        } else {
            effectiveMixMode = when {
                accompanimentFile == null -> VocalMixMode.AUTO_DUCK
                project.audioConfig.vocalMixMode == VocalMixMode.THREE_STEM_MIX -> VocalMixMode.THREE_STEM_MIX
                project.audioConfig.vocalMixMode == VocalMixMode.KEEP_ACCOMPANIMENT ||
                    project.audioConfig.enableVocalSeparation -> VocalMixMode.KEEP_ACCOMPANIMENT
                else -> VocalMixMode.AUTO_DUCK
            }
            isStemMix = effectiveMixMode != VocalMixMode.AUTO_DUCK && accompanimentFile != null
            mixBaseWav = if (isStemMix) accompanimentFile else origMixWav
            mixOrigVol = when (effectiveMixMode) {
                VocalMixMode.THREE_STEM_MIX -> project.audioConfig.originalVolume
                VocalMixMode.KEEP_ACCOMPANIMENT -> maxOf(project.audioConfig.originalVolume, 0.85f)
                VocalMixMode.AUTO_DUCK -> project.audioConfig.originalVolume
            }
            mixVocalsPath = if (effectiveMixMode == VocalMixMode.THREE_STEM_MIX) vocalsFile?.absolutePath else null
            mixVocalsVol = if (effectiveMixMode == VocalMixMode.THREE_STEM_MIX) project.audioConfig.originalVocalsVolume else 0f
        }

        val mixSignature = buildString {
            append("rev=").append(project.editRevision).append('|')
            append("tlBase=").append(usedTimelineBase).append('|')
            append(mixBaseWav.absolutePath).append(':').append(mixBaseWav.length()).append('|')
            append(effectiveMixMode.name).append('|')
            append(mixOrigVol).append('|').append(project.audioConfig.autoDucking && !isStemMix).append('|')
            append(mixVocalsPath.orEmpty()).append(':').append(mixVocalsVol).append('|')
            placements.forEach { p ->
                val f = File(p.wavPath)
                append(p.wavPath).append(':').append(f.length()).append('@')
                    .append(p.startMs).append('/').append(p.maxDurationMs).append('#').append(p.dubVolume).append(';')
            }
        }.hashCode().toString()

        val canReuse = mixedWav.exists() && mixedWav.length() > 44L &&
            mixSigFile.exists() && runCatching { mixSigFile.readText().trim() == mixSignature }.getOrDefault(false)
        if (canReuse) {
            return Result.success(
                MixResult(
                    mixedWavFile = mixedWav,
                    reusedCache = true,
                    effectiveMixMode = effectiveMixMode,
                    usedTimelineBaseAudio = usedTimelineBase,
                )
            )
        }

        val mixedResult = mediaProcessor.mixDubbedTrack(
            originalWavPath = mixBaseWav.absolutePath,
            placements = placements,
            originalVolume = mixOrigVol,
            autoDucking = project.audioConfig.autoDucking && !isStemMix,
            outputWavPath = mixedWav.absolutePath,
            isAccompanimentStem = isStemMix,
            vocalsStemWavPath = mixVocalsPath,
            vocalsStemVolume = mixVocalsVol,
        ) { frac ->
            val mapped = if (usedTimelineBase) 0.4f + frac * 0.6f else frac
            onProgress(mapped.coerceIn(0f, 1f), "Đang trộn âm thanh (${(frac * 100f).toInt()}%)...")
        }
        return mixedResult.map {
            runCatching { mixSigFile.writeText(mixSignature) }
            MixResult(
                mixedWavFile = mixedWav,
                reusedCache = false,
                effectiveMixMode = effectiveMixMode,
                usedTimelineBaseAudio = usedTimelineBase,
            )
        }
    }
}
