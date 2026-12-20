package com.nexo.transvideo.core.speech.ipc

import com.nexo.transvideo.core.media.edit.EditPlan
import com.nexo.transvideo.core.media.edit.EditStatus
import com.nexo.transvideo.core.media.edit.ThumbStripResult
import com.nexo.transvideo.core.media.edit.TimelineAudioResult
import com.nexo.transvideo.core.media.edit.TimelineVideoResult
import com.nexo.transvideo.core.media.edit.VideoEditException
import com.nexo.transvideo.core.media.edit.VideoEditGateway
import kotlinx.serialization.json.Json
import java.util.concurrent.atomic.AtomicLong

/**
 * Main-process IPC client gateway for `libnexo_edit.so` running inside `:native` worker.
 * Preserves [VideoEditException] status codes across IPC failures so [RoutingVideoEditGateway]
 * can safely fall back to Media3 when native edit is unavailable or unsupported.
 */
class RemoteVideoEditGateway(
    private val client: NativeWorkerClient,
) : VideoEditGateway {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val activeRequestId = AtomicLong(-1L)

    override suspend fun renderAudio(
        plan: EditPlan,
        onProgress: (Float, String) -> Unit,
    ): Result<TimelineAudioResult> {
        val payload = json.encodeToString(
            WorkerEditPlanPayload.serializer(),
            WorkerEditPlanPayload(
                planJson = json.encodeToString(EditPlan.serializer(), plan),
                outputPath = plan.audio.outputWavPath,
            ),
        )
        return try {
            client.execute(
                command = NativeWorkerProtocol.MSG_EDIT_RENDER_AUDIO,
                payloadJson = payload,
                onProgress = onProgress,
                onRequestIdAssigned = { activeRequestId.set(it) },
            ).mapCatching { raw ->
                val dto = json.decodeFromString(WorkerEditAudioResult.serializer(), raw)
                TimelineAudioResult(
                    outputWavPath = dto.outputWavPath,
                    durationMs = dto.durationMs,
                    sampleRate = dto.sampleRate,
                    channels = dto.channels,
                    backendLabel = dto.backendLabel,
                )
            }.recoverCatching { err ->
                throw mapToVideoEditException(err)
            }
        } finally {
            activeRequestId.set(-1L)
        }
    }

    override suspend fun renderVideo(
        plan: EditPlan,
        onProgress: (Float, String) -> Unit,
    ): Result<TimelineVideoResult> {
        val payload = json.encodeToString(
            WorkerEditPlanPayload.serializer(),
            WorkerEditPlanPayload(
                planJson = json.encodeToString(EditPlan.serializer(), plan),
                outputPath = plan.video.outputMp4Path,
            ),
        )
        return try {
            client.execute(
                command = NativeWorkerProtocol.MSG_EDIT_RENDER_VIDEO,
                payloadJson = payload,
                onProgress = onProgress,
                onRequestIdAssigned = { activeRequestId.set(it) },
            ).mapCatching { raw ->
                val dto = json.decodeFromString(WorkerEditVideoResult.serializer(), raw)
                TimelineVideoResult(
                    outputMp4Path = dto.outputMp4Path,
                    durationMs = dto.durationMs,
                    backendLabel = dto.backendLabel,
                )
            }.recoverCatching { err ->
                throw mapToVideoEditException(err)
            }
        } finally {
            activeRequestId.set(-1L)
        }
    }

    override suspend fun mixDub(
        plan: EditPlan,
        outputWavPath: String,
        onProgress: (Float, String) -> Unit,
    ): Result<TimelineAudioResult> {
        val payload = json.encodeToString(
            WorkerEditPlanPayload.serializer(),
            WorkerEditPlanPayload(
                planJson = json.encodeToString(EditPlan.serializer(), plan),
                outputPath = outputWavPath,
            ),
        )
        return try {
            client.execute(
                command = NativeWorkerProtocol.MSG_EDIT_MIX_DUB,
                payloadJson = payload,
                onProgress = onProgress,
                onRequestIdAssigned = { activeRequestId.set(it) },
            ).mapCatching { raw ->
                val dto = json.decodeFromString(WorkerEditAudioResult.serializer(), raw)
                TimelineAudioResult(
                    outputWavPath = dto.outputWavPath,
                    durationMs = dto.durationMs,
                    sampleRate = dto.sampleRate,
                    channels = dto.channels,
                    backendLabel = dto.backendLabel,
                )
            }.recoverCatching { err ->
                throw mapToVideoEditException(err)
            }
        } finally {
            activeRequestId.set(-1L)
        }
    }

    override suspend fun extractThumbStrip(
        sourceId: String,
        uriString: String,
        timesUs: LongArray,
        maxWidthPx: Int,
        outDir: String,
    ): Result<ThumbStripResult> {
        val payload = json.encodeToString(
            WorkerEditThumbStripPayload.serializer(),
            WorkerEditThumbStripPayload(
                sourceId = sourceId,
                uriString = uriString,
                timesUs = timesUs.toList(),
                maxWidthPx = maxWidthPx,
                outDir = outDir,
            ),
        )
        return try {
            client.execute(
                command = NativeWorkerProtocol.MSG_EDIT_THUMB_STRIP,
                payloadJson = payload,
                onRequestIdAssigned = { activeRequestId.set(it) },
            ).mapCatching { raw ->
                val dto = json.decodeFromString(WorkerEditThumbStripResult.serializer(), raw)
                ThumbStripResult(
                    outputDir = dto.outputDir,
                    framePaths = dto.framePaths,
                )
            }.recoverCatching { err ->
                throw mapToVideoEditException(err)
            }
        } finally {
            activeRequestId.set(-1L)
        }
    }

    override fun cancel() {
        val id = activeRequestId.get()
        if (id > 0L) client.cancel(id)
    }

    private fun mapToVideoEditException(err: Throwable): VideoEditException {
        if (err is VideoEditException) return err
        val msg = err.message.orEmpty()
        val prefix = EditStatus.entries.firstOrNull { msg.startsWith("${it.name}:") }
        val status = prefix ?: EditStatus.UNSUPPORTED
        return VideoEditException(status, msg.ifBlank { status.name }, err)
    }
}
