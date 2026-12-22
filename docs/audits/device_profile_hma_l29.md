# Camera profile — Huawei Mate 20 (HMA-L29)

Source: `adb shell dumpsys media.camera` → `camera_dumpsys_raw.txt` (repo root, 7809 lines), read-only, plus app source inspection. No test shots yet — every field below is what the HAL reports, not what the sensor does. Fields the dump does not contain are listed as gaps, never guessed.

## Device

| Field | Value |
|---|---|
| Model | HMA-L29 (Mate 20) |
| Build | `HMA-L29 10.1.0.298(AUSC636E4R3P4)`, EmotionUI_11.0.0 |
| Android | 10 (API 29) |
| HAL | Camera Provider legacy/0 (v2.5), 5 devices, HAL3.4 |
| Serial | 3ST0219102001674 |

## Camera inventory

| # | Role | Focal (mm) | Sensor (mm) | Array (px) | Pitch (µm) | Aperture | OIS | RAW stream | Sens range | Expo range | Max analog |
|---|---|---|---|---|---|---|---|---|---|---|---|
| 0 | logical BACK (default) | 4.75 | 4.6 × 3.4 | 3968 × 2976 | ≈1.15 | f/1.8 | `[1]` ON-only | no | 50–3500 | 10 µs – 1 s | 1600 |
| 1 | FRONT | 3.84 | 5.632 × 4.224 | 5632 × 4224 | 1.00 | f/2.0 | `[0]` OFF-only | no | 50–3200 | 100 µs – 1 s | 3200 |
| 2 | BACK physical (main) | 4.75 | 4.6 × 3.4 | 3968 × 2976 | ≈1.15 | f/1.8 | `[0]` OFF-only | **yes** (RAW16) | 50–3500 | 10 µs – 1 s | 1600 |
| 3 | BACK physical (ultra-wide) | 2.26 | 6.6 × 5.4 | 4608 × 3456 | 1.43–1.56 | f/2.2 | `[0]` OFF-only | **yes** (RAW16) | 50–3500 | 10 µs – 1 s | 1600 |
| 4 | BACK physical ("tele") | 3.95 | 4.592 × 3.4496 | 3264 × 2448 | ≈1.41 | f/2.4 | `[0]` OFF-only | no | 50–3500 | 10 µs – 1 s | 1600 |

- Logical camera 0 lists `physicalIds = [50 0 51 0 52 0]` (UTF-16 bytes) → physical cameras **2, 3, 4**.
- Bayer: all BGGR. White level 4095 (12-bit) where listed.
- AE modes: cam 0/2 `[0 1 2 3]` (OFF / ON / ON_ALWAYS_FLASH / ON_AUTO_FLASH); cam 1 `[0 1]`.
- AE target-FPS ranges (all 5 cameras, int32[18] = 9 pairs): `(12,15) (15,15) (14,20) (20,20) (24,24) (14,25) (25,25) (14,30) (30,30)`. No 60 fps photo-AE range. Vendor `videoFpsSupported [120 60]` (video only).
- Scene modes (cam 0): byte[14] `[1 2 3 4 5 6 7 8 9 12 15 33 34 17]`.
- Video stabilization: `[0 1]` (OFF/ON), vendor `hwVideoStabilizationDefaultOn = 1`.
- tonemap / edge / noiseReduction / aberrationCorrection modes: all `[0 1 2]` (OFF / FAST-ish / HIGH_QUALITY-ish; tonemap = OFF / CONTRAST_CURVE / GAMMA_VALUE).
- Vendor equivalent focal: `hw-equivalent-focus = 27` (main = 27 mm equiv).

## Rear lens comparison vs 1× (main)

Light per exposure ∝ sensor area / N². Stops = log2(ratio vs main).

| Lens | Area (mm²) | Diag (mm) | N | Total stops vs 1× | Per-pixel stops vs 1× |
|---|---|---|---|---|---|
| main (cam 0/2) | 15.64 | 5.72 | f/1.8 | 0 (ref) | 0 (ref) |
| ultra-wide (cam 3) | 35.64 | 8.53 | f/2.2 | **+0.61** | +0.05 (width pitch) |
| "tele" (cam 4) | 15.84 | 5.74 | f/2.4 | **−0.81** | −0.25 |
| front (cam 1) | 23.79 | 7.04 | f/2.0 | +0.30 | −0.71 |

