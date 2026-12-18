package com.asghar.downloader.utils

import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** APK obfuscation, not secret storage: the app must carry the decryption material. */
internal object BundledCookieCipher {
    private val left = intArrayOf(49, 141, 81, 79, 249, 47, 128, 181, 146, 50, 57, 126, 70, 46, 19, 176, 251, 33, 124, 45, 213, 21, 91, 147, 99, 151, 48, 124, 61, 196, 101, 79)
    private val right = intArrayOf(62, 75, 250, 218, 45, 38, 89, 132, 39, 66, 28, 234, 123, 20, 47, 45, 65, 178, 210, 58, 20, 108, 211, 95, 57, 102, 137, 208, 99, 5, 81, 252)
    private val magic = byteArrayOf(65, 68, 67, 49)

    fun decrypt(input: ByteArray): ByteArray? = runCatching {
        require(input.size in 32..(2 * 1024 * 1024 + 32))
        require(input.copyOfRange(0, 4).contentEquals(magic))
        val key = ByteArray(32) { (left[it] xor right[it]).toByte() }
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, input.copyOfRange(4, 16)))
            cipher.updateAAD(magic)
            cipher.doFinal(input, 16, input.size - 16)
        } finally { key.fill(0) }
    }.getOrNull()
}
