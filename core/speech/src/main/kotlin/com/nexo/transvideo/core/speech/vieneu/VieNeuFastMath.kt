package com.nexo.transvideo.core.speech.vieneu

import com.nexo.transvideo.nativebridge.NativeNexoBridge

/**
 * Accelerated vector/matrix helpers for VieNeu Turbo sampling & EOS checks.
 * Uses native ARM NEON (`libnexo_tts.so`) when loaded, with a 4-way loop-unrolled Kotlin fallback
 * that stays bit-equivalent for JVM tests and devices without the native helper library.
 */
object VieNeuFastMath {

    fun dotProductUnrolled(
        a: FloatArray,
        aOffset: Int,
        b: FloatArray,
        bOffset: Int,
        length: Int,
    ): Float {
        var d0 = 0f
        var d1 = 0f
        var d2 = 0f
        var d3 = 0f
        var i = 0
        val unrollEnd = length - 3
        while (i < unrollEnd) {
            d0 += a[aOffset + i] * b[bOffset + i]
            d1 += a[aOffset + i + 1] * b[bOffset + i + 1]
            d2 += a[aOffset + i + 2] * b[bOffset + i + 2]
            d3 += a[aOffset + i + 3] * b[bOffset + i + 3]
            i += 4
        }
        var sum = (d0 + d1) + (d2 + d3)
        while (i < length) {
            sum += a[aOffset + i] * b[bOffset + i]
            i++
        }
        return sum
    }

    fun matVecDot(
        weights: FloatArray,
        baseOffset: Int,
        vec: FloatArray,
        rows: Int,
        cols: Int,
        out: FloatArray,
        useNative: Boolean = true,
    ) {
        if (useNative && NativeNexoBridge.isLoaded()) {
            val ok = runCatching {
                NativeNexoBridge.nativeMatVecFloat(weights, baseOffset, vec, rows, cols, out)
            }.getOrDefault(false)
            if (ok) return
        }
        for (r in 0 until rows) {
            out[r] = dotProductUnrolled(weights, baseOffset + r * cols, vec, 0, cols)
        }
    }

    /**
     * Checks whether [eosId] strictly wins argmax over `[0, vocabSize)` (breaking ties toward
     * the lower index, matching standard argmax scans). Scores [eosId] first and returns `false`
     * immediately on the first higher-scoring token.
     */
    fun isEosSpeech(
        textEmb: FloatArray,
        slot0: FloatArray,
        vocabSize: Int,
        hiddenSize: Int,
        eosId: Int,
        useNative: Boolean = true,
    ): Boolean {
        if (vocabSize <= 0 || hiddenSize <= 0 || eosId !in 0 until vocabSize) return false
        if (useNative && NativeNexoBridge.isLoaded()) {
            val nativeRes = runCatching {
                NativeNexoBridge.nativeIsEosSpeech(textEmb, slot0, vocabSize, hiddenSize, eosId)
            }.getOrDefault(-1)
            if (nativeRes == 0) return false
            if (nativeRes == 1) return true
        }

        val eosScore = dotProductUnrolled(textEmb, eosId * hiddenSize, slot0, 0, hiddenSize)
        for (v in 0 until vocabSize) {
            if (v == eosId) continue
            val score = dotProductUnrolled(textEmb, v * hiddenSize, slot0, 0, hiddenSize)
            if (score > eosScore || (score == eosScore && v < eosId)) {
                return false
            }
        }
        return true
    }
}

/**
 * Bounded LRU cache storing precomputed voice-level embeddings (e.g., speaker anchor + embedded
 * reference frames) so repeated subtitle lines for the same speaker skip redundant projection work.
 */
class VoicePrefixCache<K : Any, V : Any>(
    private val maxEntries: Int = 8,
) {
    private val map = object : LinkedHashMap<K, V>(maxEntries.coerceAtLeast(1), 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean =
            size > maxEntries.coerceAtLeast(1)
    }

    @Synchronized
    fun get(key: K): V? = map[key]

    @Synchronized
    fun getOrPut(key: K, factory: () -> V): V {
        map[key]?.let { return it }
        return factory().also { map[key] = it }
    }

    @Synchronized
    fun size(): Int = map.size

    @Synchronized
    fun clear() {
        map.clear()
    }
}
