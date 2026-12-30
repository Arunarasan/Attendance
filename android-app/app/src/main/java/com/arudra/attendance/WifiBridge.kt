package com.arudra.attendance

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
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

    private var registered = false

    /**
     * (Re)starts listening. Android decides whether to reveal the BSSID when the callback is registered, so one registered
     * before the location permission was granted keeps getting a hidden address and must be registered again.
     */
    @Synchronized
    fun restart() {
        stop()
        try {
            val req = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
            cm.registerNetworkCallback(req, callback)
            registered = true
        } catch (e: Exception) {
            // bssid() falls back to the direct read.
            Log.w("WifiBridge", "Cannot listen for WiFi changes", e)
        }
    }

    @Synchronized
    fun stop() {
        if (registered) {
            try { cm.unregisterNetworkCallback(callback) } catch (e: Exception) { Log.w("WifiBridge", "Cannot stop listening", e) }
            registered = false
        }
        cached = ""
    }

    /**
     * True when the phone's internet traffic really goes through WiFi. A phone can be joined to the office WiFi yet use mobile
     * data (WiFi without internet) or a VPN; its public IP then says nothing about the office.
     */
    @JavascriptInterface
    fun internetViaWifi(): Boolean = try {
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    } catch (e: Exception) {
        false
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
