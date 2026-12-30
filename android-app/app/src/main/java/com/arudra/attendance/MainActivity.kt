package com.arudra.attendance

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.os.Bundle
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

/** Thin shell: loads the deployed web app and bridges the Keystore. The web app keeps the pair-once token in localStorage. */
class MainActivity : AppCompatActivity() {
    private lateinit var web: WebView
    private lateinit var wifi: WifiBridge
    private var askingPermission = false
    private val locationWaiting = mutableListOf<() -> Unit>()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        setContentView(web)

        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.addJavascriptInterface(KeystoreBridge(), "AndroidKeystore")
        wifi = WifiBridge(applicationContext)
        web.addJavascriptInterface(wifi, "AndroidWifi")
        web.addJavascriptInterface(FileBridge(this), "AndroidFiles")
        web.webViewClient = object : WebViewClient() {
            // Keep navigation inside the app's own origin.
            override fun shouldOverrideUrlLoading(view: WebView, request: android.webkit.WebResourceRequest): Boolean =
                !request.url.toString().startsWith(BuildConfig.APP_URL)
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onGeolocationPermissionsShowPrompt(origin: String, cb: GeolocationPermissions.Callback) {
                // The page asks as soon as it loads, while the permission dialog may still be open: answer once the person has.
                if (hasLocation() || !askingPermission) cb.invoke(origin, hasLocation(), false)
                else locationWaiting.add { cb.invoke(origin, hasLocation(), false) }
            }
            override fun onPermissionRequest(request: PermissionRequest) { request.grant(request.resources) }
        }

        // Location (geo-fence, WiFi BSSID) and camera (face check) are runtime permissions.
        // Android 12+ can ignore a request for precise location that does not also ask for approximate.
        val missing = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.CAMERA).filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            askingPermission = true
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 1)
        }
        // /app/pair is shown by the web app itself when this phone has no device token yet.
        web.loadUrl(BuildConfig.APP_URL)
    }

    /** Runs after the permission dialog closes and on return from the phone's settings, when the WiFi address may have become readable. */
    override fun onResume() {
        super.onResume()
        wifi.restart()
    }

    override fun onDestroy() {
        wifi.stop()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        askingPermission = false
        locationWaiting.forEach { it() }
        locationWaiting.clear()
    }

    /** Precise or approximate. An approximate fix is reported as not accurate enough, which tells the person what to change. */
    private fun hasLocation() = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION).any {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }
}
