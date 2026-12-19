# CameraLab

Native Android camera-ID inspector, initially targeted at the OnePlus 10R (CPH2423).

## Included in this initial build
- Kotlin + Jetpack Compose
- Camera2 CameraManager discovery
- Lists camera IDs, front/rear/external facing, hardware support level, flash availability and focal lengths
- Rescan and select a detected camera ID
- Runtime camera permission handling

## Current limitations
This first build discovers camera IDs only. It does not yet open a live preview, capture photos or video, or prove whether a camera module is healthy. Android may expose multiple physical lenses through one logical camera, so macro/ultra-wide may not appear as separate IDs.

## Build locally
Open the project in Android Studio with JDK 17, sync Gradle, connect an Android device with USB debugging enabled, and run the app.

- Minimum Android: API 26
- Compile/target SDK: 35
- Application ID: com.charan.cameralab

## Safety
CameraLab does not modify firmware, flash partitions, or change camera calibration. It only requests camera permission and reads public Camera2 characteristics.
