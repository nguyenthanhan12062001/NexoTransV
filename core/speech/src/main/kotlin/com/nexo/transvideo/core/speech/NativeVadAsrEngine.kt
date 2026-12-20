package com.nexo.transvideo.core.speech

import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.nativebridge.NativeNexoBridge
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class RawAsrSegmentJson(
    val startMs: Long = 0L,
    val endMs: Long = 0L,
    val text: String = "",
    val tokens: List<String> = emptyList(),
    val timestamps: List<Float> = emptyList(),
)

class NativeVadAsrEngine(
    private val dispatchers: DispatcherProvider,
) : VadAsrEngine {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun transcribe(request: VadAsrRequest): Result<List<RecognizedSpeechSegment>> =
        withContext(dispatchers.io) {
            NativeNexoBridge.ensureLoaded().fold(
                onSuccess = {
                    runCatching {
                        NativeNexoBridge.nativeBeginSession()
                        val rawJson = NativeNexoBridge.nativeRunVadAsrJson(
                            vadModelPath = request.vadModelPath,
                            asrModelPath = request.asrModelPath,
                            tokensPath = request.tokensPath,
                            modelKind = request.modelKind,
                            languageHint = request.sourceLanguage.code,
                            pcm16MonoPath = request.pcm16MonoPath,
                            sampleRate = request.sampleRate,
                            numThreads = request.numThreads,
                        )
                        if (rawJson.isNullOrBlank()) {
                            val nativeErr = NativeNexoBridge.nativeLastError()
                            throw IllegalStateException(
                                nativeErr.ifBlank { "Native VAD/ASR returned empty output." }
                            )
                        }
                        json.decodeFromString<List<RawAsrSegmentJson>>(rawJson)
                            .filter { it.text.isNotBlank() && it.endMs > it.startMs }
                            .map {
                                RecognizedSpeechSegment(
                                    startMs = it.startMs,
                                    endMs = it.endMs,
                                    text = it.text.trim(),
                                    tokens = it.tokens,
                                    timestampsSec = it.timestamps,
                                )
                            }
                    }
                },
                onFailure = { Result.failure(it) },
            )
        }

    override fun cancel() {
        runCatching { NativeNexoBridge.nativeCancel() }
    }
}
