package com.charan.cameralab

import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface
import android.view.TextureView
import androidx.annotation.RequiresApi
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Streams one physical sensor from its parent logical camera.
 *
 * Android does not allow physical-only camera IDs to be passed to openCamera().
 * The logical parent is opened and the preview output is routed to the selected
 * physical ID through OutputConfiguration.setPhysicalCameraId().
 */
@RequiresApi(Build.VERSION_CODES.Q)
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
    @Volatile private var surfaceTexture: SurfaceTexture? = null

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

        if (textureView.isAvailable) {
            textureView.surfaceTexture?.let(::openPhysicalPreview)
        }
    }

    private fun openPhysicalPreview(texture: SurfaceTexture) {
        if (stopped || cameraDevice != null) return

        try {
            val physicalCharacteristics = cameraManager.getCameraCharacteristics(physicalCameraId)
            val streamMap = physicalCharacteristics.get(
                CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP
            )
            val sizes = streamMap?.getOutputSizes(SurfaceTexture::class.java).orEmpty()
            val previewSize = choosePreviewSize(sizes)
            texture.setDefaultBufferSize(previewSize.width, previewSize.height)
            surfaceTexture = texture

            val surface = Surface(texture)
            previewSurface = surface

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
                        configurePhysicalSession(camera, surface)
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                        if (cameraDevice === camera) cameraDevice = null
                        onStatus("Selected physical lens disconnected")
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        camera.close()
                        if (cameraDevice === camera) cameraDevice = null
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
        return sizes
            .filter { it.width <= 1920 && it.height <= 1080 }
            .maxByOrNull { it.width.toLong() * it.height.toLong() }
            ?: sizes.minByOrNull {
                kotlin.math.abs(it.width - 1280) + kotlin.math.abs(it.height - 720)
            }
            ?: Size(1280, 720)
    }

    private fun configurePhysicalSession(camera: CameraDevice, surface: Surface) {
        try {
            val output = OutputConfiguration(surface).apply {
                setPhysicalCameraId(physicalCameraId)
            }
            val sessionConfiguration = SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR,
                listOf(output),
                executor,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (stopped) {
                            session.close()
                            return
                        }
                        captureSession = session
                        try {
                            val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                addTarget(surface)
                                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                                set(
                                    CaptureRequest.CONTROL_AF_MODE,
                                    CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                                )
                                set(
                                    CaptureRequest.CONTROL_AE_MODE,
                                    CaptureRequest.CONTROL_AE_MODE_ON
                                )
                            }.build()
                            session.setRepeatingRequest(request, null, callbackHandler)
                            onStatus("Live preview: physical lens $physicalCameraId")
                        } catch (error: Exception) {
                            onStatus("Physical lens preview request failed: ${error.message}")
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        session.close()
                        onStatus("This device could not configure a direct preview for lens $physicalCameraId")
                    }
                }
            )
            camera.createCaptureSession(sessionConfiguration)
        } catch (error: Exception) {
            onStatus("Physical lens session failed: ${error.message ?: "unsupported stream"}")
        }
    }

    fun stop() {
        if (stopped) return
        stopped = true
        try { captureSession?.stopRepeating() } catch (_: Exception) { }
        try { captureSession?.abortCaptures() } catch (_: Exception) { }
        try { captureSession?.close() } catch (_: Exception) { }
        captureSession = null
        try { cameraDevice?.close() } catch (_: Exception) { }
        cameraDevice = null
        try { previewSurface?.release() } catch (_: Exception) { }
        previewSurface = null
        surfaceTexture = null
        executor.shutdown()
        callbackThread.quitSafely()
    }
}
