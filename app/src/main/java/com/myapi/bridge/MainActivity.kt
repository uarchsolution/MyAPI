package com.myapi.bridge

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.CheckBox
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var tokenText: TextView
    private lateinit var btnStart: Button
    private lateinit var btnStop: Button
    private lateinit var btnCopyToken: Button
    private lateinit var chkAutoStart: CheckBox

    private val REQUEST_PERMS = 1001

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        tokenText = findViewById(R.id.tokenText)
        btnStart = findViewById(R.id.btnStart)
        btnStop = findViewById(R.id.btnStop)
        btnCopyToken = findViewById(R.id.btnCopyToken)
        chkAutoStart = findViewById(R.id.chkAutoStart)

        val token = TokenStore.getOrCreateToken(this)
        tokenText.text = token

        chkAutoStart.isChecked = TokenStore.isAutoStart(this)
        chkAutoStart.setOnCheckedChangeListener { _, isChecked ->
            TokenStore.setAutoStart(this, isChecked)
        }

        btnStart.setOnClickListener {
            requestNeededPermissions()
            startServer()
        }

        btnStop.setOnClickListener {
            stopServer()
        }

        btnCopyToken.setOnClickListener {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("MyAPI Token", tokenText.text))
            Toast.makeText(this, R.string.token_copied, Toast.LENGTH_SHORT).show()
        }

        updateStatus()
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
    }

    private fun requestNeededPermissions() {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.CAMERA)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (needed.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toTypedArray(), REQUEST_PERMS)
        }
    }

    private fun startServer() {
        val intent = Intent(this, HttpServerService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
        updateStatus()
    }

    private fun stopServer() {
        stopService(Intent(this, HttpServerService::class.java))
        updateStatus()
    }

    private fun updateStatus() {
        val running = HttpServerService.isRunning
        if (running) {
            statusText.text = getString(R.string.server_running)
            statusText.setTextColor(0xFF4CAF50.toInt())
        } else {
            statusText.text = getString(R.string.server_stopped)
            statusText.setTextColor(0xFFFF6B6B.toInt())
        }
    }
}
