package com.nexo.transvideo.core.speech.vieneu

import ai.onnxruntime.OrtSession
import ai.onnxruntime.providers.NNAPIFlags
import java.util.EnumSet

/**
 * Centralized ONNX Runtime 1.22+ SessionOptions builder for VieNeu Turbo, VieNeu Nano, and MOSS.
 * Configures graph optimization, memory pattern reuse, conditional intra-op spinning, `.ort`
 * direct loading, safe optimized-model caching, denormal-as-zero, and optional XNNPACK / NNAPI EPs.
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
        preferQnn: Boolean = false,
        qnnBackendPath: String? = null,
        qnnIsHtp: Boolean = true,
        qnnContextFilePath: String? = null,
        qnnPerformanceMode: String = QnnRuntimeHelper.DEFAULT_HTP_PERFORMANCE_MODE,
        qnnEnableFp16: Boolean = true,
        optimizedModelFilePath: String? = null,
        externalInitializersFileName: String? = null,
        denormalAsZero: Boolean = true,
    ): ActiveEpConfig {
        val threads = numThreads.coerceIn(1, 8)
        val opts = OrtSession.SessionOptions().apply {
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            setMemoryPatternOptimization(true)
            setIntraOpNumThreads(threads)
            setInterOpNumThreads(1)
            addConfigEntry("session.intra_op.allow_spinning", if (allowSpinning) "1" else "0")
            if (denormalAsZero) {
                addConfigEntry("session.set_denormal_as_zero", "1")
            }
            if (useOrtDirectBytes) {
                addConfigEntry("session.use_ort_model_bytes_directly", "1")
            } else if (!optimizedModelFilePath.isNullOrBlank()) {
                setOptimizedModelFilePath(optimizedModelFilePath)
                if (!externalInitializersFileName.isNullOrBlank()) {
                    addConfigEntry(
                        "session.optimized_model_external_initializers_file_name",
                        externalInitializersFileName,
                    )
                    addConfigEntry(
                        "session.optimized_model_external_initializers_min_size_in_bytes",
                        "1024",
                    )
                }
            }
        }

        val epParts = ArrayList<String>(3)
        if (preferQnn && !qnnBackendPath.isNullOrBlank()) {
            val qnnAttached = runCatching {
                if (!qnnContextFilePath.isNullOrBlank() && !java.io.File(qnnContextFilePath).isFile) {
                    opts.addConfigEntry("ep.context_enable", "1")
                    opts.addConfigEntry("ep.context_file_path", qnnContextFilePath)
                    opts.addConfigEntry("ep.context_embed_mode", "1")
                }
                opts.addQnn(
                    QnnRuntimeHelper.buildProviderOptions(
                        backendPath = qnnBackendPath,
                        isHtp = qnnIsHtp,
                        performanceMode = qnnPerformanceMode,
                        enableFp16 = qnnEnableFp16,
                    )
                )
                true
            }.getOrDefault(false)
            if (qnnAttached) {
                epParts.add(if (qnnIsHtp) "QNN-HTP" else "QNN-GPU")
            }
        }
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

    /**
     * Creates a [OrtSession.RunOptions] instance. `memory.enable_memory_arena_shrinkage` must be
     * attached per-run (not on `SessionOptions`) — call with `shrinkMemoryArena = true` only on
     * idle/post-utterance runs to avoid allocation overhead inside tight AR loops.
     */
    fun createRunOptions(shrinkMemoryArena: Boolean = false): OrtSession.RunOptions =
        OrtSession.RunOptions().apply {
            if (shrinkMemoryArena) {
                addRunConfigEntry("memory.enable_memory_arena_shrinkage", "cpu:0")
            }
        }
}
