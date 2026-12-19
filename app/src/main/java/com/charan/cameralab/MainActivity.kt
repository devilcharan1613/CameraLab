package com.charan.cameralab

import android.Manifest
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

private data class CameraInfo(
    val id: String,
    val facing: String,
    val hardware: String,
    val flash: Boolean,
    val focalLengths: String
)

class MainActivity : ComponentActivity() {
    private var cameraList by mutableStateOf<List<CameraInfo>>(emptyList())
    private var status by mutableStateOf("Ready to scan camera IDs")
    private var selectedId by mutableStateOf<String?>(null)

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                loadCameras()
            } else {
                status = "Camera permission was denied. Grant it to scan camera IDs."
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF42D6C8),
                    secondary = Color(0xFF75B8FF),
                    background = Color(0xFF08111B),
                    surface = Color(0xFF122130)
                )
            ) {
                CameraLabScreen(
                    cameras = cameraList,
                    selected = selectedId,
                    status = status,
                    onSelect = { id ->
                        selectedId = id
                        status = "Selected Camera ID $id. Live preview is not implemented in this build."
                    },
                    onRescan = { requestPermissionAndScan() }
                )
            }
        }

        requestPermissionAndScan()
    }

    private fun requestPermissionAndScan() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            loadCameras()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun loadCameras() {
        try {
            val manager = getSystemService(CAMERA_SERVICE) as CameraManager
            cameraList = manager.cameraIdList.map { id ->
                val characteristics = manager.getCameraCharacteristics(id)

                val facing = when (characteristics.get(CameraCharacteristics.LENS_FACING)) {
                    CameraCharacteristics.LENS_FACING_FRONT -> "Front"
                    CameraCharacteristics.LENS_FACING_BACK -> "Rear"
                    CameraCharacteristics.LENS_FACING_EXTERNAL -> "External"
                    else -> "Unknown"
                }

                val hardware = when (
                    characteristics.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)
                ) {
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "Legacy"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "Limited"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "Full"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "Level 3"
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "External"
                    else -> "Unknown"
                }

                val focalLengths = characteristics
                    .get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                    ?.joinToString { "%.1f mm".format(it) }
                    ?: "Not reported"

                CameraInfo(
                    id = id,
                    facing = facing,
                    hardware = hardware,
                    flash = characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true,
                    focalLengths = focalLengths
                )
            }
            status = "Found ${cameraList.size} camera ID(s). Select one to inspect."
        } catch (exception: Exception) {
            status = "Camera scan failed: ${exception.javaClass.simpleName}: ${exception.message ?: "No details"}"
        }
    }
}

@Composable
private fun CameraLabScreen(
    cameras: List<CameraInfo>,
    selected: String?,
    status: String,
    onSelect: (String) -> Unit,
    onRescan: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = Color(0xFF08111B)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(20.dp)
        ) {
            Text(
                text = "CAMERALAB",
                style = MaterialTheme.typography.headlineMedium,
                color = Color(0xFF42D6C8)
            )
            Text(
                text = "OnePlus 10R camera selector & inspector",
                color = Color(0xFF9DB1C2)
            )

            Spacer(Modifier.height(18.dp))

            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF122130))
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        "DIAGNOSTIC STATUS",
                        color = Color(0xFF42D6C8),
                        style = MaterialTheme.typography.labelLarge
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(status, color = Color.White)
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = onRescan,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Rescan cameras")
                    }
                }
            }

            Spacer(Modifier.height(18.dp))
            Text(
                "DETECTED CAMERA IDS (${cameras.size})",
                color = Color.White,
                style = MaterialTheme.typography.titleMedium
            )
            Spacer(Modifier.height(8.dp))

            if (cameras.isEmpty()) {
                Text(
                    "No camera IDs detected yet. Grant camera permission and tap Rescan.",
                    color = Color.LightGray
                )
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    items(cameras) { camera ->
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(camera.id) },
                            colors = CardDefaults.cardColors(
                                containerColor = if (selected == camera.id) {
                                    Color(0xFF17463F)
                                } else {
                                    Color(0xFF122130)
                                }
                            ),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Column(Modifier.padding(14.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        "${camera.facing} camera · ID ${camera.id}",
                                        color = Color.White,
                                        style = MaterialTheme.typography.titleMedium,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (selected == camera.id) {
                                        Text("SELECTED", color = Color(0xFF42D6C8))
                                    }
                                }
                                Text("Hardware level: ${camera.hardware}", color = Color(0xFFB7C8D6))
                                Text(
                                    "Flash: ${if (camera.flash) "Available" else "Not reported"}",
                                    color = Color(0xFFB7C8D6)
                                )
                                Text("Focal lengths: ${camera.focalLengths}", color = Color(0xFFB7C8D6))
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Text(
                "Android may expose multiple physical lenses through one logical camera. " +
                    "This initial build discovers camera IDs; live preview and capture are planned next.",
                color = Color(0xFF8EA4B6),
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}