Pitch method: physicalSize / array, per axis. UW axes disagree (1.43 vs 1.56 µm, 9 %) — see surprises. Inch equivalents via 16 mm-diag rule (main ≈ 1/2.8″) conflict with commonly cited 1/2.3″ specs; raw mm above is authoritative, inch is not used further.

## Capabilities

- **No camera reports `MANUAL_SENSOR`.** Exposure/sensitivity ranges exist, but `SENSOR_EXPOSURE_TIME` / `SENSOR_SENSITIVITY` requests are best-effort (Camera2Controls sets them via `Camera2CameraControl`, `runCatching` swallows rejection). Manual exposure may silently no-op.
- **RAW capability only on cams 2 and 3** (stream format 32 RAW16 present). Cam 0 lists `availableRawSizes 3968×2976` but has no RAW capability/stream. Cam 1/4 list `availableRawSizes` too, no RAW stream.
- OIS: only logical cam 0 exposes `[1]` (ON, cannot disable). Physical 2/3/4 and front expose `[0]` (OFF only). OIS on/off cannot be tested through physical cameras.
- HDR: the HDR mode/config surface and `CONTROL_VIDEO_HDR_MODE` request path were removed (they were API 33+ no-ops on this API 29 device).
- All cams: BACKWARD_COMPATIBLE; cam 0 additionally MANUAL_POST_PROCESSING, CONSTRAINED_HIGH_SPEED, LOGICAL_MULTI_CAMERA, DEPTH_OUTPUT. **No RAW_SENSOR / MANUAL_SENSOR / MANUAL_WB on any camera.**

## Huawei vendor surface

Sections in dump: `com.huawei.capture.metadata` (741 entries), `com.huawei.device.capabilities` (589), `android.huawei.stream.info` (10), `android.huawei.stream.parameters`, `android.huawei.device.parameters`.

Notable `com.huawei.capture.metadata` keys: `hw-image-denoise`, `imagePostProcessMode`, `contrast/saturation/brightness/sharpnessValue`, `hw-exposure-time` (rational), `manualFocus`, `burst-delay-ms`, `quadraRemosaicHdMode`, `hdrMovieMode`, `dualSensorMode`, `multiCameraMask`, `android.histar.raw2yuv`, `target-coordinates-offset`.

Notable `com.huawei.device.capabilities`: `hwMaxPreviwResolution 3968×2976`, `supported_iso_values`, `device_sensor_position`, `sensorSyncType CALIBRATED`, `professionalModeSupported 1`, `hw-dynamic-iso-range-supported 1`, `exposureHintSupported 1`.

These are vendor-private keys. Writable only with exact key name + section metadata (hidden/Huawei SDK path); not part of standard `CaptureRequest`. Listed, not assumed usable.

## App pipeline alignment

- **Camera IDs**: CameraX default — logical 0 (back) / 1 (front). Physical pinning exists: `CameraSelectors.forPosition(position, zoomLensId)` matches `Camera2CameraInfo.cameraId`. Used by zoom presets below 1× only.
- **Zoom presets** (`ZoomPresets`): lens factors from focal lengths — UW 2.26/4.75 = 0.476 → real `0.5x` lens switch; cam 4 3.95/4.75 = 0.832 ≥ `MAIN_LENS_TOLERANCE 0.75` → collapses to `1x`. Row = `[0.5, 1, 2, 3, 5]`; 2×/3×/5× are digital crop on main. **The 8 MP cam 4 is never selected.**
- **Formats**: key photo `ImageCapture` JPEG, `CAPTURE_MODE_MINIMIZE_LATENCY`, 4:3 closest-higher than `CameraResolution` target (CIF 352×288 … UHD 3840×2880). Motion frames `ImageAnalysis` YUV_420_888, target HD_720 (960×720), `STRATEGY_KEEP_ONLY_LATEST`. Video `VideoCapture` `Quality.HIGHEST`.
- **Request keys actually set** (`Camera2Controls`): `CONTROL_AE_MODE`, `SENSOR_EXPOSURE_TIME`, `SENSOR_SENSITIVITY`, `CONTROL_AE_EXPOSURE_COMPENSATION`, `CONTROL_AE_TARGET_FPS_RANGE` (only ranges the device advertised — `(24,24)` exists, so a 24 fps target is representable; unsupported rates clamp to the nearest advertised band). HDR is no longer set.
- **Never set**: `NOISE_REDUCTION_MODE`, `EDGE_MODE`, `TONEMAP_MODE`, `COLOR_CORRECTION_*`, `SCENE_MODE`, `CONTROL_ZOOM_RATIO`, OIS control → HAL defaults apply.
- **TotalCaptureResult: now captured for enhancement metadata.** `CameraManager` registers a Camera2 `CaptureCallback` and keeps the latest `TotalCaptureResult`; `shotMeta()` snapshots ISO (`SENSOR_SENSITIVITY`), exposure (`SENSOR_EXPOSURE_TIME`) and lens classification at shutter time, and `PhotoCapture` passes that `ShotMeta` to the enhancer. `CaptureResult` is still not taken from the `ImageCapture` callback itself, and AWB gains are not read. If no result has arrived yet, `ShotMeta.missing()` falls back to a default ISO and the zoom factor.

