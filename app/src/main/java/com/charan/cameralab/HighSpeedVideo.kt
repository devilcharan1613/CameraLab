package com.charan.cameralab

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.view.Surface
import android.view.TextureView
import androidx.core.content.ContextCompat
import android.os.Looper
import android.os.Handler as MainHandler
import android.util.Range
import android.util.Size
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

internal data class HighSpeedProfile(
    val size: Size,
    val fpsRange: Range<Int>
) {
    val captureFps: Int get() = fpsRange.upper
    val label: String get() = "${captureFps} FPS • ${size.width}×${size.height}"
}

/**
 * Discovers only camera/size/FPS combinations explicitly advertised by Camera2.
 * Profiles are ordered by capture FPS, then resolution, highest first.
 */
internal object HighSpeedVideo {
    fun profiles(context: Context, cameraId: String?): List<HighSpeedProfile> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || cameraId == null) return emptyList()
        return try {
            val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val characteristics = manager.getCameraCharacteristics(cameraId)
            val capabilities = characteristics.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                ?.toSet().orEmpty()
            if (!capabilities.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO)) {
                return emptyList()
            }
            val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?: return emptyList()
            val result = mutableListOf<HighSpeedProfile>()
            for (size in map.highSpeedVideoSizes.orEmpty()) {
                for (range in map.getHighSpeedVideoFpsRangesFor(size).orEmpty()) {
                    if (range.lower == range.upper && range.upper >= 120) result += HighSpeedProfile(size, range)
                }
            }
            result.distinctBy { "${it.size.width}x${it.size.height}-${it.fpsRange.lower}-${it.fpsRange.upper}" }
                .sortedWith(compareByDescending<HighSpeedProfile> { it.captureFps }
                    .thenByDescending { it.size.width.toLong() * it.size.height })
        } catch (_: Exception) {
            emptyList()
        }
    }
}

/**
 * Camera2 constrained-high-speed recorder.
 *
 * CameraX must be unbound before start(). The caller supplies a TextureView whose
 * SurfaceTexture is ready. The saved file is published only after MediaRecorder
 * finalizes successfully; incomplete files are deleted.
 */
