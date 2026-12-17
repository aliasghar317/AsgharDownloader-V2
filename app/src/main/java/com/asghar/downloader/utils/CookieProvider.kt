package com.asghar.downloader.utils

import android.content.Context
import java.io.File

/** Selects locally usable cookies and gives each yt-dlp run its own private cache copy. */
object CookieProvider {
    private const val CACHE_DIR = "youtube-cookies"

    data class Selection(
        val source: YoutubeCookieSource,
        val name: String = "",
        val health: CookieStore.CookieHealth? = null,
        val intendedProblem: CookieStore.CookieHealth? = null,
        val intendedSource: YoutubeCookieSource = source,
        val intendedName: String = name
    ) {
        val route: String get() = if (source == YoutubeCookieSource.CUSTOM) name else ""
    }

    fun none(): Selection = Selection(YoutubeCookieSource.NONE)

    fun defaultSelection(ctx: Context): Selection {
        val default = CookieStore.defaultHealth(ctx)
        if (default.usable) return Selection(YoutubeCookieSource.DEFAULT, health = default)
        return Selection(YoutubeCookieSource.NONE, intendedProblem = if (CookieStore.isDefaultRetired(ctx)) null else default,
            intendedSource = YoutubeCookieSource.DEFAULT)
    }

    /** A saved selection is never used without a real, currently connected VPN. */
    fun forVpn(ctx: Context, vpn: Boolean): Selection = if (vpn && isVpnActive(ctx)) select(ctx) else none()

    private fun select(ctx: Context): Selection = synchronized(CookieStore.FILE_LOCK) {
        // Also migrate an obsolete default when a custom set is active; it must not
        // reappear later if that custom set is deleted. This is local, not a probe.
        val default = CookieStore.defaultHealth(ctx)
        val name = CookieStore.activeCustomNamePublic(ctx)
        if (name.isNotEmpty()) {
            val custom = CookieStore.customHealth(ctx, name)
            if (custom.usable) return@synchronized Selection(YoutubeCookieSource.CUSTOM, name, custom)
            if (default.usable) return@synchronized Selection(YoutubeCookieSource.DEFAULT, health = default,
                intendedProblem = custom, intendedSource = YoutubeCookieSource.CUSTOM, intendedName = name)
            return@synchronized Selection(YoutubeCookieSource.NONE, intendedProblem = custom,
                intendedSource = YoutubeCookieSource.CUSTOM, intendedName = name)
        }
        if (default.usable) Selection(YoutubeCookieSource.DEFAULT, health = default)
        else Selection(YoutubeCookieSource.NONE, intendedProblem = if (CookieStore.isDefaultRetired(ctx)) null else default,
            intendedSource = YoutubeCookieSource.DEFAULT)
    }

    fun open(ctx: Context, selection: Selection): Run? = synchronized(CookieStore.FILE_LOCK) {
        if (selection.source == YoutubeCookieSource.NONE || !isVpnActive(ctx)) return@synchronized null
        val source = CookieStore.sourceFile(ctx, selection.source, selection.name) ?: return@synchronized null
        val original = runCatching { source.readBytes() }.getOrNull() ?: return@synchronized null
        val validation = YoutubeCookieFormat.validate(original.toString(Charsets.UTF_8))
        if (!validation.usable) return@synchronized null
        val directory = File(ctx.cacheDir, CACHE_DIR)
        if (!directory.isDirectory && !directory.mkdirs()) return@synchronized null
        val temporary = runCatching { File.createTempFile("cookies-", ".txt", directory) }.getOrNull() ?: return@synchronized null
        try {
            temporary.setReadable(true, true)
            temporary.setWritable(true, true)
            temporary.writeText(validation.normalized, Charsets.UTF_8)
            Run(ctx.applicationContext, selection, original, temporary, temporary.readBytes())
        } catch (_: Exception) {
            temporary.delete()
            null
        }
    }

    class Run internal constructor(
        private val context: Context,
        val selection: Selection,
        private val original: ByteArray,
        val file: File,
        private val initial: ByteArray
    ) {
        fun commitIfChanged(): Boolean {
            if (selection.source != YoutubeCookieSource.CUSTOM) return false
            val updated = runCatching { file.readBytes() }.getOrNull() ?: return false
            if (updated.contentEquals(initial)) return false
            return CookieStore.commitCustomIfUnchanged(context, selection.name, original, updated)
        }

        /** A route can clear LOGIN_INFO; retry a distinct client from the original private snapshot. */
        fun restore(): Boolean = runCatching {
            file.writeBytes(initial)
            true
        }.getOrDefault(false)

        fun close() {
            if (file.exists()) file.delete()
        }
    }
}