## Surprises / limitations

1. **No `MANUAL_SENSOR` anywhere** — advertised ISO/exposure ranges may be unwritable. Manual exposure UI is best-effort and may silently no-op on this device.
2. **OIS visible only on logical camera 0, as ON-only**; physical cams report OFF-only. Cannot toggle OIS per-lens from the app.
3. **Cam 4 focal conflict**: 3.95 mm < main 4.75 mm implies *wider*-than-main FOV, contradicting a 2× tele role. `ZoomPresets` already collapses it to 1× ("second rear camera at ~0.76x shows no visible difference"). Either Huawei misreports focal, or this "tele" is not optically 2×. Digital 2× crop is what ships today.
4. **UW physicalSize vs array mismatch** (9 % per-axis pitch spread): declared 6.6×5.4 mm vs 4608×3456 px can't both be exact. Light math uses width pitch; treat UW pitch as ±5 %.
5. **Cam 0 `availableRawSizes` without RAW capability/stream** — the tag is a leftover; RAW capture works only on cams 2/3.
6. **HDR removed**: the old `CONTROL_VIDEO_HDR_MODE` request path (API 33+ only, dead on API 29) and its config/state fields were deleted.
7. **No 60 fps photo-AE range** — max fixed photo AE is `(30,30)`; 60/120 exists only via vendor `videoFpsSupported`. Frame-rate requests now clamp to the nearest advertised band only, so 60 fps is never sent.
8. **Per-shot capture results unavailable** (see above) — no ISO/exposure/lens feedback loop today.
9. **Vendor post-process keys exist** (`imagePostProcessMode`, `hw-image-denoise`, brightness/saturation/contrast) but are Huawei-private; standard Camera2 path cannot set them.

## Gaps — need real test shots (nothing filled by guessing)

| # | Gap | How to close |
|---|---|---|
| 1 | Noise floor σ per lens at ISO 50/100/400/1600/3500 | Flat-field shots (lens cap on / uniform wall), RAW on cams 2/3 where possible |
| 2 | Does manual exposure actually stick? | Set `SENSOR_EXPOSURE_TIME`/`SENSOR_SENSITIVITY`, read back via logcat + compare output brightness |
| 3 | RAW/DNG viability on cams 2/3 | Capture RAW16, verify `android.histar.raw2yuv` or DNG path |
| 4 | OIS real effect (logical cam 0 only) | Long-exposure handheld vs tripod pair |
| 5 | AWB / color matrix per lens | Gray-card shot per lens, compare channel gains (Natural/Vivid calibration input) |
| 6 | Distortion + CA profile per lens | Grid/chart shot per lens; `android.lens.radialDistortion` [6] / `android.lens.distortion` [5] tags present in dump but unvalidated |
| 7 | Huawei JPEG pipeline strength (NR/edge despite modes list) | Same scene at modes OFF vs HQ, diff against RAW reference |
| 8 | Cam 4 true role (tele vs second main) | FOV chart shot cam 4 vs cam 0: if FOV ≈ main → misreported focal confirmed |
| 9 | UW pitch truth | Compare FOV + resolved line pairs against declared 6.6×5.4 mm |
| 10 | Vendor key writability | One probe: set `imagePostProcessMode` via hidden API, observe preview diff (expect rejection without Huawei SDK) |
