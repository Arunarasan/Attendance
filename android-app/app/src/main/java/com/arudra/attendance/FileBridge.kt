package com.arudra.attendance

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.util.Base64
import android.webkit.JavascriptInterface
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

/**
 * Exposed as window.AndroidFiles. A web view cannot save files the page makes, so the page hands over the bytes and the
 * system "Save" screen lets the user choose where they go. Needs no storage permission.
 * Create it in onCreate, before the activity starts.
 */
class FileBridge(private val activity: AppCompatActivity) {
    private var pending: ByteArray? = null

    private val picker = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val bytes = pending
        pending = null
        val uri = result.data?.data
        if (result.resultCode != Activity.RESULT_OK || uri == null) return@registerForActivityResult
        val saved = bytes != null && try {
            activity.contentResolver.openOutputStream(uri)?.use { it.write(bytes); true } ?: false
        } catch (e: Exception) {
            false
        }
        toast(if (saved) "File saved" else "Could not save the file. Please try again.")
    }

    @JavascriptInterface
    fun save(name: String, mimeType: String, base64: String) {
        // Called on a background thread by the web view.
        activity.runOnUiThread {
            try {
                pending = Base64.decode(base64, Base64.DEFAULT)
                picker.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = mimeType
                    putExtra(Intent.EXTRA_TITLE, name)
                })
            } catch (e: ActivityNotFoundException) {
                toast("This phone has no app that can save files.")
            } catch (e: IllegalArgumentException) {
                toast("Could not save the file. Please try again.")
            }
        }
    }

    private fun toast(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
}
