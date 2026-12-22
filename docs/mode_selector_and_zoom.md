# Camera Mode Selector & Zoom Controls — Implementation Specification

> Source of truth for the bottom mode row and the zoom preset row added to `DefaultCameraScreen`.
> Date: 27/11/2026.

Tag legend: `[MUST]` mandatory · `[SHOULD]` recommended · `[OPTIONAL]` optional ·
`[VERIFIED]` confirmed in source/docs · `[UNVERIFIED]` must be validated on hardware ·
`[PENDING]` decision required.

## 1. Overview

### 1.1 Description

The camera screen gets the two controls the platform camera app shows above the shutter: a
horizontal mode row (Photo / Video / Dual) and a zoom preset row (`0.5x … 5x`). Presets below `1x` are
real lens switches; everything above `1x` is a digital ratio on the lens already bound.

The mode row and the zoom row come from `ui/components/CameraChrome.kt` (`CameraBottomBar`), which is
shared with the dual screen, so the row looks and behaves identically in every mode.

### 1.2 Objectives

- `[MUST]` Offer only zoom factors the device can actually deliver.
- `[MUST]` Never bind a lens that cannot take a photo (depth / mono auxiliary sensors).
- `[MUST]` Fall back to the previous lens when a lens-switch bind fails.
- `[SHOULD]` Keep the selected mode and preset visually obvious (white vs gray).
- `[SHOULD]` Provide fine zoom without adding another always-visible control.

### 1.3 Scope

| In scope | Out of scope |
|---|---|
| Mode row for the three outputs the library supports (Photo, Video, Dual) | Portrait / Night / Pro modes (no CameraX equivalent here) |
| Lens-based zoom presets + digital stops | Optical-quality tuning, HDR per lens |
| Fine zoom slider via long-press | Per-lens exposure / focus settings UI |
| Lens switch during still preview | Lens switch during an active recording (stays digital) |

## 2. Requirements & User Flow

| ID | Requirement | Tag |
|---|---|---|
| FR-001 | The mode row is a simple centred `Row` with all three modes visible; it does not auto-scroll or move when the selection changes. It falls back to horizontal scroll only at extreme system font scale (> 1.3). | `[MUST]` |
| FR-002 | Selected mode is white, inactive modes gray. | `[MUST]` |
| FR-003 | Tapping a mode switches output type through `CameraManager.setOutputType`. | `[MUST]` |
| FR-003a | `DUAL` is the third mode: it keeps the user on the same screen, and `MCamera` hands the session to `DualPhotoManager`. | `[MUST]` |
| FR-004 | The zoom row lists `1x`, `2x`, `3x`, `5x` plus a `0.5x`-style preset only when a wider lens exists. | `[MUST]` |
| FR-005 | Presets are capped at 5x (`CameraClamps.MAX_ZOOM`) and by the device `maxZoomRatio`. | `[MUST]` |
| FR-006 | Tapping a preset applies that absolute factor, rebinding the lens when the factor belongs to another lens. | `[MUST]` |
| FR-007 | Long-pressing a preset opens a slider spanning the preset range; dragging moves zoom continuously. | `[MUST]` |
| FR-008 | Pinch-to-zoom and presets share one state (`attributes.zoomFactor`). | `[MUST]` |
| FR-009 | A failed lens bind restores the previous lens and factor. | `[MUST]` |
| FR-010 | Zoom stays digital (no rebind) while recording. | `[MUST]` |
| FR-011 | Switching camera position resets zoom to `1x` and rebuilds presets for that position. | `[MUST]` |
| FR-012 | Rows are hidden while the session is not running; the mode row is hidden while recording. | `[MUST]` |
| FR-013 | The zoom row is hidden in `DUAL` (the single-camera session is unbound in that mode). | `[MUST]` |

## 3. Technical Design

| Component | Responsibility |
|---|---|
| `core/ZoomPresets.kt` | Pure preset building, labels, nearest preset (unit tested) |
| `core/CameraManagerAttributes` | `zoomFactor`, `zoomPresets`, `zoomLensId` |
| `manager/CameraSelectors` | `forPosition(position, lensId)` pins a selector to one `cameraId`; `Lens` model |
| `manager/CameraManager` | Lens enumeration, `setZoomFactor`, preset refresh |
| `ui/components/CameraControls.kt` | `MijickModeSelector`, `MijickZoomControl` |
| `ui/components/CameraChrome.kt` | `CameraTopBar` / `CameraBottomBar` + `CameraChromeModel`, shared by the single and dual screens |
| `ui/screens/DefaultCameraScreen` | Projects the manager into `CameraChromeModel` |
| `dual/ui/DualPhotoScreen` | Projects the dual state into the same `CameraChromeModel` |

