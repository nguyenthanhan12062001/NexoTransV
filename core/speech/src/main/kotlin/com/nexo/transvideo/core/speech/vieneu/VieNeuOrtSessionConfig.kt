package com.nexo.transvideo.core.speech.vieneu

import ai.onnxruntime.OrtSession
import java.util.EnumSet
import ai.onnxruntime.providers.NNAPIFlags

/**
 * Centralized ONNX Runtime 1.22+ SessionOptions builder for VieNeu Turbo, VieNeu Nano, and MOSS.
 * Configures graph optimization, memory pattern reuse, conditional intra-op spinning, `.ort`
 * direct loading, and safe optional XNNPACK / NNAPI Execution Providers.
 */
object VieNeuOrtSessionConfig {

    data class ActiveEpConfig(
        val options: OrtSession.SessionOptions,
        val providerLabel: String,
    )

    fun create(
        numThreads: Int,
        allowSpinning: Boolean = false,
        useOrtDirectBytes: Boolean = false,
        preferXnnpack: Boolean = true,
        preferNnapi: Boolean = false,
    ): ActiveEpConfig {
        val threads = numThreads.coerceIn(1, 8)
        val opts = OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            setMemoryPatternOptimization(true)
            setIntraOpNumThreads(threads)
            setInterOpNumThreads(1)
            addConfigEntry("session.intra_op.allow_spinning", if (allowSpinning) "1" else "0")
            if (useOrtDirectBytes) {
                addConfigEntry("session.use_ort_model_bytes_directly", "1")
            }
        }

        val epParts = ArrayList<String>(2)
        if (preferNnapi) {
            val attached = runCatching {
                opts.addNnapi(EnumSet.of(NNAPIFlags.CPU_DISABLED))
                true
            }.getOrDefault(false)
            if (attached) epParts.add("NNAPI")
        }
        if (preferXnnpack) {
            val attached = runCatching {
                opts.addXnnpack(mapOf("intra_op_num_threads" to threads.toString()))
                true
            }.getOrDefault(false)
            if (attached) epParts.add("XNNPACK")
        }
        epParts.add("CPU(${threads}T)")
        return ActiveEpConfig(options = opts, providerLabel = epParts.joinToString("+"))
    }
}
