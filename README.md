# Sana Camera

Sana is an Android camera and photo editor for Android 10 and later. It supports Camera2 capture, a CameraX compatibility mode, and on-device image processing.

## Camera

- **Magic Shot** opens the editor after capture and keeps the saved original. It offers three edits alongside the original and recommends one based on scene brightness and whether a person was detected. Tap Magic Shot again to save directly. The choice is remembered.
- **Perfect Moment** watches the largest visible face for up to 22 seconds. Face the camera, keep both eyes open, smile, and hold still. Three consecutive qualifying readings trigger one shot. Tap the timer again to cancel or press the shutter for a manual shot. The timer expires without taking a photo. The smile and eye detector passed on the Android 16 emulator, but the full automatic shutter test timed out.
- Tap the scene to focus on supported lenses. Use the exposure slider, tap the EV value to reset it, or use the lock to hold exposure. The Camera2 viewfinder and histogram show the preview before edits.
- Tap the thumbnail to edit the last photo or press and hold to open it in the device viewer. The photo button at the top opens the system photo picker.

## Editor

| Tool | What it does |
| --- | --- |
| Enhance | Balances lighting and adjusts local contrast. Hold **Hold to compare** to check the original. |
| Virtual Sun | Adds warm, directional lighting. Tap the image to move the light source and adjust the amount. |
| Cinematic Portrait | Softens the background around detected people and applies cinematic color grading. If the app cannot detect a person reliably, the mode appears as **Cinema** and applies color grading only. |
| Social Ready | Exports a full image, a 1080 × 1350 post, a 1080 × 1920 story, or a 1080 × 1080 square. Profile mode uses a circular preview guide and exports a square file. Drag to reframe. |

**Save copy** exports the selected edit. **Save 3** exports all three edits at the current crop. **Share** saves a copy and opens the Android share sheet. Look for exported files in `Pictures/Sana`.

Face detection, segmentation, and editing run on the device. The face detector does not save preview frames. Hair and busy backgrounds can affect segmentation. Previews are downscaled, and edited exports are limited by available memory and capped at 8 megapixels. The capture retains its original resolution.

## Capture paths

- **Automatic** uses Camera2 and selects YUV or JPEG based on the lens. Natural and Neutral are single-frame modes. Natural applies a light tone curve. Direct JPEG retains the camera manufacturer's processing.
- **Merge ×3** aligns and combines three YUV frames up to 6 megapixels. It selects a sharp reference, reduces the contribution of moving areas, and keeps the reference frame's color. Sana saves one frame if a burst is unavailable or memory or thermal limits are reached. Merge ×3 uses a single exposure across the burst.
- **RAW** saves a single sensor DNG on supported lenses, up to 12.6 megapixels. Sana saves the DNG first and can create a half-width, half-height JPEG preview using the sensor's Bayer pattern and color metadata. Sensor shading, missing metadata, or memory constraints can affect the preview.
- **CameraX compatibility** provides basic capture and offers manufacturer HDR or Night extensions when the lens supports them. Touch focus, the histogram, and exposure controls depend on the selected capture path and device.

The device report shows advertised camera capabilities, timing for up to 50 successful saves in the latest lens and mode, and the highest sampled PSS after saving. PSS samples do not measure peak allocation. Validate image quality, thermal behavior, and performance on physical phones. See the [single-frame results](tests/RESULTS.md) and [burst results](tests/PHASE2.md).

## Build and test

Open this project in Android Studio or use the Gradle wrapper. Install a JDK supported by Gradle 9.7.1 and Android Gradle Plugin 9.4.1, Android SDK 36, NDK 28.2.13676358, and CMake 3.22.1.

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest
```

On Linux or macOS, use `./gradlew` with the same tasks. Gradle writes the debug APK to `app/build/outputs/apk/debug/app-debug.apk`. It supports arm64-v8a, armeabi-v7a, and x86_64. The project contains no Google Play upload or app signing private key. The debug build uses Android's local debug signing configuration. For Play distribution, follow the [Android app signing guide](https://developer.android.com/studio/publish/app-signing).

The separate Android test APK contains `StudioSmoke`. To run it, install both APKs on a test emulator and provide the 512 × 512 `astronaut.png` fixture distributed with scikit-image. The test writes a JPEG to `Pictures/Sana`.

```sh
adb push astronaut.png /data/local/tmp/fixture.png
adb shell run-as com.sana.camera mkdir -p files
adb shell run-as com.sana.camera cp /data/local/tmp/fixture.png files/fixture.png
adb shell am instrument -w com.sana.camera.test/com.sana.camera.StudioSmoke
```

The standalone C++ tests in `tests/` use C++17. Compile the JPEG orientation test with `FrameProcessor.kt` and the Android SDK on the classpath. The app uses the bundled [ML Kit face detector](https://developers.google.com/ml-kit/vision/face-detection/android) and [selfie segmentation model](https://developers.google.com/ml-kit/vision/selfie-segmentation/android).
