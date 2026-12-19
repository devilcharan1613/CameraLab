package com.charan.cameralab

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import android.view.TextureView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean

private val Ink = Color(0xFF07111D)
private val Panel = Color(0xFF101F2E)
private val Panel2 = Color(0xFF172A3B)
private val Mint = Color(0xFF48E0C1)
private val Muted = Color(0xFF9BB0C1)

private data class CameraInfo(
    val id: String,
    val facing: String,
    val hardware: String,
    val flash: Boolean,
    val focalLengths: String
)

class MainActivity : ComponentActivity() {
    private var cameraList by mutableStateOf<List<CameraInfo>>(emptyList())
    private var status by mutableStateOf("Waiting for camera permission")
    private var selectedId by mutableStateOf<String?>(null)
    private var permissionGranted by mutableStateOf(false)

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            permissionGranted = granted
            if (granted) loadCameras()
            else status = "Camera permission denied. Allow it to scan and preview cameras."
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        permissionGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Mint,
                    secondary = Color(0xFF79B7FF),
                    background = Ink,
                    surface = Panel,
                    onPrimary = Ink
                )
            ) {
                CameraLabScreen(
                    cameras = cameraList,
                    selected = selectedId,
                    status = status,
                    permissionGranted = permissionGranted,
                    onSelect = { selectedId = it; status = "Camera ID $it selected. Preview initializing." },
                    onRescan = { requestPermissionAndScan() },
                    onGrant = { permissionLauncher.launch(Manifest.permission.CAMERA) }
                )
            }
        }
        requestPermissionAndScan()
    }

    private fun requestPermissionAndScan() {
        permissionGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (permissionGranted) loadCameras()
        else permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    private fun loadCameras() {
        try {
            val manager = getSystemService(CAMERA_SERVICE) as CameraManager
            cameraList = manager.cameraIdList.map { id ->
                val c = manager.getCameraCharacteristics(id)
                val facing = when (c.get(CameraCharacteristics.LENS_FACING)) {
                    CameraCharacteristics.LENS_FACING_FRONT -> "Front"
                    CameraCharacteristics.LENS_FACING_BACK -> "Rear"
                    CameraCharacteristics.LENS_FACING_EXTERNAL -> "External"
                    else -> "Unknown"
                }
                val hardware = when (c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)) {
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "Legacy"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "Limited"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "Full"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "Level 3"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "External"
                    else -> "Unknown"
                }
                val focal = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                    ?.joinToString { "%.1f mm".format(it) } ?: "Not reported"
                CameraInfo(
                    id, facing, hardware,
                    c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true,
                    focal
                )
            }
            if (selectedId !in cameraList.map { it.id }) selectedId = cameraList.firstOrNull()?.id
            status = "Scan complete. ${cameraList.size} camera ID(s) exposed by Android."
        } catch (e: Exception) {
            status = "Scan error: ${e.javaClass.simpleName}: ${e.message ?: "No details"}"
        }
    }
}

