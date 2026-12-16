package com.asghar.downloader.utils

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import org.json.JSONObject
import java.io.File

/** Selects a real transport and passes it to yt-dlp's separate Python process. */
object YoutubeNetworkRoute {
    const val FILE = ".asghar_network"

    data class Route(val network: Network, val transport: String)

    private fun transport(cap: NetworkCapabilities): String? = when {
        cap.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> null
        cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
        cap.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
        cap.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
        else -> null
    }

    private fun candidate(cm: ConnectivityManager, network: Network): Route? {
        val cap = cm.getNetworkCapabilities(network) ?: return null
        if (!cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return null
        val kind = transport(cap) ?: return null
        return Route(network, kind)
    }

    /** A VPN is never selected. Prefer the currently active physical network, then validated Wi-Fi/mobile. */
    fun select(context: Context): Route? = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        cm.activeNetwork?.let { candidate(cm, it) }?.let { return it }
        val candidates = cm.allNetworks.distinct().mapNotNull { network ->
            candidate(cm, network)?.let { route ->
                val cap = cm.getNetworkCapabilities(network)
                val validated = cap?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
                val order = when (route.transport) { "wifi" -> 0; "ethernet" -> 1; else -> 2 }
                Triple(route, validated, order)
            }
        }
        candidates.sortedWith(compareByDescending<Triple<Route, Boolean, Int>> { it.second }.thenBy { it.third })
            .firstOrNull()?.first
    }.getOrNull()

    /** The file is per task so concurrent downloads never overwrite each other's route. */
    fun prepare(workDir: File, route: Route?): Boolean = runCatching {
        val file = File(workDir, FILE)
        if (route == null) {
            if (!file.exists() || file.delete()) return@runCatching true
            // If an old route cannot be deleted, overwrite it so the child cannot reuse it.
            return@runCatching write(file, JSONObject().put("mode", "default"))
        }
        workDir.mkdirs()
        val handle = route.network.getNetworkHandle()
        if (handle <= 0L) return@runCatching false
        val json = JSONObject().put("mode", "physical").put("handle", handle).put("transport", route.transport)
        write(file, json)
    }.getOrDefault(false)

    private fun write(file: File, json: JSONObject): Boolean {
        val temporary = File(file.parentFile, "$FILE.tmp")
        temporary.writeText(json.toString())
        if (!temporary.renameTo(file)) {
            temporary.copyTo(file, overwrite = true)
            temporary.delete()
        }
        return file.isFile
    }
}
