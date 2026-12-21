package com.nexo.transvideo.core.media

data class VideoMetadata(
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val hasAudioTrack: Boolean,
    val isImage: Boolean = false,
    val mimeType: String = "video/mp4",
)

data class ExtractedAudioResult(
    val asrPcm16kMonoPath: String,
    val mixWavPath: String,
    val mixSampleRate: Int,
    val durationMs: Long,
    val waveformPeaks: List<Float>,
)

data class AudioTimelinePlacement(
    val wavPath: String,
    val startMs: Long,
    val maxDurationMs: Long,
    val dubVolume: Float,
)

interface MediaProcessor {
    suspend fun readVideoMetadata(videoUriString: String): Result<VideoMetadata>

    suspend fun extractAudio(
        videoUriString: String,
        workDir: String,
        onProgress: (Float) -> Unit = {},
    ): Result<ExtractedAudioResult>

    suspend fun timeStretchWav(
        inputWavPath: String,
        outputWavPath: String,
        speed: Float,
    ): Result<String>

    suspend fun mixDubbedTrack(
        originalWavPath: String,
        placements: List<AudioTimelinePlacement>,
        originalVolume: Float,
        autoDucking: Boolean,
        outputWavPath: String,
        isAccompanimentStem: Boolean = false,
        vocalsStemWavPath: String? = null,
        vocalsStemVolume: Float = 0f,
        onProgress: (Float) -> Unit = {},
    ): Result<String>

    suspend fun remuxVideoWithAudio(
        videoUriString: String,
        mixedAudioWavPath: String,
        outputMp4Path: String,
        onProgress: (Float) -> Unit = {},
    ): Result<String>

    suspend fun exportVideoToGallery(
        mp4Path: String,
        displayName: String,
    ): Result<String>

    suspend fun exportSrtToGallery(
        srtPath: String,
        displayName: String,
    ): Result<String> = Result.failure(UnsupportedOperationException("SRT export not implemented"))

    suspend fun extractThumbnail(
        videoUriString: String,
        timeMs: Long,
        outputJpegPath: String,
        targetHeightPx: Int = 160,
    ): Result<String> = Result.failure(UnsupportedOperationException("Thumbnail extraction not implemented"))

    suspend fun decodeAudioTo16kMonoSamples(
        audioUriString: String,
        maxDurationMs: Long = 300_000L,
    ): Result<FloatArray> = Result.failure(UnsupportedOperationException("Audio decode not implemented"))

    fun cancel()
}

data class ExtractedSubtitleFrameCue(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val confidence: Float = 1.0f,
)

/**
 * Contract for extracting hardcoded (burned-in) subtitles from video frames
 * via an on-device OCR engine (e.g., ML Kit Text Recognition or PaddleOCR).
 */
interface HardcodedSubtitleOcrGateway {
    val isAvailable: Boolean
    suspend fun extractSubtitleCues(
        videoUriString: String,
        durationMs: Long,
        onProgress: (Float) -> Unit = {},
    ): Result<List<ExtractedSubtitleFrameCue>>
}
