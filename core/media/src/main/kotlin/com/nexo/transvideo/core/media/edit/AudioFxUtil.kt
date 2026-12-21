package com.nexo.transvideo.core.media.edit

import kotlin.math.sin

/**
 * Lightweight stereo PCM audio FX presets applied consistently to extracted/overlay audio
 * in both live preview and Media3 WAV export.
 */
object AudioFxUtil {

    val PRESETS: List<Pair<String, String>> = listOf(
        "NONE" to "Gốc",
        "BASS_BOOST" to "Tăng Bass",
        "TREBLE" to "Sáng giọng",
        "WARM" to "Ấm áp",
        "RADIO" to "Radio",
        "ECHO_LIGHT" to "Vang nhẹ",
    )

    fun applyInPlace(
        pcmStereo: FloatArray,
        sampleRate: Int,
        preset: String,
    ) {
        val mode = preset.uppercase()
        if (mode == "NONE" || mode.isBlank() || pcmStereo.size < 2) return
        val frames = pcmStereo.size / 2
        when (mode) {
            "BASS_BOOST" -> {
                val alpha = 0.08f
                var lpL = 0f
                var lpR = 0f
                for (i in 0 until frames) {
                    val idx = i * 2
                    lpL += alpha * (pcmStereo[idx] - lpL)
                    lpR += alpha * (pcmStereo[idx + 1] - lpR)
                    pcmStereo[idx] = (pcmStereo[idx] + lpL * 0.85f).coerceIn(-1f, 1f)
                    pcmStereo[idx + 1] = (pcmStereo[idx + 1] + lpR * 0.85f).coerceIn(-1f, 1f)
                }
            }
            "TREBLE" -> {
                val alpha = 0.22f
                var lpL = 0f
                var lpR = 0f
                for (i in 0 until frames) {
                    val idx = i * 2
                    lpL += alpha * (pcmStereo[idx] - lpL)
                    lpR += alpha * (pcmStereo[idx + 1] - lpR)
                    val hpL = pcmStereo[idx] - lpL
                    val hpR = pcmStereo[idx + 1] - lpR
                    pcmStereo[idx] = (pcmStereo[idx] + hpL * 0.9f).coerceIn(-1f, 1f)
                    pcmStereo[idx + 1] = (pcmStereo[idx + 1] + hpR * 0.9f).coerceIn(-1f, 1f)
                }
            }
            "WARM" -> {
                val alpha = 0.28f
                var lpL = 0f
                var lpR = 0f
                for (i in 0 until frames) {
                    val idx = i * 2
                    lpL += alpha * (pcmStereo[idx] - lpL)
                    lpR += alpha * (pcmStereo[idx + 1] - lpR)
                    pcmStereo[idx] = (lpL * 1.12f).coerceIn(-1f, 1f)
                    pcmStereo[idx + 1] = (lpR * 1.12f).coerceIn(-1f, 1f)
                }
            }
            "RADIO" -> {
                val hpAlpha = 0.14f
                val lpAlpha = 0.35f
                var prevLpL = 0f
                var prevLpR = 0f
                var bandL = 0f
                var bandR = 0f
                for (i in 0 until frames) {
                    val idx = i * 2
                    val xL = pcmStereo[idx]
                    val xR = pcmStereo[idx + 1]
                    prevLpL += hpAlpha * (xL - prevLpL)
                    prevLpR += hpAlpha * (xR - prevLpR)
                    val hpL = xL - prevLpL
                    val hpR = xR - prevLpR
                    bandL += lpAlpha * (hpL - bandL)
                    bandR += lpAlpha * (hpR - bandR)
                    pcmStereo[idx] = (bandL * 1.65f).coerceIn(-1f, 1f)
                    pcmStereo[idx + 1] = (bandR * 1.65f).coerceIn(-1f, 1f)
                }
            }
            "ECHO_LIGHT" -> {
                val delayFrames = (sampleRate * 0.18f).toInt().coerceIn(64, sampleRate)
                val feedback = 0.30f
                for (i in delayFrames until frames) {
                    val cur = i * 2
                    val prev = (i - delayFrames) * 2
                    pcmStereo[cur] = (pcmStereo[cur] + pcmStereo[prev] * feedback).coerceIn(-1f, 1f)
                    pcmStereo[cur + 1] = (pcmStereo[cur + 1] + pcmStereo[prev + 1] * feedback).coerceIn(-1f, 1f)
                }
            }
            else -> {
                // Unknown preset: subtle soft limiter check only
                if (mode.startsWith("VIB")) {
                    for (i in 0 until frames) {
                        val mod = 0.85f + 0.15f * sin(i * 0.002f)
                        pcmStereo[i * 2] = (pcmStereo[i * 2] * mod).coerceIn(-1f, 1f)
                        pcmStereo[i * 2 + 1] = (pcmStereo[i * 2 + 1] * mod).coerceIn(-1f, 1f)
                    }
                }
            }
        }
    }
}