Lens enumeration runs once per session from `ProcessCameraProvider.availableCameraInfos`:
`Camera2CameraInfo.cameraId` + `LENS_INFO_AVAILABLE_FOCAL_LENGTHS`, grouped by
`LENS_FACING_*`. `relativeFactor = focal / focal(default lens)`, so an ultra-wide reports ~`0.48`
and is displayed as `0.5x`. A lens is kept only when its JPEG stream sizes include at least
1920×1080 pixels (`supportsPhotoCapture`).

## 4. Implementation Details

- Applying a factor: choose the widest lens whose `relativeFactor <= factor * 1.02`, rebind if it
  differs from the bound lens, then set `zoom = factor / lensFactor` on `CameraControl`.
- Presets: `ZoomPresets.build(lensFactors, 5f)` → rounded lens factors + digital stops `2,3,5`
  that exceed the widest lens and stay within the cap.
- Fine zoom: slider range is `min(presets)..max(presets)`; `onValueChange` calls `setZoomFactor`.
- Highlight: preset nearest to the live factor is highlighted, so pinch keeps the row coherent.
- Mode row: three fixed-width 64dp items in a centred `Row`; no `LazyRow` and no auto-scroll, so
  switching Photo / Video / Dual never slides the bar. Only above font scale 1.3 does the row
  become horizontally scrollable. Each item is 44dp tall (the label stays centred, so the visual
  row is unchanged) to clear the 44dp minimum touch target.
- Zoom capsule: every preset node is a fixed 44dp touch target with the 34dp (active) / 30dp
  (inactive) circle centred inside and no spacing between nodes, so the capsule width never
  changes with the selection. The capsule is `backgroundPrimary65` (65% black), not 50%: at 50%
  the label washes out over a bright viewfinder. The mode row and the zoom slot keep their heights
  while hidden (recording / Dual), so the stack never jumps.

## 5. Constraints & Considerations

- `DEFAULT_BACK_CAMERA` always resolves to the main lens; a `cameraId` filter is required to reach
  the ultra-wide. A filter that matches nothing makes `bindToLifecycle` throw, which is why the
  rebind is wrapped in the error/rollback path.
- Rebinding changes capture stream sizes; photo output still follows the 4:3 selectors from
  `docs/` (see the 4:3 FOV work), so a smaller sensor may fall back to a lower 4:3 size.
- No dynamic zoom waterfall (smooth hand-off between lenses); each preset is one lens at one ratio.

## 6. Testing & Acceptance Criteria

| Case | Expected |
|---|---|
| Single back lens | Presets are exactly `1x, 2x, 3x, 5x` |
| Ultra-wide + main | `0.5x, 1x, 2x, 3x, 5x`; tapping `0.5x` binds the wide lens |
| Device max zoom 2x | `1x, 2x` only |
| Empty lens list | `1x, 2x, 3x, 5x` (never an invented ultra-wide) |
| Bind failure | Previous lens and factor restored, error unchanged |
| Recording | Preset tap changes ratio only |

Definition of Done: unit tests for preset maths pass, `:app:assembleDebug` succeeds, and the rows
render correctly on a real device with the expected presets.

## 7. References & Pending Decisions

- `[VERIFIED]` `CameraSelector.Builder.addCameraFilter` + `Camera2CameraInfo.cameraId` reach a
  specific physical lens; `UseCase` sizes are per-lens.
- `[VERIFIED]` Zoom clamp of 5x mirrors the iOS `CaptureDevice` behaviour already unit tested.
- `[UNVERIFIED]` Target device (HMA-L29) lens set: main 4.75 mm plus a 2.26 mm ultra-wide; whether
  the ultra-wide advertises ≥1080p JPEG (and therefore appears as `0.5x`) has not been re-checked
  with this build on hardware.
- `[PENDING]` Whether to add more real modes (e.g. a `VIDEO`-only "slow motion" entry) once the
  library supports them.
- `[UNVERIFIED]` The mode row's three-item cycle (Photo → Video → Dual → Photo) is unit tested, but
  the row has not been exercised on a device since Dual was added.
