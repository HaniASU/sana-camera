# Sana 0.1.0 single-frame test results

The debug APK was installed on an Android 16 emulator (API 36, x86_64, 2 GB RAM) with camera permission pre-granted. The test used the camera UI to switch capture paths and lenses. All five JPEGs were retrieved from `Pictures/Sana` and checked for dimensions and orientation.

| Path | Camera | File size in pixels | EXIF orientation | Observed save time |
| --- | --- | --- | --- | --- |
| Camera2 YUV Natural | Rear | 960 × 1280 | 1 | 16.73 s |
| Camera2 JPEG | Rear | 1280 × 960 | 6 | 1.75 s |
| CameraX JPEG | Rear | 1280 × 960 | 6 | 3.59 s |
| Camera2 YUV Natural | Front | 1440 × 1920 | 1 | 14.08 s |
| Camera2 YUV Natural | Front | 1440 × 1920 | 1 | 5.48 s |

All five photos opened successfully. Sana rotated the pixel data in the YUV path. Both JPEG paths embedded EXIF orientation 6, which tells compatible viewers to rotate the image 90° clockwise.

Five Gradle tests covered image orientation and focus mapping. Standalone tests passed for YUV plane layout and JPEG orientation metadata. The APK signature was verified.

The emulator launcher and system UI stalled during testing. These timings cannot establish performance on physical devices or reliably rank the capture paths. Test 30 captures each on 4 GB and 6 GB phones. Check rotation and image integrity, cover front and rear lenses and background resume, and compare matched scenes against the stock camera. Validate the HDR and Night extensions on a device that supports them.

Test APK SHA-256 `7C0C194D7B6A5021973350648B31616FA169F111C2D59605F18E5A20EABF7B9F`
