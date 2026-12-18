package com.asghar.downloader.utils

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class BundledCookieCipherTest {
    private fun hex(s: String): ByteArray = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    @Test fun bundledAssetDecryptsInTheSameCodeUsedByTheApp() {
        val files = listOf(File("src/main/assets/cookies/default_youtube_cookies.bin"),
            File("app/src/main/assets/cookies/default_youtube_cookies.bin"))
        val asset = files.firstOrNull { it.isFile } ?: error("Bundled cookie asset missing")
        val plain = BundledCookieCipher.decrypt(asset.readBytes()) ?: error("Bundled asset could not be decrypted")
        assertTrue(plain.toString(Charsets.UTF_8).startsWith("# Netscape HTTP Cookie File"))
    }
    @Test fun decryptsCompatibleAesGcmVectorAndRejectsChanges() {
        val fixture = hex("41444331000000000000000000000000c93b894be73c13aadb4f37019daa29a8d4a48fd5ef6f8b568b735d0a3e40a9721d0bac4137763e2d")
        assertEquals("fixture, no real cookies", BundledCookieCipher.decrypt(fixture)?.toString(Charsets.UTF_8))
        val broken = fixture.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        assertNull(BundledCookieCipher.decrypt(broken))
        assertNull(BundledCookieCipher.decrypt(byteArrayOf(1, 2, 3)))
    }
}
