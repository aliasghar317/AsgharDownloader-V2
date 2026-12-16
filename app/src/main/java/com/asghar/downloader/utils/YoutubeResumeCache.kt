package com.asghar.downloader.utils

import org.json.JSONObject
import java.io.File

/** Private, per-task state for resuming YouTube without repeating a working route. */
object YoutubeResumeCache {
    const val INFO_FILE = ".asghar_resume.info.json"
    const val ROUTE_FILE = ".asghar_route"
    private const val INFO_ROUTE_FILE = ".asghar_info_route"

    // Signed CDN URLs can expire. Keep a margin well below their usual lifetime.
    private const val MAX_AGE_MS = 2 * 60 * 60 * 1000L
    private const val MAX_INFO_BYTES = 8 * 1024 * 1024L
    private val TEMP_SUFFIX = Regex("""\.(?:part|ytdl|temp)$""", RegexOption.IGNORE_CASE)
    private val STREAM_SUFFIX = Regex("""\.f([A-Za-z0-9-]+)\.([A-Za-z0-9]{1,8})$""", RegexOption.IGNORE_CASE)
    private val MEDIA_EXTENSIONS = setOf("mp4", "m4a", "webm", "mkv", "mp3", "opus", "ogg", "aac", "flac", "wav", "3gp", "mov")
    private val PRIVATE_KEYS = setOf("cookies", "cookie", "authorization", "proxy-authorization", "set-cookie")

    fun infoFile(workDir: File) = File(workDir, INFO_FILE)

    fun clear(workDir: File) {
        runCatching { infoFile(workDir).delete() }
        runCatching { File(workDir, "$INFO_FILE.tmp").delete() }
        runCatching { File(workDir, INFO_ROUTE_FILE).delete() }
    }

    /** Fresh extraction: invalidate the old manifest before the new route starts. */
    fun beginInfo(workDir: File, route: String, anonymous: Boolean) {
        clear(workDir)
        writeRoute(File(workDir, INFO_ROUTE_FILE), route, anonymous)
    }

    /** The empty route is the built-in set; named cookies are encoded separately from anonymous sentinels. */
    fun rememberRoute(workDir: File, route: String, anonymous: Boolean) {
        writeRoute(File(workDir, ROUTE_FILE), route, anonymous)
    }

    fun readRoute(workDir: File): String? = readRouteFile(File(workDir, ROUTE_FILE))
    fun infoRoute(workDir: File): String? = readRouteFile(File(workDir, INFO_ROUTE_FILE))

    private fun writeRoute(target: File, route: String, anonymous: Boolean) {
        val value = when {
            anonymous -> route
            route.isEmpty() -> "default"
            else -> "cookie:$route"
        }
        runCatching {
            if (target.isFile && target.readText() == value) return
            val temp = File(target.parentFile, "${target.name}.tmp")
            temp.writeText(value)
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        }
    }

    private fun readRouteFile(file: File): String? = runCatching {
        val value = file.readText().trim()
        when {
            value == "default" -> ""
            value.startsWith("cookie:") -> value.removePrefix("cookie:").takeIf { it.isNotBlank() }
            value.startsWith("__") && value.endsWith("__") -> value
            else -> null
        }
    }.getOrNull()

    /** Only a fresh, sanitized info file for this exact video and route can bypass extraction. */
    fun usable(workDir: File, videoId: String?, route: String?, now: Long = System.currentTimeMillis()): File? {
        if (videoId.isNullOrBlank() || route == null || infoRoute(workDir) != route) return null
        val file = infoFile(workDir)
        if (!file.isFile || file.length() <= 0L || file.length() > MAX_INFO_BYTES) return null
        val age = now - file.lastModified()
        if (age < 0L || age > MAX_AGE_MS) return null
        return runCatching {
            val info = JSONObject(file.readText())
            if (info.optString("id") != videoId || info.optString("webpage_url").isBlank() || hasPrivateData(info)) return null
            if (info.optBoolean("is_live") || info.optString("live_status") in setOf("is_live", "is_upcoming", "post_live")) return null
            val formats = info.optJSONArray("formats")
            val playable = playable(info) || (formats?.let { list ->
                (0 until list.length()).any { playable(list.optJSONObject(it)) }
            } ?: false)
            if (!playable) return null
            file
        }.getOrNull()
    }

    private fun playable(format: JSONObject?): Boolean {
        if (format == null || !format.optString("url").startsWith("http")) return false
        if (format.optString("ext") == "mhtml" || format.optString("protocol") == "mhtml" ||
            format.optString("format_id").startsWith("sb") || format.optString("vcodec") == "images") return false
        return format.optString("vcodec") != "none" || format.optString("acodec") != "none"
    }

    private fun hasPrivateData(value: Any?): Boolean = when (value) {
        is JSONObject -> value.keys().asSequence().any { key ->
            key.lowercase() in PRIVATE_KEYS || hasPrivateData(value.opt(key))
        }
        is org.json.JSONArray -> (0 until value.length()).any { hasPrivateData(value.opt(it)) }
        else -> false
    }

    /** Old tasks used the title as a filename; give their partials the new, stable ID name. */
    fun migrateLegacyFiles(workDir: File, videoId: String?) {
        if (videoId.isNullOrBlank()) return
        workDir.listFiles()?.filter { it.isFile && !it.name.startsWith(".") }?.forEach { file ->
            if (file.name.startsWith("$videoId.")) return@forEach
            var name = file.name
            var temporary = ""
            while (true) {
                val suffix = TEMP_SUFFIX.find(name) ?: break
                temporary = suffix.value + temporary
                name = name.substring(0, suffix.range.first)
            }
            val ext = name.substringAfterLast('.', "").lowercase()
            if (ext !in MEDIA_EXTENSIONS) return@forEach
            val stream = STREAM_SUFFIX.find(name)
            val stable = if (stream != null) "f${stream.groupValues[1]}.${stream.groupValues[2]}" else ext
            val target = File(workDir, "$videoId.$stable$temporary")
            if (target.exists()) {
                if (target.length() >= file.length()) return@forEach
                if (!target.delete()) return@forEach
            }
            runCatching { file.renameTo(target) }
        }
    }
}
