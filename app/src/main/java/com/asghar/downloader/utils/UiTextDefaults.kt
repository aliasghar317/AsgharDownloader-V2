package com.asghar.downloader.utils

import org.json.JSONObject

/** Conceals built-in fallback strings from casual APK inspection; not a security boundary. */
internal object UiTextDefaults {
    private val payload =
        "41444331001fb24fafc879bb53d38b7805238594e44fccf7de083433a3f2c8bcc566eaea0867310bf4c32cbf52c3c3701927fc03a7fb97" +
        "c5949050289be5a254ea694f7be18ab54a0cf20dbc5ac126fb8b9677b5e291752fd6b1d47ba2cfbe451a8d86f5296c79fac47ee705fa57" +
        "2d80188bd9dd1503790658880219b7ad95b04a03c5883b33ef5857a43b919bcb0dbc05bbedefb2ed831b6b33859bffeea0930554633209" +
        "819cf8250128e97d9a41a06d6e26abdcc4f07ad0e503c375cc0e5bd8e5a25c8b9780a75388dd5e82686c119394e9ad6e2b2b23163293e1" +
        "a27e53bf1cd85dca6fb9cbbdfeeb3099932816b8854c5a2152f285c14df9804e2d083167a9ffb3f10c3c06424f885a10a9e17b620e78ad" +
        "515a1f4f4ac571296277ef4b655e23df385169b9de0b9f149857909762365c2d0110cf8c0f12fadfa239217c493aa832da9c1966be0e94" +
        "d1621b42795ceb44d8e42ee50897e52f29e5dde4e3f5bd9b1e1bf16bb611b5d27424b93798676cdf8557"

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
