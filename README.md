# CameraLab

CameraLab is a native Android camera app with a camera-first shooting interface and a Camera2 capability inspector. It is intended to help inspect Android camera metadata and diagnose preview problems, including on the OnePlus 10R (CPH2423).

## Implemented features

### Camera experience

- Fullscreen CameraX live preview with a camera-style shutter dock.
- Inset-aware top and bottom controls, with subtle safe-area borders.
- Photo and standard video modes.
- Individually labeled quick selectors for CameraX-selectable camera IDs.
- A camera inventory panel that lists each Android camera ID in its own card, including ID, facing, focal-length metadata and openability.
- Physical sensors nested inside logical cameras are listed separately with their parent logical camera ID. These entries are informational unless Android exposes them as independently openable camera devices.
- Zoom, exposure compensation, flash, tap-to-focus and a 3x3 composition grid.
- Photo resolution targets (4 MP, 8 MP and 12 MP), aspect-ratio choices and 3/5/10-second capture timer.
- CameraLab gallery list for photos and videos saved into its own media folders.

### Advanced capture

- Video quality choices (SD, HD, FHD and UHD), with CameraX quality fallback where needed.
- Video pause, resume and stop controls.
- Camera2-reported frame-rate controls for standard video capture.
- Electronic and optical stabilization toggles only when the selected camera reports support.
- Slow-motion mode using a Camera2 constrained high-speed capture session and MediaRecorder. It offers only fixed high-speed profiles reported by the selected camera (120 FPS or higher). Slow-motion recording is currently silent.
- RAW/DNG capture for cameras that report RAW_SENSOR support.
- Camera2 manual-control interface for ISO, exposure time, focus distance and white balance. Availability and effect depend on the device's Camera2 implementation.

### Diagnostics

- Camera ID discovery and focal-length-based lens labels.
- Camera and physical-sensor inventory, including facing, focal lengths, pixel-array size, hardware level, flash, autofocus metadata and reported capabilities.
- Preview frame health monitoring and a manual CameraX recovery action.
- Selected-camera metadata report.

CameraLab can report Android-exposed metadata, but metadata access is not a physical sensor health test and cannot prove that a camera module is electrically or optically healthy.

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

## Validation status

The repository's GitHub Actions workflow builds the debug APK with `gradle assembleDebug` and uploads it as a workflow artifact. A successful build verifies compilation and packaging only. It does not replace on-device tests of preview, capture, camera switching, high-speed recording, RAW capture, audio or stabilization.

No automated unit, integration or UI test suite is currently configured. Physical-device validation is still required, especially for high-speed recording profiles and camera preview recovery on the OnePlus 10R.

## Important limitations

- CameraX can open only camera IDs exposed as usable CameraX cameras. Some physical lenses are represented inside a logical multi-camera and cannot necessarily be selected independently.
- Camera labels inferred from focal lengths are estimates, not guaranteed hardware identities.
- Slow-motion capture depends on a device-advertised constrained high-speed configuration. If the selected camera reports no supported 120+ FPS profile, slow motion is unavailable. Current slow-motion recordings do not include audio.
- Manual exposure, ISO, focus, white balance, stabilization and frame-rate requests are hardware-dependent and may be ignored or rejected.
- Video quality options may fall back to a supported resolution.
- The gallery lists only media saved by CameraLab in its own Pictures and Movies folders. It does not scan the user's entire device gallery or provide destructive delete operations.
- Camera preview recovery can rebind CameraX use cases, but cannot fix a vendor firmware, driver or physical hardware fault.

## Privacy and safety

CameraLab requests camera permission and microphone permission for standard video audio when granted. Slow-motion recording currently runs without audio. The app does not upload captures or send camera data to a server. It does not modify firmware, flash partitions or camera calibration. Saved media remains in Android MediaStore.
