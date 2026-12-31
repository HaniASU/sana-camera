# Sana 0.2.0 burst test results

The standalone `burst_test.cpp` ran on an Android 16 x86_64 emulator with the same code in `burst.h` that the app calls. Each test used three synthetic 198 × 146 frames. The dimensions exercised partial 16 × 16 tiles at image edges.

| Test | Result |
| --- | --- |
| Static patch with noise | Output-to-input mean squared error ratio of 0.3608, equivalent to about 39.9% lower RMS error |
| Scene shifted by four pixels between frames | Ratio of 0.3898, equivalent to about 37.6% lower RMS error |
| Fixed high-contrast edge | Edge values unchanged |
| Rectangle moving beyond the alignment search range | The reference rectangle was retained without a visible duplicate |
| Buffer integrity | Chroma data, non-reference frames, and buffer guards were unchanged |

The synthetic tests used known reference values. The measured improvements cannot predict noise reduction in real phone photos. This implementation does not merge bracketed exposures or RAW frames.

## Camera UI test

Five tests for image orientation and focus mapping passed. The app saved two Natural photos and three Merge ×3 photos, including two consecutive requests. All five exported JPEG files opened at 1392 × 1856.

| Burst | First-to-last frame interval | Reference frame | Save time from shutter press |
| --- | --- | --- | --- |
| 1 | 124.7 ms | 3 | 3.898 s |
| 2 | 82.4 ms | 2 | 3.361 s |
| 3 | 90.5 ms | 1 | 8.354 s |

The system UI lagged during testing. These three saves exceeded the two-second target and cannot establish the 95th percentile on physical devices.

## Physical device checks

1. In Automatic mode, select **Merge ×3**. Verify the merged confirmation and the reference frame number in the device report. The camera can save a single frame under resource constraints.
2. Compare static and moving subjects against Natural captures at matching dimensions and brightness.
3. Check 20 motion scenes and time 50 saves in one session. Measure noise in uniform areas and check detail at edges. Record device model, lens, and thermal conditions.
