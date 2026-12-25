package com.myapi.bridge

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.*
import android.media.ImageReader
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * Minimal transparent activity that opens Camera2, takes one JPEG, saves it,
 * then finishes. Used because background camera access is heavily restricted.
 */
class CameraCaptureActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_FACING = "facing"
        const val EXTRA_FILENAME = "filename"
        private const val TAG = "MyAPI-Cam"
    }

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var backgroundThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null
    private val cameraOpenCloseLock = Semaphore(1)
    private var filename = "myapi_back.jpg"
    private var facing = "back"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        facing = intent.getStringExtra(EXTRA_FACING) ?: "back"
        filename = intent.getStringExtra(EXTRA_FILENAME) ?: "myapi_back.jpg"

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            Log.e(TAG, "No camera permission")
            finish()
            return
        }

        startBackgroundThread()
        openCameraAndCapture()
    }

    override fun onDestroy() {
        closeCamera()
        stopBackgroundThread()
        super.onDestroy()
    }

    private fun startBackgroundThread() {
        backgroundThread = HandlerThread("CameraBg").also { it.start() }
        backgroundHandler = Handler(backgroundThread!!.looper)
    }

    private fun stopBackgroundThread() {
        backgroundThread?.quitSafely()
        try {
            backgroundThread?.join()
        } catch (_: InterruptedException) {}
        backgroundThread = null
        backgroundHandler = null
    }

    private fun openCameraAndCapture() {
        val manager = getSystemService(CAMERA_SERVICE) as CameraManager
        try {
            var cameraId: String? = null
            for (id in manager.cameraIdList) {
                val chars = manager.getCameraCharacteristics(id)
                val lens = chars.get(CameraCharacteristics.LENS_FACING)
                val wantFront = facing == "front"
                if (wantFront && lens == CameraCharacteristics.LENS_FACING_FRONT) {
                    cameraId = id
                    break
                }
                if (!wantFront && lens == CameraCharacteristics.LENS_FACING_BACK) {
                    cameraId = id
                    break
                }
            }
            if (cameraId == null) {
                Log.e(TAG, "No suitable camera")
                finish()
                return
            }

            val chars = manager.getCameraCharacteristics(cameraId)
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val jpegSizes = map?.getOutputSizes(ImageFormat.JPEG) ?: arrayOf()
            // Pick a reasonable size (prefer ~1280x720 or smaller)
            var chosen = Size(640, 480)
            for (s in jpegSizes) {
                if (s.width <= 1920 && s.height <= 1080) {
                    chosen = s
                    break
                }
            }
            if (jpegSizes.isNotEmpty()) chosen = jpegSizes[0] // fallback largest or first

            imageReader = ImageReader.newInstance(chosen.width, chosen.height, ImageFormat.JPEG, 2)
            imageReader?.setOnImageAvailableListener({ reader ->
                val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    val buffer: ByteBuffer = image.planes[0].buffer
                    val bytes = ByteArray(buffer.remaining())
                    buffer.get(bytes)
                    val downloadDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    if (!downloadDir.exists()) downloadDir.mkdirs()
                    val file = File(downloadDir, filename)
                    FileOutputStream(file).use { it.write(bytes) }
                    Log.i(TAG, "Saved ${file.absolutePath} (${bytes.size} bytes)")
                } catch (e: Exception) {
                    Log.e(TAG, "Save failed", e)
                } finally {
                    image.close()
                    finish()
                }
            }, backgroundHandler)

            if (!cameraOpenCloseLock.tryAcquire(3, TimeUnit.SECONDS)) {
                throw RuntimeException("Time out waiting to lock camera")
            }
            manager.openCamera(cameraId, stateCallback, backgroundHandler)
        } catch (e: Exception) {
            Log.e(TAG, "openCamera failed", e)
            finish()
        }
    }

    private val stateCallback = object : CameraDevice.StateCallback() {
        override fun onOpened(camera: CameraDevice) {
            cameraOpenCloseLock.release()
            cameraDevice = camera
            createCaptureSession()
        }

        override fun onDisconnected(camera: CameraDevice) {
            cameraOpenCloseLock.release()
            camera.close()
            cameraDevice = null
            finish()
        }

        override fun onError(camera: CameraDevice, error: Int) {
            cameraOpenCloseLock.release()
            camera.close()
            cameraDevice = null
            Log.e(TAG, "Camera error $error")
            finish()
        }
    }

    private fun createCaptureSession() {
        try {
            val surface = imageReader!!.surface
            val builder = cameraDevice!!.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
            builder.addTarget(surface)
            builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
            builder.set(CaptureRequest.JPEG_ORIENTATION, 0)

            cameraDevice!!.createCaptureSession(
                listOf(surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        captureSession = session
                        try {
                            session.capture(builder.build(), object : CameraCaptureSession.CaptureCallback() {
                                override fun onCaptureCompleted(
                                    session: CameraCaptureSession,
                                    request: CaptureRequest,
                                    result: TotalCaptureResult
                                ) {
                                    Log.i(TAG, "Capture completed")
                                }
                            }, backgroundHandler)
                        } catch (e: Exception) {
                            Log.e(TAG, "Capture failed", e)
                            finish()
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        Log.e(TAG, "Configure failed")
                        finish()
                    }
                },
                backgroundHandler
            )
        } catch (e: Exception) {
            Log.e(TAG, "createCaptureSession", e)
            finish()
        }
    }

    private fun closeCamera() {
        try {
            cameraOpenCloseLock.acquire()
            captureSession?.close()
            captureSession = null
            cameraDevice?.close()
            cameraDevice = null
            imageReader?.close()
            imageReader = null
        } catch (_: InterruptedException) {
        } finally {
            cameraOpenCloseLock.release()
        }
    }
}
