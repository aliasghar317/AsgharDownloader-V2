package com.asghar.downloader.utils

import org.json.JSONObject

internal object LiveSettingsCodec {
    /** Remote text wins when present and valid; missing/invalid text uses the supplied default. */
    fun screenText(settings: JSONObject, screen: String, key: String, fallback: String): String {
        val raw = settings.optJSONObject("screen_styles")?.optJSONObject(screen)?.opt(key)
        val value = if (raw is JSONObject) raw.opt("text") as? String else raw as? String
        return value?.takeIf { it.isNotBlank() && it.length <= 240 } ?: fallback
    }

    /** Translate only the new public schema to the existing private API used by screens. */
    fun parse(text: String): JSONObject? = runCatching {
        val source = JSONObject(text)
        if (source.opt("schema_version") != 2) return@runCatching null
        val screens = source.optJSONObject("screens") ?: return@runCatching null
        val home = screens.optJSONObject("home") ?: return@runCatching null
        val groupNames = screens.keys()
        while (groupNames.hasNext()) {
            val group = screens.optJSONObject(groupNames.next()) ?: return@runCatching null
            val entryNames = group.keys()
            while (entryNames.hasNext()) {
                when (val entry = group.opt(entryNames.next())) {
                    is String -> if (entry.isBlank() || entry.length > 240) return@runCatching null
                    is JSONObject -> {
                        val content = entry.opt("text") as? String ?: return@runCatching null
                        if (content.isBlank() || content.length > 240) return@runCatching null
                        for (key in listOf("size_sp", "move_x_dp", "move_y_dp")) {
                            if (entry.has(key) && !entry.isNull(key) && entry.opt(key) !is Number) return@runCatching null
                        }
                    }
                    else -> return@runCatching null
                }
            }
        }
        for (key in listOf("messages", "links", "announcements", "app_options")) {
            if (source.has(key) && source.optJSONObject(key) == null) return@runCatching null
        }
        val messages = source.optJSONObject("messages")
        messages?.keys()?.let { ids ->
            while (ids.hasNext()) {
                val value = messages.opt(ids.next()) as? String ?: return@runCatching null
                if (value.isBlank() || value.length > 240) return@runCatching null
            }
        }
        val labels = JSONObject()
        val keys = home.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val item = home.optJSONObject(key) ?: return@runCatching null
            val value = item.opt("text") as? String ?: return@runCatching null
            labels.put(key, value)
        }
        val options = source.optJSONObject("app_options") ?: JSONObject()
        val output = JSONObject().put("schema_version", 2).put("labels", labels)
        fun obj(name: String): JSONObject {
            val raw = screens.optJSONObject(name) ?: return JSONObject()
            val result = JSONObject()
            val entries = raw.keys()
            while (entries.hasNext()) {
                val key = entries.next()
                val value = raw.opt(key)
                if (value is JSONObject) {
                    (value.opt("text") as? String)?.let { result.put(key, it) }
                } else if (value is String) result.put(key, value)
            }
            return result
        }
        val downloads = JSONObject().put("labels", obj("downloads")).put("status", obj("download_status"))
        options.optJSONObject("downloads_parts")?.let { downloads.put("parts", it) }
        options.optJSONObject("downloads_show")?.let { downloads.put("show", it) }
        output.put("downloads", downloads).put("folders", JSONObject().put("labels", obj("folders")))
        val cookies = JSONObject().put("labels", obj("cookies"))
        source.optJSONArray("cookie_instructions")?.let { cookies.put("steps", it) }
        output.put("cookies", cookies).put("dialogs", JSONObject().put("labels", obj("dialogs")))
        val player = options.optJSONObject("player") ?: JSONObject()
        player.put("labels", obj("player")); output.put("player", player)
        source.optJSONObject("messages")?.let { output.put("messages", it) }
        source.optJSONObject("links")?.let { output.put("links", it) }
        val announcements = source.optJSONObject("announcements")
        announcements?.optJSONObject("message")?.let { output.put("message", it) }
        announcements?.optJSONObject("popup")?.let { output.put("popup", it) }
        options.optJSONArray("home_sections")?.let { output.put("sections", it) }
        options.optJSONArray("quality_choices")?.let { output.put("qualities", it) }
        options.opt("theme")?.let { output.put("theme", it) }
        options.optJSONObject("features")?.let { output.put("features", it) }
        options.optJSONObject("ytdlp")?.let { output.put("ytdlp", it) }
        output.put("screen_styles", screens)
        source.optJSONObject("dynamic_layouts")?.let { output.put("dynamic_layouts", it) }
        output
    }.getOrNull()

}
