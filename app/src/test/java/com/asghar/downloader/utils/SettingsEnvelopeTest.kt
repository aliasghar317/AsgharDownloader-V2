package com.asghar.downloader.utils

import org.junit.Assert.*
import org.junit.Test
import javax.crypto.spec.SecretKeySpec

class SettingsEnvelopeTest {
    private val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")

    @Test fun roundTripUsesDifferentNoncesAndDoesNotExposePlaintext() {
        val plain = "{\"text\":\"Sample welcome and credit\"}".toByteArray(Charsets.UTF_8)
        val first = SettingsEnvelope.encrypt(plain, key)
        val second = SettingsEnvelope.encrypt(plain, key)
        assertFalse(first.contentEquals(second))
        assertFalse(first.toString(Charsets.ISO_8859_1).contains("Sample welcome"))
        assertArrayEquals(plain, SettingsEnvelope.decrypt(first, key))
        assertArrayEquals(plain, SettingsEnvelope.decrypt(second, key))
    }

    @Test fun rejectsTamperingWrongKeyAndTruncation() {
        val enc = SettingsEnvelope.encrypt("valid settings".toByteArray(), key)
        val tampered = enc.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        assertTrue(runCatching { SettingsEnvelope.decrypt(tampered, key) }.isFailure)
        assertTrue(runCatching { SettingsEnvelope.decrypt(enc, SecretKeySpec(ByteArray(32) { 7 }, "AES")) }.isFailure)
        assertTrue(runCatching { SettingsEnvelope.decrypt(enc.copyOf(8), key) }.isFailure)
    }

    @Test fun respectsSizeLimits() {
        assertTrue(runCatching { SettingsEnvelope.encrypt(byteArrayOf(), key) }.isFailure)
        assertTrue(runCatching { SettingsEnvelope.encrypt(ByteArray(SettingsEnvelope.MAX_PLAINTEXT + 1), key) }.isFailure)
        val largest = ByteArray(SettingsEnvelope.MAX_PLAINTEXT) { 42 }
        assertArrayEquals(largest, SettingsEnvelope.decrypt(SettingsEnvelope.encrypt(largest, key), key))
    }
}
