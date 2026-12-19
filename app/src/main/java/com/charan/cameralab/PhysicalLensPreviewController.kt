package com.charan.cameralab

import android.content.ContentValues
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.util.Size
import android.view.Surface
import android.view.TextureView
import androidx.annotation.RequiresApi
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Streams one physical sensor from its parent logical camera.
 * The parent is opened, then the preview and JPEG outputs are routed to the
 * selected physical ID with OutputConfiguration.setPhysicalCameraId().
 */
@RequiresApi(Build.VERSION_CODES.P)
internal class PhysicalLensPreviewController(
    context: Context,
    private val logicalCameraId: String,
    private val physicalCameraId: String,
    private val textureView: TextureView,
    private val onStatus: (String) -> Unit
) {
    private val appContext = context.applicationContext
    private val cameraManager =
        appContext.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val callbackThread = HandlerThread("CameraLabPhysicalLens").apply { start() }
    private val callbackHandler = Handler(callbackThread.looper)

    @Volatile private var stopped = false
    @Volatile private var cameraDevice: CameraDevice? = null
    @Volatile private var captureSession: CameraCaptureSession? = null
    @Volatile private var previewSurface: Surface? = null
    @Volatile private var imageReader: ImageReader? = null
    @Volatile private var photoCallback: ((Uri?) -> Unit)? = null
    @Volatile private var stillCaptureAvailable = false

    fun start() {
        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                openPhysicalPreview(texture)
            }
            override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
            override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
            override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                stop()
                return true
            }
        }
        if (textureView.isAvailable) textureView.surfaceTexture?.let(::openPhysicalPreview)
    }

    private fun openPhysicalPreview(texture: SurfaceTexture) {
        if (stopped || cameraDevice != null) return
        try {
            val characteristics = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                cameraManager.getCameraCharacteristics(physicalCameraId)
            else cameraManager.getCameraCharacteristics(logicalCameraId)
            val streamMap = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val previewSize = choosePreviewSize(
                streamMap?.getOutputSizes(SurfaceTexture::class.java).orEmpty()
            )
            texture.setDefaultBufferSize(previewSize.width, previewSize.height)
            val surface = Surface(texture)
            previewSurface = surface

            val jpegSizes = streamMap?.getOutputSizes(ImageFormat.JPEG).orEmpty()
            val jpegSize = chooseJpegSize(jpegSizes)
            if (jpegSize != null) {
                imageReader = ImageReader.newInstance(
                    jpegSize.width, jpegSize.height, ImageFormat.JPEG, 2
                ).also { reader ->
                    reader.setOnImageAvailableListener({ source ->
                        val image = try {
                            source.acquireNextImage()
                        } catch (error: Exception) {
                            onStatus("Physical lens image read failed: ${error.message}")
                            completePhoto(null)
                            return@setOnImageAvailableListener
                        } ?: run {
                            completePhoto(null)
                            return@setOnImageAvailableListener
                        }
                        var savedUri: Uri? = null
                        var pendingUri: Uri? = null
                        try {
                            val buffer = image.planes.firstOrNull()?.buffer
                                ?: throw IllegalStateException("No JPEG image plane")
                            val bytes = ByteArray(buffer.remaining())
                            buffer.get(bytes)
                            val filename = "CameraLab_${System.currentTimeMillis()}.jpg"
                            val values = ContentValues().apply {
                                put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
                                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/CameraLab")
                                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                                }
                            }
                            val uri = appContext.contentResolver.insert(
                                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
                            ) ?: throw IllegalStateException("Could not create media item")
                            pendingUri = uri
                            appContext.contentResolver.openOutputStream(uri, "w")?.use { it.write(bytes) }
                                ?: throw IllegalStateException("Could not write captured image")
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                val publish = ContentValues().apply {
                                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                                }
                                appContext.contentResolver.update(uri, publish, null, null)
                            }
                            savedUri = uri
                        } catch (error: Exception) {
                            pendingUri?.let { uri ->
                                try { appContext.contentResolver.delete(uri, null, null) } catch (_: Exception) { }
                            }
                            onStatus("Physical lens photo save failed: ${error.message}")
                        } finally {
                            image.close()
                            completePhoto(savedUri)
                        }
                    }, callbackHandler)
                }
            }

            cameraManager.openCamera(
                logicalCameraId,
                executor,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        if (stopped) {
                            camera.close()
                            return
                        }
                        cameraDevice = camera
                        configurePhysicalSession(camera, surface, includePhoto = imageReader != null)
                    }
                    override fun onDisconnected(camera: CameraDevice) {
                        if (cameraDevice === camera) cameraDevice = null
                        camera.close()
                        stop()
                        onStatus("Selected physical lens disconnected")
                    }
                    override fun onError(camera: CameraDevice, error: Int) {
                        if (cameraDevice === camera) cameraDevice = null
                        camera.close()
                        stop()
                        onStatus("Physical lens failed to open (Camera2 error $error)")
                    }
                }
            )
        } catch (error: Exception) {
            onStatus("Cannot open selected physical lens: ${error.message ?: "Camera2 error"}")
        }
    }

    private fun choosePreviewSize(sizes: Array<out Size>): Size {
        if (sizes.isEmpty()) return Size(1280, 720)
        return sizes.filter { it.width <= 1920 && it.height <= 1080 }
            .maxByOrNull { it.width.toLong() * it.height.toLong() }
            ?: sizes.minByOrNull {
                kotlin.math.abs(it.width - 1280) + kotlin.math.abs(it.height - 720)
            } ?: Size(1280, 720)
    }

    private fun chooseJpegSize(sizes: Array<out Size>): Size? {
        if (sizes.isEmpty()) return null
        return sizes.filter { it.width.toLong() * it.height.toLong() <= 12_000_000L }
            .maxByOrNull { it.width.toLong() * it.height.toLong() }
            ?: sizes.minByOrNull { it.width.toLong() * it.height.toLong() }
    }

    private fun configurePhysicalSession(
        camera: CameraDevice,
        surface: Surface,
        includePhoto: Boolean
    ) {
        try {
            val outputs = mutableListOf(
                OutputConfiguration(surface).apply { setPhysicalCameraId(physicalCameraId) }
            )
            val reader = if (includePhoto) imageReader else null
            if (reader != null) {
                outputs.add(OutputConfiguration(reader.surface).apply {
                    setPhysicalCameraId(physicalCameraId)
                })
            }
            val configuration = SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR,
                outputs,
                executor,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (stopped) {
                            session.close()
                            return
                        }
                        captureSession = session
                        stillCaptureAvailable = reader != null
                        try {
                            val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                addTarget(surface)
                                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                            }.build()
                            session.setRepeatingRequest(request, null, callbackHandler)
                            onStatus(
                                if (stillCaptureAvailable) "Direct physical lens preview • photo ready"
                                else "Direct physical lens preview • photo capture not supported by this camera"
                            )
                        } catch (error: Exception) {
                            onStatus("Physical lens preview request failed: ${error.message}")
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        session.close()
                        if (includePhoto && imageReader != null && !stopped) {
                            imageReader?.close()
                            imageReader = null
                            configurePhysicalSession(camera, surface, includePhoto = false)
                        } else {
                            onStatus("This device could not configure a direct preview for lens $physicalCameraId")
                        }
                    }
                }
            )
            camera.createCaptureSession(configuration)
        } catch (error: Exception) {
            if (includePhoto && imageReader != null) {
                imageReader?.close()
                imageReader = null
                configurePhysicalSession(camera, surface, includePhoto = false)
            } else {
                onStatus("Physical lens session failed: ${error.message ?: "unsupported stream"}")
            }
        }
    }

    fun capturePhoto(onComplete: (Uri?) -> Unit): Boolean {
        val camera = cameraDevice ?: return false
        val session = captureSession ?: return false
        val reader = imageReader ?: return false
        if (stopped || !stillCaptureAvailable || photoCallback != null) return false
        return try {
            photoCallback = onComplete
            val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(reader.surface)
                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            }.build()
            session.capture(request, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureFailed(
                    session: CameraCaptureSession,
                    request: android.hardware.camera2.CaptureRequest,
                    failure: android.hardware.camera2.CaptureFailure
                ) {
                    completePhoto(null)
                    onStatus("Physical lens capture failed")
                }
            }, callbackHandler)
            true
        } catch (error: Exception) {
            photoCallback = null
            onStatus("Physical lens capture failed: ${error.message}")
            false
        }
    }

    private fun completePhoto(uri: Uri?) {
        val callback = photoCallback
        photoCallback = null
        callback?.invoke(uri)
    }

    fun stop() {
        if (stopped) return
        stopped = true
        completePhoto(null)
        stillCaptureAvailable = false
        try { captureSession?.stopRepeating() } catch (_: Exception) { }
        try { captureSession?.abortCaptures() } catch (_: Exception) { }
        try { captureSession?.close() } catch (_: Exception) { }
        captureSession = null
        try { cameraDevice?.close() } catch (_: Exception) { }
        cameraDevice = null
        try { imageReader?.close() } catch (_: Exception) { }
        imageReader = null
        try { previewSurface?.release() } catch (_: Exception) { }
        previewSurface = null
        executor.shutdown()
        callbackThread.quitSafely()
    }
}