internal class HighSpeedVideoRecorder(
    private val context: Context,
    private val cameraId: String,
    private val textureView: TextureView,
    private val profile: HighSpeedProfile,
    private val onStarted: () -> Unit,
    private val onFinished: (Uri?, String?) -> Unit
) {
    private val workerThread = HandlerThread("CameraLabHighSpeed").apply { start() }
    private val worker = Handler(workerThread.looper)
    private val main = MainHandler(Looper.getMainLooper())
    private val finished = AtomicBoolean(false)
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var recorder: MediaRecorder? = null
    private var previewSurface: Surface? = null
    private var outputUri: Uri? = null
    private var outputDescriptor: android.os.ParcelFileDescriptor? = null
    private var started = false
    private val startupTimeout = Runnable { fail("Camera2 high-speed session timed out. Return to normal video mode and try again.") }

    fun start() {
        worker.post {
            worker.postDelayed(startupTimeout, 18_000L)
            try {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
                    throw IllegalStateException("High-speed recording requires Android 6.0 or later.")
                }
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                    throw SecurityException("Camera permission is required.")
                }
                val texture: SurfaceTexture = textureView.surfaceTexture
                    ?: throw IllegalStateException("Slow-motion preview surface is not ready. Try again.")
                texture.setDefaultBufferSize(profile.size.width, profile.size.height)
                previewSurface = Surface(texture)
                prepareRecorder()
                val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
                manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                    override fun onOpened(device: CameraDevice) {
                        if (finished.get()) {
                            device.close()
                            return
                        }
                        camera = device
                        try { configureHighSpeedSession(device) } catch (error: Throwable) {
                            fail(error.message ?: "Could not configure the high-speed camera session.")
                        }
                    }

                    override fun onDisconnected(device: CameraDevice) {
                        device.close()
                        fail("Camera disconnected during slow-motion recording.")
                    }

                    override fun onError(device: CameraDevice, error: Int) {
                        device.close()
                        fail("Camera2 could not open the selected camera (error $error).")
                    }
                }, worker)
            } catch (error: Throwable) {
                fail(error.message ?: "Could not start slow-motion recording.")
            }
        }
    }

    private fun prepareRecorder() {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "CameraLab_SlowMo_${System.currentTimeMillis()}.mp4")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/CameraLab")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        outputUri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Could not create a slow-motion video file.")
        outputDescriptor = context.contentResolver.openFileDescriptor(outputUri!!, "w")
            ?: throw IOException("Could not open the slow-motion video file.")

        val characteristics = (context.getSystemService(Context.CAMERA_SERVICE) as CameraManager)
            .getCameraCharacteristics(cameraId)
        val sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
        val rotation = (context as? android.app.Activity)?.windowManager?.defaultDisplay?.rotation ?: Surface.ROTATION_0
        val deviceDegrees = when (rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        val isFront = characteristics.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        val orientation = if (isFront) (sensorOrientation + deviceDegrees) % 360
            else (sensorOrientation - deviceDegrees + 360) % 360

        val mediaRecorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else MediaRecorder()
        recorder = mediaRecorder
        mediaRecorder.apply {
            setVideoSource(MediaRecorder.VideoSource.SURFACE)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            setVideoSize(profile.size.width, profile.size.height)
            setVideoFrameRate(30)
            setCaptureRate(profile.captureFps.toDouble())
            setVideoEncodingBitRate(
                (profile.size.width.toLong() * profile.size.height * profile.captureFps * 0.12)
                    .toLong().coerceIn(8_000_000L, 80_000_000L).toInt()
            )
            setOrientationHint(orientation)
            setOutputFile(outputDescriptor!!.fileDescriptor)
            prepare()
        }
    }

    private fun configureHighSpeedSession(device: CameraDevice) {
        val outputSurface = previewSurface ?: throw IllegalStateException("Preview surface is unavailable.")
        val recorderSurface = recorder?.surface
            ?: throw IllegalStateException("Video encoder surface is unavailable.")
        device.createConstrainedHighSpeedCaptureSession(
            listOf(outputSurface, recorderSurface),
            object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(configured: CameraCaptureSession) {
                    if (finished.get()) {
                        configured.close()
                        return
                    }
                    try {
                        session = configured
                        val request = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                            addTarget(outputSurface)
                            addTarget(recorderSurface)
                            set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, profile.fpsRange)
                            set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                        }.build()
                        val highSpeedSession = configured as? android.hardware.camera2.CameraConstrainedHighSpeedCaptureSession
                            ?: throw IllegalStateException("Device did not create a constrained high-speed session.")
                        val burst = highSpeedSession.createHighSpeedRequestList(request)
                        highSpeedSession.setRepeatingBurst(burst, null, worker)
                        recorder?.start()
                        started = true
                        worker.removeCallbacks(startupTimeout)
                        main.post { onStarted() }
                    } catch (error: Throwable) {
                        fail(error.message ?: "Could not begin high-speed capture.")
                    }
                }

                override fun onConfigureFailed(failed: CameraCaptureSession) {
                    fail("This camera could not configure the selected high-speed video mode.")
                }
            },
            worker
        )
    }

    fun stop() {
        worker.post {
            if (finished.get()) return@post
            if (!started) {
                fail("Slow-motion recording was stopped before it started.")
                return@post
            }
            var stopError: String? = null
            try {
                session?.stopRepeating()
                recorder?.stop()
            } catch (error: RuntimeException) {
                stopError = "Recording was too short or the encoder failed to finalize: ${error.message ?: "unknown error"}"
            } catch (error: Exception) {
                stopError = "Could not finalize slow-motion video: ${error.message ?: "unknown error"}"
            }
            complete(stopError)
        }
    }

    private fun fail(message: String) {
        complete(message)
    }

    private fun complete(error: String?) {
        if (!finished.compareAndSet(false, true)) return
        worker.removeCallbacks(startupTimeout)
        try { session?.close() } catch (_: Exception) {}
        session = null
        try { camera?.close() } catch (_: Exception) {}
        camera = null
        try { recorder?.reset() } catch (_: Exception) {}
        try { recorder?.release() } catch (_: Exception) {}
        recorder = null
        try { previewSurface?.release() } catch (_: Exception) {}
        previewSurface = null
        try { outputDescriptor?.close() } catch (_: Exception) {}
        outputDescriptor = null

        val savedUri = outputUri
        if (error == null && started && savedUri != null) {
            try {
                val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                context.contentResolver.update(savedUri, values, null, null)
                main.post { onFinished(savedUri, null) }
            } catch (publishError: Exception) {
                try { context.contentResolver.delete(savedUri, null, null) } catch (_: Exception) {}
                main.post { onFinished(null, "Could not publish slow-motion video: ${publishError.message}") }
            }
        } else {
            savedUri?.let { try { context.contentResolver.delete(it, null, null) } catch (_: Exception) {} }
            main.post { onFinished(null, error ?: "Slow-motion recording did not produce a video.") }
        }
        workerThread.quitSafely()
    }
}
