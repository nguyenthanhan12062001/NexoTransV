package com.nexo.transvideo.core.speech

import com.nexo.transvideo.core.common.DispatcherProvider
import com.nexo.transvideo.core.model.HardwareCapability
import com.nexo.transvideo.nativebridge.NativeNexoBridge
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private data class RawHardwareJson(
    val totalCores: Int = 1,
    val bigCores: Int = 1,
    val recommendedThreads: Int = 2,
    val gpuSupported: Boolean = false,
    val gpuName: String = "",
    val vulkanVersion: String = "unknown",
)

class NativeHardwareProbeGateway(
    private val dispatchers: DispatcherProvider,
) : HardwareProbeGateway {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun probe(): Result<HardwareCapability> = withContext(dispatchers.io) {
        NativeNexoBridge.ensureLoaded().fold(
            onSuccess = {
                runCatching {
                    val raw = NativeNexoBridge.nativeProbeHardwareJson()
                    val parsed = json.decodeFromString<RawHardwareJson>(raw)
                    HardwareCapability(
                        totalCores = parsed.totalCores,
                        bigCores = parsed.bigCores,
                        recommendedThreads = parsed.recommendedThreads,
                        gpuSupported = parsed.gpuSupported,
                        gpuName = parsed.gpuName,
                        vulkanVersion = parsed.vulkanVersion,
                    )
                }
            },
            onFailure = { err ->
                Result.failure(
                    IllegalStateException(
                        "Native runtime unavailable (${err.message ?: "no native lib"})"
                    )
                )
            },
        )
    }
}
