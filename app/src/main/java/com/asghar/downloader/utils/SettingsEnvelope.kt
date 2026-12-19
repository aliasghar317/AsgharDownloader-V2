package com.asghar.downloader.utils

import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Authenticated local cache envelope. The key is provided by the platform keystore. */
internal object SettingsEnvelope {
    private val magic = byteArrayOf(65, 83, 67, 49) // ASC1
    private const val NONCE_BYTES = 12
    private const val TAG_BYTES = 16
    const val MAX_PLAINTEXT = 131_072
    const val MAX_ENVELOPE = MAX_PLAINTEXT + 4 + NONCE_BYTES + TAG_BYTES

    fun encrypt(plain: ByteArray, key: SecretKey): ByteArray {
        require(plain.isNotEmpty() && plain.size <= MAX_PLAINTEXT)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        // Let the Android Keystore provider generate its required random nonce.
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        require(iv.size == NONCE_BYTES)
        cipher.updateAAD(magic)
        return magic + iv + cipher.doFinal(plain)
    }

    fun decrypt(encoded: ByteArray, key: SecretKey): ByteArray {
        require(encoded.size in (4 + NONCE_BYTES + TAG_BYTES + 1)..MAX_ENVELOPE)
        require(encoded.copyOfRange(0, 4).contentEquals(magic))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, encoded.copyOfRange(4, 4 + NONCE_BYTES)))
        cipher.updateAAD(magic)
        return cipher.doFinal(encoded, 4 + NONCE_BYTES, encoded.size - 4 - NONCE_BYTES)
    }
}
