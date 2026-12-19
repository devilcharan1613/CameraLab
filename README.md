# CameraLab

CameraLab is a native Android camera app and Camera2 capability inspector. The project is intended to help inspect Android camera exposure and metadata, including on the OnePlus 10R (CPH2423).

## Implemented features

- CameraX live preview and front/rear camera selection.
- Camera ID discovery and lens labels derived from Android focal-length metadata.
- Photo capture to `Pictures/CameraLab`.
- Video recording to `Movies/CameraLab`, with optional audio when microphone permission is granted.
- Tap-to-focus and a 3x3 composition grid.
- Zoom, exposure compensation and photo flash controls.
- Camera2 manual-control interface for ISO, exposure time, focus distance and white balance. Availability and effect depend on the device's Camera2 implementation.
- Camera2 camera and physical-sensor inventory, including facing, focal lengths, pixel-array size, hardware level, flash, autofocus metadata and reported capabilities.
- Video quality choices (SD, HD, FHD and UHD), using CameraX quality fallback when needed.
- Video pause, resume and stop controls.
- In-app list of media saved by CameraLab, with an action to open each item in a compatible viewer.

## Build

- Android Gradle Plugin: 8.7.3
- Kotlin: 2.0.21
- Gradle: 8.9
- JDK: 17
- Minimum Android: API 26
- Compile/target SDK: 35
- Application ID: `com.charan.cameralab`

Build a debug APK with:

```bash
gradle assembleDebug
```

The APK output is:

```
app/build/outputs/apk/debug/app-debug.apk
```

## Important limitations

CameraLab can report Android-exposed camera metadata, but it cannot prove that a physical camera module is electrically or optically healthy. Some physical lenses are represented by a logical camera and may not be independently selectable. Lens labels are estimates, not guaranteed hardware identities.

Manual exposure, ISO, focus and white balance controls are hardware-dependent and may be ignored or rejected by the device. Video quality options may fall back to a supported resolution. High-frame-rate, slow-motion, timelapse, RAW/DNG capture, advanced codec selection and stabilization controls are not currently implemented.

The gallery lists only media saved by CameraLab in its own Pictures and Movies folders. It does not scan the user's full device gallery or provide destructive delete operations.

## Privacy and safety

CameraLab requests camera permission and microphone permission only for video audio. It does not upload captures or send camera data to a server. It does not modify firmware, flash partitions or camera calibration. Saved media remains in Android MediaStore.
