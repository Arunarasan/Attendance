package com.arudra.attendance

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.webkit.JavascriptInterface

/**
 * Exposed as window.AndroidWifi. Returns the connected access point's BSSID, which the server compares with the
 * office list. Needs the location permission AND the phone's Location switch on (Android hides the BSSID otherwise);
 * returns "" when it cannot be read. On Android 12+ WifiManager.connectionInfo is redacted, so the BSSID is taken
 * from a network callback registered with FLAG_INCLUDE_LOCATION_INFO.
 */
class WifiBridge(context: Context) {
    private val app = context.applicationContext
    private val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    @Volatile private var cached: String = ""

    private val callback: ConnectivityManager.NetworkCallback =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    cached = valid((caps.transportInfo as? WifiInfo)?.bssid)
                }
                override fun onLost(network: Network) { cached = "" }
            }
        } else {
            object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    @Suppress("DEPRECATION")
                    cached = valid(wifiManager()?.connectionInfo?.bssid)
                }
                override fun onLost(network: Network) { cached = "" }
            }
        }

    init {
        try {
            val req = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
            cm.registerNetworkCallback(req, callback)
        } catch (e: Exception) {
            // Falls back to the direct read in bssid().
        }
    }

    private fun wifiManager() = app.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    /** Android reports these placeholders when it is hiding the real address. */
    private fun valid(b: String?): String =
        if (b.isNullOrBlank() || b == "02:00:00:00:00:00" || b == "00:00:00:00:00:00") "" else b.lowercase()

    @Suppress("DEPRECATION")
    @JavascriptInterface
    fun bssid(): String {
        if (cached.isNotEmpty()) return cached
        return try {
            val direct = valid(wifiManager()?.connectionInfo?.bssid)
            if (direct.isNotEmpty()) return direct
            val net = cm.activeNetwork ?: return ""
            valid((cm.getNetworkCapabilities(net)?.transportInfo as? WifiInfo)?.bssid)
        } catch (e: Exception) {
            ""
        }
    }

    /** Why the BSSID may be empty, for the web app to show: "ok", "no-permission", "location-off" or "not-on-wifi". */
    @JavascriptInterface
    fun status(): String {
        if (bssid().isNotEmpty()) return "ok"
        val granted = app.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!granted) return "no-permission"
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && !lm.isLocationEnabled) return "location-off"
        return "not-on-wifi"
    }
}
