package com.myapi.bridge

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.appcompat.app.AppCompatActivity

/**
 * Transparent activity that briefly comes to foreground to set the clipboard.
 * Android blocks setPrimaryClip from background services on modern versions.
 */
class ClipboardActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_TEXT = "text"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // No UI

        val text = intent.getStringExtra(EXTRA_TEXT) ?: ""
        try {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("MyAPI", text))
        } catch (_: Exception) {}

        // Close immediately
        Handler(Looper.getMainLooper()).postDelayed({
            finish()
        }, 150)
    }
}
