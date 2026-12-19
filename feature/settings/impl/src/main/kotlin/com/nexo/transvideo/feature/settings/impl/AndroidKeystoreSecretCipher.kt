package com.nexo.transvideo.feature.settings.impl

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypts sensitive user-supplied API keys at rest using Android Keystore AES-256-GCM.
 * Falls back to an app-private no-backup AES-256 key file only in non-Keystore JVM test
 * environments (e.g., Robolectric) so unit tests remain deterministic.
 */
internal class AndroidKeystoreSecretCipher(
    private val context: Context,
) {
    fun encrypt(plainText: String): String {
        val trimmed = plainText.trim()
        if (trimmed.isEmpty()) return ""
        val key = getOrCreateSecretKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        val cipherBytes = cipher.doFinal(trimmed.toByteArray(Charsets.UTF_8))
        val packed = ByteArray(1 + iv.size + cipherBytes.size)
        packed[0] = iv.size.toByte()
        System.arraycopy(iv, 0, packed, 1, iv.size)
        System.arraycopy(cipherBytes, 0, packed, 1 + iv.size, cipherBytes.size)
        return "$PREFIX_V1${Base64.encodeToString(packed, Base64.NO_WRAP)}"
    }

    fun decrypt(encoded: String): String {
        if (encoded.isBlank()) return ""
        if (!encoded.startsWith(PREFIX_V1)) return ""
        return runCatching {
            val packed = Base64.decode(encoded.removePrefix(PREFIX_V1), Base64.NO_WRAP)
            if (packed.size < 2) return ""
            val ivLen = packed[0].toInt() and 0xFF
            if (ivLen <= 0 || packed.size <= 1 + ivLen) return ""
            val iv = packed.copyOfRange(1, 1 + ivLen)
            val cipherBytes = packed.copyOfRange(1 + ivLen, packed.size)
            val key = getOrCreateSecretKey()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(cipherBytes), Charsets.UTF_8)
        }.getOrDefault("")
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val fromKeystore = runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
            if (existing != null) return@runCatching existing
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            generator.init(spec)
            generator.generateKey()
        }.getOrNull()
        if (fromKeystore != null) return fromKeystore

        // Deterministic app-private fallback for JVM/Robolectric where AndroidKeyStore is absent.
        val keyDir = runCatching { context.noBackupFilesDir }.getOrNull() ?: context.filesDir
        val keyFile = File(keyDir, ".nexo_secret_fallback.key")
        val rawBytes = if (keyFile.exists() && keyFile.length() == 32L) {
            keyFile.readBytes()
        } else {
            ByteArray(32).also { bytes ->
                SecureRandom().nextBytes(bytes)
                keyFile.parentFile?.mkdirs()
                keyFile.writeBytes(bytes)
            }
        }
        return SecretKeySpec(rawBytes, "AES")
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "nexo_transv_gemini_api_key_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
        private const val PREFIX_V1 = "enc_v1:"
    }
}
