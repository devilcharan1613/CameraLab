package com.charan.cameralab

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.media.Image
import android.media.ImageReader
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.view.Surface
import androidx.core.content.ContextCompat
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resumeWith
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Direct Camera2 RAW capture. CameraX must be unbound before calling this helper.
 * The RAW Image and TotalCaptureResult are paired before DngCreator writes the file.
 */
internal object RawDngCapture {
    suspend fun capture(context: Context, cameraId: String): Uri =
        suspendCancellableCoroutine { continuation ->
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                continuation.resumeWith(
                    Result.failure(IllegalStateException("DNG gallery saving requires Android 10 or later."))
                )
                return@suspendCancellableCoroutine
            }
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                continuation.resumeWith(
                    Result.failure(SecurityException("Camera permission is required for RAW capture."))
                )
                return@suspendCancellableCoroutine
            }

            val thread = HandlerThread("CameraLabRawCapture").apply { start() }
            val handler = Handler(thread.looper)
            val worker = Executors.newSingleThreadExecutor()
            val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val resolver = context.contentResolver
            val finished = AtomicBoolean(false)
            val writing = AtomicBoolean(false)

            var characteristics: CameraCharacteristics? = null
            var outputUri: Uri? = null
            var reader: ImageReader? = null
            var device: CameraDevice? = null
            var session: CameraCaptureSession? = null
            var pendingImage: Image? = null
            var pendingResult: TotalCaptureResult? = null
            var timeoutRunnable: Runnable? = null

            fun cleanup() {
                timeoutRunnable?.let(handler::removeCallbacks)
                try { session?.close() } catch (_: Exception) {}
                session = null
                try { device?.close() } catch (_: Exception) {}
                device = null
                try { reader?.setOnImageAvailableListener(null, null) } catch (_: Exception) {}
                try { reader?.close() } catch (_: Exception) {}
                reader = null
                try { pendingImage?.close() } catch (_: Exception) {}
                pendingImage = null
                try { worker.shutdownNow() } catch (_: Exception) {}
                try { thread.quitSafely() } catch (_: Exception) {}
            }

            fun fail(error: Throwable) {
                if (!finished.compareAndSet(false, true)) return
                cleanup()
                outputUri?.let { uri ->
                    try { resolver.delete(uri, null, null) } catch (_: Exception) {}
                }
                if (continuation.isActive) continuation.resumeWith(Result.failure(error))
            }

            fun succeed() {
                if (!finished.compareAndSet(false, true)) return
                try {
                    outputUri?.let { uri ->
                        val values = ContentValues().apply {
                            put(MediaStore.MediaColumns.IS_PENDING, 0)
                        }
                        resolver.update(uri, values, null, null)
                    }
                    val saved = outputUri
                    cleanup()
                    if (saved == null) {
                        if (continuation.isActive) continuation.resumeWith(
                            Result.failure(IllegalStateException("DNG output was not created."))
                        )
                    } else if (continuation.isActive) {
                        continuation.resumeWith(Result.success(saved))
                    }
                } catch (error: Throwable) {
                    outputUri?.let { uri ->
                        try { resolver.delete(uri, null, null) } catch (_: Exception) {}
                    }
                    cleanup()
                    if (continuation.isActive) continuation.resumeWith(Result.failure(error))
                }
            }

            var tryWrite: (() -> Unit)? = null
            tryWrite = {
                val image = pendingImage
                val result = pendingResult
                val cameraCharacteristics = characteristics
                val uri = outputUri
                if (image != null && result != null && cameraCharacteristics != null &&
                    uri != null && writing.compareAndSet(false, true)
                ) {
                    pendingImage = null
                    if (image.format != ImageFormat.RAW_SENSOR) {
                        image.close()
                        fail(IllegalStateException("Camera returned a non-RAW image. JPEG capture remains available."))
                    } else {
                        worker.execute {
                            try {
                                val sensorOrientation = cameraCharacteristics.get(
                                    CameraCharacteristics.SENSOR_ORIENTATION
                                ) ?: 0
                                val exifOrientation = when (sensorOrientation) {
                                    90 -> 6
                                    180 -> 3
                                    270 -> 8
                                    else -> 1
                                }
                                val creator = DngCreator(cameraCharacteristics, result)
                                try {
                                    creator.setDescription("CameraLab RAW capture")
                                    creator.setOrientation(exifOrientation)
                                    val stream = resolver.openOutputStream(uri, "w")
                                        ?: throw IOException("Could not open the DNG output stream.")
                                    stream.use { creator.writeImage(it, image) }
                                } finally {
                                    creator.close()
                                }
                                handler.post { succeed() }
                            } catch (error: Throwable) {
                                handler.post { fail(error) }
                            } finally {
                                try { image.close() } catch (_: Exception) {}
                            }
                        }
                    }
                }
            }

            continuation.invokeOnCancellation {
                handler.post {
                    fail(java.util.concurrent.CancellationException("RAW capture was cancelled."))
                }
            }

            try {
                handler.post {
                    try {
                        val cameraCharacteristics = manager.getCameraCharacteristics(cameraId)
                        characteristics = cameraCharacteristics
                        val capabilities = cameraCharacteristics.get(
                            CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES
                        )?.toSet().orEmpty()
                        if (!capabilities.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)) {
                            throw IllegalStateException("Camera $cameraId does not report RAW_SENSOR support.")
                        }

                        val streamMap = cameraCharacteristics.get(
                            CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP
                        ) ?: throw IllegalStateException("Camera does not expose a stream configuration map.")
                        val rawSizes = streamMap.getOutputSizes(ImageFormat.RAW_SENSOR)
                            ?: emptyArray()
                        val rawSize = rawSizes.maxByOrNull { it.width.toLong() * it.height.toLong() }
                            ?: throw IllegalStateException("Camera reports RAW capability but has no RAW_SENSOR output size.")

                        val filename = "CameraLab_RAW_${System.currentTimeMillis()}.dng"
                        val values = ContentValues().apply {
                            put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
                            put(MediaStore.MediaColumns.MIME_TYPE, "image/x-adobe-dng")
                            put(
                                MediaStore.MediaColumns.RELATIVE_PATH,
                                Environment.DIRECTORY_PICTURES + "/CameraLab"
                            )
                            put(MediaStore.MediaColumns.IS_PENDING, 1)
                        }
                        outputUri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                            ?: throw IOException("Could not create a MediaStore entry for the DNG file.")

                        val rawReader = ImageReader.newInstance(
                            rawSize.width,
                            rawSize.height,
                            ImageFormat.RAW_SENSOR,
                            2
                        )
                        reader = rawReader
                        rawReader.setOnImageAvailableListener({ imageReader ->
                            try {
                                val nextImage = imageReader.acquireNextImage()
                                    ?: throw IOException("Camera did not provide a RAW image.")
                                pendingImage?.close()
                                pendingImage = nextImage
                                tryWrite?.invoke()
                            } catch (error: Throwable) {
                                fail(error)
                            }
                        }, handler)

                        timeoutRunnable = Runnable {
                            fail(java.util.concurrent.TimeoutException("RAW capture timed out. Try JPEG or another camera ID."))
                        }
                        handler.postDelayed(timeoutRunnable!!, 25_000L)

                        manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                            override fun onOpened(opened: CameraDevice) {
                                if (finished.get()) {
                                    opened.close()
                                    return
                                }
                                device = opened
                                try {
                                    opened.createCaptureSession(
                                        listOf(rawReader.surface),
                                        object : CameraCaptureSession.StateCallback() {
                                            override fun onConfigured(configured: CameraCaptureSession) {
                                                if (finished.get()) {
                                                    configured.close()
                                                    return
                                                }
                                                session = configured
                                                try {
                                                    val request = opened.createCaptureRequest(
                                                        CameraDevice.TEMPLATE_STILL_CAPTURE
                                                    ).apply {
                                                        addTarget(rawReader.surface)
                                                        set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                                                        set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                                                        val afModes = cameraCharacteristics.get(
                                                            CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES
                                                        ) ?: intArrayOf()
                                                        when {
                                                            afModes.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) ->
                                                                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                                            afModes.contains(CaptureRequest.CONTROL_AF_MODE_AUTO) ->
                                                                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
                                                        }
                                                    }.build()
                                                    configured.capture(
                                                        request,
                                                        object : CameraCaptureSession.CaptureCallback() {
                                                            override fun onCaptureCompleted(
                                                                captureSession: CameraCaptureSession,
                                                                captureRequest: CaptureRequest,
                                                                captureResult: TotalCaptureResult
                                                            ) {
                                                                pendingResult = captureResult
                                                                tryWrite?.invoke()
                                                            }

                                                            override fun onCaptureFailed(
                                                                captureSession: CameraCaptureSession,
                                                                captureRequest: CaptureRequest,
                                                                captureFailure: CaptureFailure
                                                            ) {
                                                                fail(IllegalStateException("RAW capture failed with reason ${captureFailure.reason}."))
                                                            }

                                                            override fun onCaptureSequenceAborted(
                                                                captureSession: CameraCaptureSession,
                                                                sequenceId: Int
                                                            ) {
                                                                fail(IllegalStateException("RAW capture sequence was aborted."))
                                                            }
                                                        },
                                                        handler
                                                    )
                                                } catch (error: Throwable) {
                                                    fail(error)
                                                }
                                            }

                                            override fun onConfigureFailed(failed: CameraCaptureSession) {
                                                fail(IllegalStateException("Camera could not configure a RAW capture session."))
                                            }
                                        },
                                        handler
                                    )
                                } catch (error: Throwable) {
                                    fail(error)
                                }
                            }

                            override fun onDisconnected(disconnected: CameraDevice) {
                                disconnected.close()
                                fail(IllegalStateException("Camera disconnected during RAW capture."))
                            }

                            override fun onError(failed: CameraDevice, error: Int) {
                                failed.close()
                                fail(IllegalStateException("Camera2 open failed with error $error."))
                            }
                        }, handler)
                    } catch (error: Throwable) {
                        fail(error)
                    }
                }
            } catch (error: Throwable) {
                fail(error)
            }
        }
}
