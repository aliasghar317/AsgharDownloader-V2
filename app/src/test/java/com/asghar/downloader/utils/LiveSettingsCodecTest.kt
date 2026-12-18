package com.asghar.downloader.utils

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LiveSettingsCodecTest {
    private val valid = """{"schema_version":2,"screens":{"home":{"download":{"text":"Save video","size_sp":18,"move_x_dp":2,"move_y_dp":-3}},"downloads":{"title":{"text":"My downloads"}}},"messages":{"greeting":"Hello"},"app_options":{"quality_choices":["720p"]}}"""

    @Test fun translatesNewSchemaWithoutDuplicatingText() {
        val value = LiveSettingsCodec.parse(valid)!!
        assertEquals("Save video", value.getJSONObject("labels").getString("download"))
        assertEquals("My downloads", value.getJSONObject("downloads").getJSONObject("labels").getString("title"))
        assertEquals(18, value.getJSONObject("screen_styles").getJSONObject("home").getJSONObject("download").getInt("size_sp"))
        assertEquals("720p", value.getJSONArray("qualities").getString(0))
    }

    @Test fun rejectsWrongSchemaAndMalformedHome() {
        assertNull(LiveSettingsCodec.parse("{}"))
        assertNull(LiveSettingsCodec.parse("not json"))
        assertNull(LiveSettingsCodec.parse("""{"schema_version":1,"screens":{"home":{}}}"""))
        assertNull(LiveSettingsCodec.parse("""{"schema_version":2,"screens":{"home":{"download":"bad"}}}"""))
        assertNull(LiveSettingsCodec.parse("""{"schema_version":2,"screens":{"home":{},"downloads":"wrong type"}}"""))
        assertNull(LiveSettingsCodec.parse("""{"schema_version":2,"screens":{"home":{"download":{"text":"go","size_sp":"huge"}}}}"""))
    }

    @Test fun stableMessageIdsUseReadableNames() {
        val id = LiveMessageIds.id("No valid video link was found in the share.")
        assertNotNull(id)
        assertFalse(id!!.contains(' '))
        assertNull(LiveMessageIds.id("user provided arbitrary link"))
    }
    @Test fun repositoryConfigParsesAndAcceptsTextAndStyleChanges() {
        val path = System.getProperty("liveSettingsFile") ?: error("Missing live settings test path")
        val original = JSONObject(java.io.File(path).readText(Charsets.UTF_8))
        val download = original.getJSONObject("screens").getJSONObject("home").getJSONObject("download")
        download.put("text", "Test download")
        download.put("size_sp", 19)
        download.put("move_x_dp", -4)
        download.put("move_y_dp", 3)
        val parsed = LiveSettingsCodec.parse(original.toString())!!
        assertEquals("Test download", parsed.getJSONObject("labels").getString("download"))
        val style = parsed.getJSONObject("screen_styles").getJSONObject("home").getJSONObject("download")
        assertEquals(19, style.getInt("size_sp"))
        assertEquals(-4, style.getInt("move_x_dp"))
        assertEquals(3, style.getInt("move_y_dp"))
        val updateStyle = parsed.getJSONObject("screen_styles").getJSONObject("home").getJSONObject("update")
        assertEquals(0.0, updateStyle.getDouble("move_x_dp"), 0.001)
        assertEquals(0.5, updateStyle.getDouble("move_y_dp"), 0.001)
        val cookiesStyle = parsed.getJSONObject("screen_styles").getJSONObject("home").getJSONObject("cookies_subtitle")
        assertEquals(-1.5, cookiesStyle.getDouble("move_x_dp"), 0.001)
        assertEquals(0.0, cookiesStyle.getDouble("move_y_dp"), 0.001)
        assertFalse(parsed.getJSONObject("ytdlp").getBoolean("show_build"))
    }
}
