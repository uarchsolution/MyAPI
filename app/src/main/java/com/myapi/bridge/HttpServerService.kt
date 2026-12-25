package com.myapi.bridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.StatFs
import android.util.Log
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.PrintWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class HttpServerService : Service() {

    companion object {
        const val PORT = 8765
        const val CHANNEL_ID = "myapi_channel"
        const val NOTIF_ID = 8765
        @Volatile
        var isRunning = false
            private set
        private const val TAG = "MyAPI"
    }

    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool()
    private val running = AtomicBoolean(false)
    private lateinit var token: String

    override fun onCreate() {
        super.onCreate()
        token = TokenStore.getOrCreateToken(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!running.get()) {
            startForeground(NOTIF_ID, buildNotification())
            startServer()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stopServer()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.channel_desc)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val pending = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setSmallIcon(android.R.drawable.ic_menu_info_details)
            .setContentIntent(pending)
            .setOngoing(true)
            .build()
    }

    private fun startServer() {
        running.set(true)
        isRunning = true
        executor.execute {
            try {
                // Bind ONLY to localhost
                serverSocket = ServerSocket(PORT, 50, InetAddress.getByName("127.0.0.1"))
                Log.i(TAG, "Server started on 127.0.0.1:$PORT")
                while (running.get()) {
                    try {
                        val client = serverSocket?.accept() ?: break
                        executor.execute { handleClient(client) }
                    } catch (e: Exception) {
                        if (running.get()) Log.e(TAG, "Accept error", e)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Server start failed", e)
                running.set(false)
                isRunning = false
            }
        }
    }

    private fun stopServer() {
        running.set(false)
        isRunning = false
        try {
            serverSocket?.close()
        } catch (_: Exception) {}
        serverSocket = null
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.soTimeout = 10000
            val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) {
                sendResponse(socket, 400, jsonError("Bad request"))
                return
            }
            val method = parts[0].uppercase()
            val pathAndQuery = parts[1]
            val path = pathAndQuery.substringBefore("?")
            val query = pathAndQuery.substringAfter("?", "")

            // Read headers
            val headers = mutableMapOf<String, String>()
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                if (line.isNullOrEmpty()) break
                val idx = line!!.indexOf(':')
                if (idx > 0) {
                    val key = line!!.substring(0, idx).trim().lowercase()
                    val value = line!!.substring(idx + 1).trim()
                    headers[key] = value
                }
            }

            // Read body if POST
            var body = ""
            val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
            if (contentLength > 0 && method == "POST") {
                val buf = CharArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val r = reader.read(buf, read, contentLength - read)
                    if (r == -1) break
                    read += r
                }
                body = String(buf, 0, read)
            }

            // Auth check
            val reqToken = headers["x-myapi-token"]
            if (reqToken == null || reqToken != token) {
                sendResponse(socket, 401, jsonError("Unauthorized: missing or invalid X-MyAPI-Token"))
                return
            }

            when {
                method == "GET" && path == "/ping" -> {
                    val jo = JSONObject()
                    jo.put("ok", true)
                    jo.put("app", "MyAPI")
                    jo.put("version", "1.0")
                    sendResponse(socket, 200, jo.toString())
                }
                method == "GET" && path == "/battery" -> handleBattery(socket)
                method == "GET" && path == "/device" -> handleDevice(socket)
                method == "GET" && path == "/storage" -> handleStorage(socket)
                method == "GET" && path == "/memory" -> handleMemory(socket)
                method == "GET" && path == "/sensors" -> handleSensors(socket)
                method == "GET" && path == "/sensor" -> handleSensor(socket, query)
                method == "GET" && path == "/wifi" -> handleWifi(socket)
                method == "GET" && path == "/clipboard" -> handleGetClipboard(socket)
                method == "POST" && path == "/clipboard" -> handlePostClipboard(socket, body)
                method == "GET" && path == "/camera/info" -> handleCameraInfo(socket)
                method == "POST" && path == "/camera/photo" -> handleCameraPhoto(socket, query)
                else -> sendResponse(socket, 404, jsonError("Not found"))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Client error", e)
            try {
                sendResponse(socket, 500, jsonError(e.message ?: "Internal error"))
            } catch (_: Exception) {}
        } finally {
            try { socket.close() } catch (_: Exception) {}
        }
    }

    private fun jsonError(msg: String): String {
        return JSONObject().put("error", msg).toString()
    }

    private fun sendResponse(socket: Socket, code: Int, body: String) {
        val out: OutputStream = socket.getOutputStream()
        val writer = PrintWriter(out, true)
        val status = when (code) {
            200 -> "OK"
            401 -> "Unauthorized"
            400 -> "Bad Request"
            404 -> "Not Found"
            else -> "Error"
        }
        writer.print("HTTP/1.1 $code $status\r\n")
        writer.print("Content-Type: application/json; charset=utf-8\r\n")
        writer.print("Content-Length: ${body.toByteArray(Charsets.UTF_8).size}\r\n")
        writer.print("Connection: close\r\n")
        writer.print("\r\n")
        writer.print(body)
        writer.flush()
    }

    private fun handleBattery(socket: Socket) {
        val ifilter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val batteryStatus = registerReceiver(null, ifilter)
        val level = batteryStatus?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryStatus?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val percent = if (level >= 0 && scale > 0) (level * 100 / scale) else -1
        val status = batteryStatus?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
        val plugged = batteryStatus?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val pluggedType = when (plugged) {
            BatteryManager.BATTERY_PLUGGED_AC -> "ac"
            BatteryManager.BATTERY_PLUGGED_USB -> "usb"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"
            else -> "none"
        }
        val temp = (batteryStatus?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0
        val voltage = batteryStatus?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
        val health = when (batteryStatus?.getIntExtra(BatteryManager.EXTRA_HEALTH, 0) ?: 0) {
            BatteryManager.BATTERY_HEALTH_GOOD -> "good"
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> "overheat"
            BatteryManager.BATTERY_HEALTH_DEAD -> "dead"
            BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "over_voltage"
            BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> "failure"
            BatteryManager.BATTERY_HEALTH_COLD -> "cold"
            else -> "unknown"
        }
        val jo = JSONObject()
        jo.put("percent", percent)
        jo.put("charging", charging)
        jo.put("plugged", pluggedType)
        jo.put("temperature_c", temp)
        jo.put("voltage_mv", voltage)
        jo.put("health", health)
        sendResponse(socket, 200, jo.toString())
    }

    private fun handleDevice(socket: Socket) {
        val jo = JSONObject()
        jo.put("model", Build.MODEL)
        jo.put("manufacturer", Build.MANUFACTURER)
        jo.put("android_version", Build.VERSION.RELEASE)
        jo.put("sdk", Build.VERSION.SDK_INT)
        jo.put("abi", Build.SUPPORTED_ABIS.joinToString(","))
        jo.put("device", Build.DEVICE)
        jo.put("product", Build.PRODUCT)
        sendResponse(socket, 200, jo.toString())
    }

    private fun handleStorage(socket: Socket) {
        val path = Environment.getDataDirectory()
        val stat = StatFs(path.path)
        val total = stat.totalBytes
        val free = stat.availableBytes
        val jo = JSONObject()
        jo.put("total_bytes", total)
        jo.put("free_bytes", free)
        jo.put("total_gb", String.format("%.2f", total / 1e9))
        jo.put("free_gb", String.format("%.2f", free / 1e9))
        sendResponse(socket, 200, jo.toString())
    }

    private fun handleMemory(socket: Socket) {
        val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
        val mi = android.app.ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val jo = JSONObject()
        jo.put("total_bytes", mi.totalMem)
        jo.put("available_bytes", mi.availMem)
        jo.put("total_gb", String.format("%.2f", mi.totalMem / 1e9))
        jo.put("available_gb", String.format("%.2f", mi.availMem / 1e9))
        jo.put("low_memory", mi.lowMemory)
        sendResponse(socket, 200, jo.toString())
    }

    private fun handleSensors(socket: Socket) {
        val sm = getSystemService(SENSOR_SERVICE) as SensorManager
        val list = sm.getSensorList(Sensor.TYPE_ALL)
        val arr = JSONArray()
        for (s in list) {
            val o = JSONObject()
            o.put("name", s.name)
            o.put("type", s.type)
            o.put("vendor", s.vendor)
            o.put("version", s.version)
            o.put("max_range", s.maximumRange)
            o.put("resolution", s.resolution)
            o.put("power_ma", s.power)
            arr.put(o)
        }
        val jo = JSONObject()
        jo.put("count", list.size)
        jo.put("sensors", arr)
        sendResponse(socket, 200, jo.toString())
    }

    private fun handleSensor(socket: Socket, query: String) {
        val name = query.substringAfter("name=", "").substringBefore("&").lowercase()
        if (name.isBlank()) {
            sendResponse(socket, 400, jsonError("Missing name parameter"))
            return
        }
        val sm = getSystemService(SENSOR_SERVICE) as SensorManager
        val list = sm.getSensorList(Sensor.TYPE_ALL)
        val sensor = list.find { it.name.lowercase().contains(name) }
        if (sensor == null) {
            sendResponse(socket, 404, jsonError("Sensor not found: $name"))
            return
        }
        val result = JSONObject()
        val latch = java.util.concurrent.CountDownLatch(1)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent?) {
                if (event != null) {
                    val values = JSONArray()
                    for (v in event.values) values.put(v.toDouble())
                    result.put("name", sensor.name)
                    result.put("type", sensor.type)
                    result.put("values", values)
                    result.put("accuracy", event.accuracy)
                    result.put("timestamp", event.timestamp)
                    latch.countDown()
                    sm.unregisterListener(this)
                }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
        val got = latch.await(2, java.util.concurrent.TimeUnit.SECONDS)
        sm.unregisterListener(listener)
        if (got) {
            sendResponse(socket, 200, result.toString())
        } else {
            sendResponse(socket, 408, jsonError("Timeout waiting for sensor reading"))
        }
    }

    private fun handleWifi(socket: Socket) {
        val jo = JSONObject()
        try {
            val wm = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
            val info = wm.connectionInfo
            // Without location permission, SSID is often "<unknown ssid>" on Android 8+
            jo.put("ssid", info.ssid?.replace("\"", "") ?: null)
            jo.put("link_speed_mbps", info.linkSpeed)
            jo.put("frequency_mhz", info.frequency)
            jo.put("rssi", info.rssi)
            val ip = info.ipAddress
            val ipStr = String.format(
                "%d.%d.%d.%d",
                ip and 0xff,
                ip shr 8 and 0xff,
                ip shr 16 and 0xff,
                ip shr 24 and 0xff
            )
            jo.put("ip", ipStr)
            jo.put("note", "SSID may be <unknown ssid> without location permission (intentionally not requested)")
        } catch (e: Exception) {
            jo.put("error", e.message)
        }
        sendResponse(socket, 200, jo.toString())
    }

    private fun handleGetClipboard(socket: Socket) {
        try {
            val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val clip = cm.primaryClip
            if (clip != null && clip.itemCount > 0) {
                val text = clip.getItemAt(0).coerceToText(this)?.toString() ?: ""
                val jo = JSONObject()
                jo.put("text", text)
                sendResponse(socket, 200, jo.toString())
            } else {
                sendResponse(socket, 200, JSONObject().put("text", "").toString())
            }
        } catch (e: Exception) {
            sendResponse(socket, 403, jsonError("Clipboard access denied by Android: ${e.message}"))
        }
    }

    private fun handlePostClipboard(socket: Socket, body: String) {
        // Launch transparent activity to set clipboard (Android blocks background set)
        val intent = Intent(this, ClipboardActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(ClipboardActivity.EXTRA_TEXT, body)
        }
        startActivity(intent)
        // Give it a moment
        Thread.sleep(400)
        val jo = JSONObject()
        jo.put("ok", true)
        jo.put("copied", body.take(200))
        sendResponse(socket, 200, jo.toString())
    }

    private fun handleCameraInfo(socket: Socket) {
        val cm = getSystemService(CAMERA_SERVICE) as CameraManager
        val arr = JSONArray()
        try {
            for (id in cm.cameraIdList) {
                val chars = cm.getCameraCharacteristics(id)
                val facing = when (chars.get(CameraCharacteristics.LENS_FACING)) {
                    CameraCharacteristics.LENS_FACING_FRONT -> "front"
                    CameraCharacteristics.LENS_FACING_BACK -> "back"
                    else -> "external"
                }
                val o = JSONObject()
                o.put("id", id)
                o.put("facing", facing)
                val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                val sizes = map?.getOutputSizes(android.graphics.ImageFormat.JPEG)
                val sizeArr = JSONArray()
                sizes?.forEach { sizeArr.put("${it.width}x${it.height}") }
                o.put("jpeg_sizes", sizeArr)
                arr.put(o)
            }
        } catch (e: Exception) {
            sendResponse(socket, 500, jsonError(e.message ?: "Camera error"))
            return
        }
        val jo = JSONObject()
        jo.put("cameras", arr)
        sendResponse(socket, 200, jo.toString())
    }

    private fun handleCameraPhoto(socket: Socket, query: String) {
        val camParam = query.substringAfter("camera=", "0").substringBefore("&")
        val facing = if (camParam == "1") "front" else "back"
        val filename = if (facing == "front") "myapi_front.jpg" else "myapi_back.jpg"

        val intent = Intent(this, CameraCaptureActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(CameraCaptureActivity.EXTRA_FACING, facing)
            putExtra(CameraCaptureActivity.EXTRA_FILENAME, filename)
        }
        startActivity(intent)

        // Wait for result file (simple polling)
        val downloadDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val outFile = File(downloadDir, filename)
        var found = false
        for (i in 1..30) { // ~6 seconds
            Thread.sleep(200)
            if (outFile.exists() && outFile.length() > 1000) {
                found = true
                break
            }
        }
        val jo = JSONObject()
        if (found) {
            jo.put("ok", true)
            jo.put("path", outFile.absolutePath)
            jo.put("size", outFile.length())
        } else {
            jo.put("ok", false)
            jo.put("error", "Photo capture timed out or failed. Check camera permission and try again.")
            jo.put("expected_path", outFile.absolutePath)
        }
        sendResponse(socket, 200, jo.toString())
    }
}