@Composable
private fun CameraLabScreen(
    cameras: List<CameraInfo>,
    selected: String?,
    status: String,
    permissionGranted: Boolean,
    onSelect: (String) -> Unit,
    onRescan: () -> Unit,
    onGrant: () -> Unit
) {
    Column(
        Modifier.fillMaxSize().background(Ink).verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                painter = painterResource(R.drawable.cameralab_logo),
                contentDescription = "CameraLab logo",
                tint = Color.Unspecified,
                modifier = Modifier.size(54.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("CameraLab", color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.Bold)
                Text("Camera diagnostics • OnePlus 10R", color = Muted, fontSize = 12.sp)
            }
            Box(
                Modifier.clip(CircleShape).background(Color(0xFF143D3B)).padding(horizontal = 11.dp, vertical = 7.dp)
            ) { Text("BETA", color = Mint, fontSize = 10.sp, fontWeight = FontWeight.Bold) }
        }

        Spacer(Modifier.height(22.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            StatTile("CAMERAS", cameras.size.toString(), Modifier.weight(1f))
            StatTile("SELECTED", selected ?: "None", Modifier.weight(1f))
            StatTile("ACCESS", if (permissionGranted) "Allowed" else "Off", Modifier.weight(1f))
        }

        Spacer(Modifier.height(18.dp))
        Text("LIVE CAMERA TEST", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(9.dp))
        Box(
            Modifier.fillMaxWidth().height(245.dp).clip(RoundedCornerShape(22.dp))
                .background(Color(0xFF03080E)).border(1.dp, Color(0xFF244052), RoundedCornerShape(22.dp)),
            contentAlignment = Alignment.Center
        ) {
            if (permissionGranted && selected != null) {
                CameraPreview(cameraId = selected, modifier = Modifier.fillMaxSize())
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.CameraAlt, null, tint = Muted, modifier = Modifier.size(42.dp))
                    Spacer(Modifier.height(8.dp))
                    Text("Select a camera to start preview", color = Muted)
                }
            }
            Box(
                Modifier.align(Alignment.TopStart).padding(12.dp)
                    .clip(CircleShape).background(Color(0xCC0C1B28)).padding(horizontal = 10.dp, vertical = 6.dp)
            ) { Text(if (selected == null) "NO CAMERA" else "CAMERA ID $selected", color = Mint, fontSize = 10.sp) }
        }
        Spacer(Modifier.height(8.dp))
        Text("If the preview stays black, note the selected camera ID and compare it with the stock Camera app.", color = Muted, fontSize = 11.sp)

        Spacer(Modifier.height(20.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Detected camera IDs", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            FilledTonalButton(onClick = onRescan, contentPadding = PaddingValues(horizontal = 13.dp, vertical = 8.dp)) {
                Icon(Icons.Default.Refresh, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(5.dp))
                Text("Rescan")
            }
        }
        Spacer(Modifier.height(9.dp))
        if (!permissionGranted) {
            InfoPanel("Camera permission required", "Allow access so CameraLab can discover camera IDs and run the live preview.", "Grant permission", onGrant)
        } else if (cameras.isEmpty()) {
            InfoPanel("No camera IDs found", "Try scanning again. If the issue continues, Android may not be exposing the camera service.", "Rescan", onRescan)
        } else {
            cameras.forEach { camera ->
                CameraCard(camera, selected == camera.id) { onSelect(camera.id) }
                Spacer(Modifier.height(9.dp))
            }
        }

        Spacer(Modifier.height(10.dp))
        InfoPanel("Diagnostic status", status, null, null)
        Spacer(Modifier.height(14.dp))
        Text(
            "Important: Android may expose multiple physical lenses through one logical camera. CameraLab can only select IDs exposed by the phone. It cannot repair firmware or hardware faults.",
            color = Muted, fontSize = 11.sp, lineHeight = 16.sp
        )
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun StatTile(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier.clip(RoundedCornerShape(14.dp)).background(Panel).padding(11.dp)) {
        Text(label, color = Muted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(5.dp))
        Text(value, color = Mint, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun CameraCard(camera: CameraInfo, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(if (selected) Color(0xFF123B38) else Panel)
            .border(1.dp, if (selected) Mint else Color(0xFF1C3446), RoundedCornerShape(16.dp))
            .clickable(onClick = onClick).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(Panel2), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.CameraAlt, null, tint = Mint)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("${camera.facing} camera • ID ${camera.id}", color = Color.White, fontWeight = FontWeight.SemiBold)
            Text("Hardware ${camera.hardware}  •  Flash ${if (camera.flash) "Yes" else "No"}", color = Muted, fontSize = 11.sp)
            Text("Focal length: ${camera.focalLengths}", color = Muted, fontSize = 11.sp)
        }
        Text(if (selected) "ACTIVE" else "TEST", color = if (selected) Mint else Color(0xFF86A0B3), fontSize = 10.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun InfoPanel(title: String, body: String, action: String?, onAction: (() -> Unit)?) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Panel).padding(14.dp)) {
        Text(title, color = Mint, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        Spacer(Modifier.height(5.dp))
        Text(body, color = Color(0xFFD2DDE6), fontSize = 12.sp, lineHeight = 17.sp)
        if (action != null && onAction != null) {
            Spacer(Modifier.height(9.dp))
            OutlinedButton(onClick = onAction) { Text(action) }
        }
    }
}

@Composable
private fun CameraPreview(cameraId: String, modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            TextureView(ctx).apply {
                surfaceTextureListener = PreviewSurfaceListener(ctx, cameraId)
            }
        },
        update = { view ->
            val listener = view.surfaceTextureListener
            if (listener !is PreviewSurfaceListener || listener.cameraId != cameraId) {
                (listener as? PreviewSurfaceListener)?.close()
                view.surfaceTextureListener = PreviewSurfaceListener(context, cameraId)
                if (view.isAvailable) (view.surfaceTextureListener as PreviewSurfaceListener).start(view)
            }
        }
    )
}

private class PreviewSurfaceListener(
    private val context: Context,
    val cameraId: String
) : TextureView.SurfaceTextureListener {
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private val closed = AtomicBoolean(false)

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        startWithSurface(surface)
    }

    fun start(view: TextureView) {
        view.surfaceTexture?.let { startWithSurface(it) }
    }

    private fun startWithSurface(texture: SurfaceTexture) {
        if (closed.get()) return
        try {
            thread = HandlerThread("CameraLabPreview").also { it.start() }
            handler = Handler(thread!!.looper)
            val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (closed.get()) { camera.close(); return }
                    device = camera
                    texture.setDefaultBufferSize(1280, 720)
                    val output = Surface(texture)
                    try {
                        camera.createCaptureSession(listOf(output), object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(configured: CameraCaptureSession) {
                                if (closed.get()) { configured.close(); return }
                                session = configured
                                try {
                                    val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                                        addTarget(output)
                                        set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                                        set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                                    }.build()
                                    configured.setRepeatingRequest(request, null, handler)
                                } catch (_: Exception) { close() }
                            }
                            override fun onConfigureFailed(failed: CameraCaptureSession) { failed.close() }
                        }, handler)
                    } catch (_: Exception) { close() }
                }
                override fun onDisconnected(camera: CameraDevice) { camera.close(); device = null }
                override fun onError(camera: CameraDevice, error: Int) { camera.close(); device = null }
            }, handler)
        } catch (_: Exception) { close() }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit
    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean { close(); return true }
    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        try { session?.close() } catch (_: Exception) {}
        try { device?.close() } catch (_: Exception) {}
        session = null
        device = null
        thread?.quitSafely()
        thread = null
        handler = null
    }
}
