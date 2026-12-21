package com.nexo.transvideo.feature.dubbing.impl

import com.nexo.transvideo.core.model.DubbingProject
import com.nexo.transvideo.core.model.Track
import com.nexo.transvideo.core.model.TrackKind
import com.nexo.transvideo.core.model.VideoClip

/**
 * Pure schema migrator for persisted [DubbingProject] JSON files.
 * Upgrades legacy `editSchemaVersion < 2` projects safely, clamps invalid numeric bounds,
 * and ensures default tracks exist when missing.
 */
internal object ProjectSchemaMigrator {
    const val LATEST_SCHEMA_VERSION = 2

    fun migrateToLatest(project: DubbingProject): DubbingProject {
        val safeDuration = project.durationMs.coerceAtLeast(0L)
        val normalizedClips = project.videoClips.map { clip ->
            val start = clip.srcStartMs.coerceAtLeast(0L)
            val end = clip.srcEndMs.coerceAtLeast(start + VideoClip.MIN_CLIP_DURATION_MS)
            clip.copy(
                srcStartMs = start,
                srcEndMs = end,
                speed = clip.speed.coerceIn(VideoClip.MIN_SPEED, VideoClip.MAX_SPEED),
                volume = clip.volume.coerceIn(0f, 2f),
                opacity = clip.opacity.coerceIn(0f, 1f),
            )
        }
        val normalizedOverlays = project.overlays.map { ov ->
            val start = ov.startMs.coerceAtLeast(0L)
            val end = ov.endMs.coerceAtLeast(start + 100L)
            ov.copy(
                startMs = start,
                endMs = end,
                x = ov.x.coerceIn(0f, 1f),
                y = ov.y.coerceIn(0f, 1f),
                scale = ov.scale.coerceIn(0.1f, 6f),
                scaleY = ov.scaleY?.coerceIn(0.1f, 6f),
                opacity = ov.opacity.coerceIn(0f, 1f),
                fontSizeSp = ov.fontSizeSp.coerceIn(10f, 120f),
            )
        }
        val normalizedMusic = project.musicTracks.map { mt ->
            mt.copy(
                startMs = mt.startMs.coerceAtLeast(0L),
                durationMs = mt.durationMs.coerceAtLeast(0L),
                volume = mt.volume.coerceIn(0f, 2f),
                fadeInMs = mt.fadeInMs.coerceAtLeast(0L),
                fadeOutMs = mt.fadeOutMs.coerceAtLeast(0L),
            )
        }
        val normalizedEffects = project.effectClips.map { eff ->
            val start = eff.startMs.coerceAtLeast(0L)
            val end = eff.endMs.coerceAtLeast(start + 100L)
            eff.copy(
                startMs = start,
                endMs = end,
                intensity = eff.intensity.coerceIn(0f, 1f),
                speed = eff.speed.coerceIn(0.1f, 4f),
            )
        }
        val seededTracks = if (project.tracks.isNotEmpty() || project.editSchemaVersion >= LATEST_SCHEMA_VERSION) {
            project.tracks
        } else {
            buildList {
                add(Track(id = "track_video_main", kind = TrackKind.VIDEO, index = 0, name = "Video"))
                if (normalizedOverlays.isNotEmpty()) {
                    add(Track(id = "track_overlay_0", kind = TrackKind.OVERLAY, index = 1, name = "Lớp phủ"))
                }
                if (normalizedMusic.isNotEmpty()) {
                    add(Track(id = "track_audio_0", kind = TrackKind.AUDIO, index = 2, name = "Âm thanh"))
                }
                if (normalizedEffects.isNotEmpty()) {
                    add(Track(id = "track_effect_0", kind = TrackKind.EFFECT, index = 3, name = "Hiệu ứng"))
                }
            }
        }
        val normalizedSources = project.mediaSources.map { src ->
            val looksLikeImage = src.kind == com.nexo.transvideo.core.model.MediaSourceKind.IMAGE ||
                src.mimeType.startsWith("image/", ignoreCase = true)
            if (looksLikeImage) {
                src.copy(
                    kind = com.nexo.transvideo.core.model.MediaSourceKind.IMAGE,
                    mimeType = src.mimeType.takeIf { it.startsWith("image/", ignoreCase = true) } ?: "image/jpeg",
                    hasAudio = false,
                    durationMs = maxOf(src.durationMs, VideoClip.DEFAULT_IMAGE_DURATION_MS),
                )
            } else {
                src
            }
        }
        val needsBump = project.editSchemaVersion < LATEST_SCHEMA_VERSION
        if (!needsBump &&
            normalizedSources == project.mediaSources &&
            normalizedClips == project.videoClips &&
            normalizedOverlays == project.overlays &&
            normalizedMusic == project.musicTracks &&
            normalizedEffects == project.effectClips &&
            seededTracks == project.tracks &&
            safeDuration == project.durationMs
        ) {
            return project
        }
        return project.copy(
            durationMs = safeDuration,
            mediaSources = normalizedSources,
            videoClips = normalizedClips,
            overlays = normalizedOverlays,
            musicTracks = normalizedMusic,
            effectClips = normalizedEffects,
            tracks = seededTracks,
            editSchemaVersion = maxOf(project.editSchemaVersion, LATEST_SCHEMA_VERSION),
        )
    }
}
