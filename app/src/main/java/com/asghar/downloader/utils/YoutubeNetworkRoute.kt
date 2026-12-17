package com.asghar.downloader.utils

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import org.json.JSONObject
import java.io.File

/** A VPN transport plus Android evidence; an inactive network's INTERNET flag alone is not enough. */
internal fun connectedVpnNetwork(vpnTransport: Boolean, validated: Boolean, internet: Boolean, interfaceName: String?,
                                 active: Boolean = false): Boolean =
    vpnTransport && (validated || !interfaceName.isNullOrBlank() || (active && internet))

/** Synchronous VPN detection. A cached intent hint must not decide a YouTube download. */
fun isVpnActive(context: Context): Boolean {
    return try {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val activeNetwork = runCatching { cm.activeNetwork }.getOrNull()
        val active = runCatching { activeNetwork?.let { cm.getNetworkCapabilities(it) } }.getOrNull()
        if (active?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) {
            val interfaceName = runCatching { activeNetwork?.let { cm.getLinkProperties(it)?.interfaceName } }.getOrNull()
            if (connectedVpnNetwork(true, active.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                    active.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET), interfaceName, active = true)) return true
        }
        // A configured VPN app alone is not a connection. For a non-default VPN network,
        // require an actual interface or validation; INTERNET alone can be a stale capability.
        val networks = runCatching { cm.allNetworks }.getOrNull() ?: return false
        networks.any { network ->
            val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull() ?: return@any false
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@any false
            val interfaceName = runCatching { cm.getLinkProperties(network)?.interfaceName }.getOrNull()
            connectedVpnNetwork(true, caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET), interfaceName)
        }
    } catch (e: Exception) {
        Log.w("YoutubeNetworkRoute", "Could not detect VPN state", e)
        false
    }
}

/** Optional per-task physical routing for VPN cookie passes; direct downloads keep Android default. */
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

    /** An explicit Android proxy is part of the default route (some VPNs use one). */
    fun defaultProxy(context: Context): String? = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        val proxy = cm.activeNetwork?.let { cm.getLinkProperties(it)?.httpProxy } ?: return null
        val host = proxy.host?.takeIf { it.isNotBlank() } ?: return null
        if (proxy.port !in 1..65535) return null
        val address = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
        "http://$address:${proxy.port}"
    }.getOrNull()

    /** Primary when a VPN is connected; never select the VPN. Prefer active physical, then validated Wi-Fi/mobile. */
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
