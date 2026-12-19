package com.asghar.downloader.utils

import com.asghar.downloader.BuildConfig
import org.json.JSONObject

/** Conceals built-in fallback strings from casual APK inspection; not a security boundary. */
internal object UiTextDefaults {
    private val payload = BuildConfig.UI_DEFAULTS_HEX

    private val values: Map<String, String> by lazy {
        runCatching {
            val bytes = payload.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            val plain = ResourceCodec.decrypt(bytes) ?: return@runCatching emptyMap()
            val json = JSONObject(plain.toString(Charsets.UTF_8))
            val result = mutableMapOf<String, String>()
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = json.opt(key) as? String
                if (!value.isNullOrBlank()) result[key] = value
            }
            result.toMap()
        }.getOrDefault(emptyMap())
    }

    fun get(key: String): String = values[key].orEmpty()
}
