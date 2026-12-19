package com.asghar.downloader.utils

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** Device-bound, no-backup cache. Public GitHub JSON remains readable by design. */
internal object SecureSettingsCache {
    private const val ALIAS = "live_settings_cache_v1"
    private const val FILE_NAME = "live-settings-v3-cache.bin"
    private val lock = Any()

    private fun key(): SecretKey = synchronized(lock) {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore"
        ).run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(false)
                .build())
            generateKey()
        }
    }

    private fun atomic(context: Context) = AtomicFile(File(context.applicationContext.noBackupFilesDir, FILE_NAME))

    /** Any missing, invalid, device-moved or unavailable cache is treated as a cache miss. */
    fun read(context: Context): String? = synchronized(lock) {
        runCatching {
            val bytes = atomic(context).openRead().use { input ->
                val out = java.io.ByteArrayOutputStream()
                val block = ByteArray(8192)
                while (true) {
                    val n = input.read(block)
                    if (n < 0) break
                    require(out.size() + n <= SettingsEnvelope.MAX_ENVELOPE)
                    out.write(block, 0, n)
                }
                out.toByteArray()
            }
            SettingsEnvelope.decrypt(bytes, key()).toString(Charsets.UTF_8)
        }.getOrNull()
    }

    /** Writes only authenticated ciphertext. AtomicFile retains the last good cache on failure. */
    fun write(context: Context, text: String): Boolean = synchronized(lock) {
        runCatching {
            val encrypted = SettingsEnvelope.encrypt(text.toByteArray(Charsets.UTF_8), key())
            val file = atomic(context)
            val stream = file.startWrite()
            try {
                stream.write(encrypted)
                file.finishWrite(stream)
            } catch (e: Exception) {
                file.failWrite(stream)
                throw e
            }
        }.isSuccess
    }
}
