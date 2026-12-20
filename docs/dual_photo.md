# Dual Photo — Feature Implementation Specification

> Single source of truth for the Dual Photo feature (front + back camera captured together).
> Audience: AI/Engineer implementing the entire feature from this spec.
> Created: 26/11/2026. Last revised: 28/11/2026.

> **Implementation status (28/11/2026).** Dual Photo shipped as the camera's third output mode, not
> as a standalone screen. §1–§3, §8 and §12 reflect that. Sections §4–§7 and §9–§11 still describe
> the original, larger design and are kept for reference: the review screen, the Split layout,
> original-image saving, the delta/partial flow and the MediaStore writer were **not** built. Where
> they disagree with §3, §3 wins.
>
> **Sequential-only (02/12/2026, code aligned 21/12/2026).** The concurrent tier was removed:
> `DualCapability` has only `SequentialOnly` / `Unsupported`, one engine
> (`SequentialCaptureEngine`), and `bindMain` rebinds the single live camera. `DualTier`,
> `deltaMs`/`deltaTrusted`/`deltaApproximate`/`shouldWarnDelta` and the `tier` field are deleted
> from code and tests. `DualCapabilityDetector` is a pure check over `cameraIdList` (front + back
> present) with no `SharedPreferences` cache. The dual executor is single-threaded. FR-008's
> concurrent branch and §5.1–§5.2 are obsolete; the flow diagrams in §3 still read correctly
> because sequential was always the fallback path. Mirror defaults off
> (`mirrorSelfie = false`); previews mirror only when the slot holds the front camera **and** the
> toggle is on, so preview and composed image match (WYSIWYG). The mirror toggle is dual's own and
> is not carried over from Photo/Video mode.
>
> **Manual-first + PiP interactions (03/12/2026).** Capture mode defaults to MANUAL and the PiP
> defaults to the top-right corner. While the second capture waits, the PiP shows the frozen first
> frame instead of the placeholder text; tapping the PiP exchanges the held frame and the live
> preview (no rebind — the bound camera is re-pointed at the other surface), and the saved image
> matches the panels during the wait: not swapped → second frame in the main slot, swapped → first
> frame in the main slot. The mode selector no longer auto-scrolls to centre the selected mode, so
> the bottom bar never moves when switching Photo/Video/Dual; the selected mode is distinguished by
> colour only (a bold weight shifted the label vertically on some devices).

## Tags used throughout this document

| Tag | Meaning |
|---|---|
| `[MUST]` | Mandatory to implement |
| `[SHOULD]` | Recommended to implement |
| `[OPTIONAL]` | Not required |
| `[VERIFIED]` | Confirmed (Apple/Google docs source) |
| `[UNVERIFIED]` | Not yet verified — must be tested on real devices |
| `[DECISION PENDING]` | No product decision yet |

`[MUST]` = product requirement. `[VERIFIED]` = verification status. The two tags are independent and may appear on the same requirement.

---

## 1. Feature Overview

### 1.1 Description

Dual Photo is the camera's third output mode (Photo · Video · Dual). It captures with the front and back cameras in a single experience: one Shutter sequence produces 1 combined image.

### 1.2 Objectives

- [MUST] One Shutter sequence → 1 combined image (front + back composed).
- [MUST] Save only the combined image; the two originals are transient.
- [MUST] Consistent UX across all devices — the capture mechanism changes with hardware, the UI flow does not.
- [SHOULD] Minimize the time delta between the two cameras; show the delta when it exceeds the threshold.

### 1.3 Platform & Dependencies

| Item | Value |
|---|---|
| Platform | Android |
| Language | Kotlin |
| Camera framework | CameraX 1.3+ (primary), Camera2 (only for querying capability) |
| UI | Jetpack Compose or Android Views `[DECISION PENDING]` |
| Min SDK | API 30 (Android 11) `[SHOULD]` — see §5.1 |
| Permissions | `CAMERA`, `READ_MEDIA_IMAGES` (API 33+) or `READ_EXTERNAL_STORAGE` (API ≤32) |
| Storage | MediaStore |
| Image composition | Bitmap / Canvas |

### 1.4 Terminology

| Term | Definition |
|---|---|
| Concurrent capture | Both cameras open and capturing at the same time |
| Sequential capture | Captured one after another within a single Shutter tap |
| Main camera | Camera occupying the main preview area (default: back) |
| Secondary camera | Camera occupying the PiP/secondary panel (default: front) |
| Original | One of the two separate images |
| Combined | Image composed from the 2 originals |
| Delta | `abs(T_front − T_back)` by timestamp |
| HAL | Camera Hardware Abstraction Layer — decides concurrent support |

---

## 2. Requirements & Scope

### 2.1 Functional Requirements

| ID | Requirement | Tag |
|---|---|---|
| FR-001 | Show Main + Secondary previews at the same time | `[MUST]` |
| FR-002 | One Shutter tap → capture both cameras | `[MUST]` |
| FR-003 |~~Save 2 separate original images~~ — superseded by FR-004 (decision 28/11/2026) | `[MUST]` |
| FR-004 | Create and save exactly 1 combined image | `[MUST]` |
| FR-005 | Support PiP layout | `[MUST]` |
| FR-006 |~~Support Split Screen layout~~ — removed; PiP is the only arrangement | — |
| FR-007 | Check device capability before entering Dual mode | `[MUST]` |
| FR-008 | ~~Fallback: sequential capture when concurrent is unavailable~~ — concurrent tier removed 02/12/2026; sequential is the only path | `[MUST]` |
| FR-009 | Show an "unsupported" screen when both tiers fail | `[MUST]` |
| FR-010 |~~Review screen with Originals / Combined / Edit tabs~~ — removed; no review step, the combined image is handed straight to `MCameraConfig.onImageCaptured` | — |
| FR-011 | Deliver the combined image to the host app (it decides how to save / share) | `[MUST]` |
| FR-012 | Record the timestamp delta, warn when it exceeds the threshold | `[SHOULD]` |
| FR-013 | Draggable / resizable PiP | `[OPTIONAL]` — P1 |
| FR-014 | Swap Main/Secondary by tap (both tiers) | `[MUST]` |
| FR-015 | Independent exposure / flash / zoom | `[OPTIONAL]` — P1 |
| FR-016 | AUTO / MANUAL capture-mode switch in the top bar (Dual only) | `[MUST]` |
| FR-017 | Dual is reached from the mode row, not from a separate screen or entry point | `[MUST]` |

### 2.2 Non-functional Requirements

| ID | Requirement | Tag |
|---|---|---|
| NFR-001 | Shutter response < 100ms (UI stays responsive) | `[MUST]` |
| NFR-002 | Never crash because of a capture error — always try/catch + fallback | `[MUST]` |
| NFR-003 | Memory: no OOM when capturing 2 full-res images 20 times in a row | `[MUST]` |
| NFR-004 | Sequential delta target < 300ms `[UNVERIFIED]` | `[SHOULD]` |
| NFR-005 | Same UX flow in both tiers — the user cannot tell which tier is active | `[MUST]` |

### 2.3 In Scope (MVP / P0)

- ~~Concurrent preview (tier 1)~~ — removed 02/12/2026
- Sequential capture (single tier)
- Unsupported screen (tier fail)
- PiP + Split layout
- 1-Shutter dual capture
- 1 combined image, delivered through `onImageCaptured`
- Capability detection + analytics logging
- Dual as the third mode of the main camera screen

### 2.4 Out of Scope

- Dual **video** recording
- Live Photo, HDR, film filters `[P2]`
- Front + back simultaneously on **iOS** (separate spec — see Appendix A)
- Guaranteed concurrent capture on **100%** of Android devices
- Tier 3 (burst + flip) and Tier 4 (manual capture + app merge) — **REMOVED**, see §5.5

### 2.5 Priority

| Phase | Content |
|---|---|
| P0 | FR-001 → FR-011 |
| P1 | FR-013 → FR-015, delta warning |
| P2 | Live Photo, filters, HDR, smart sync |

---

## 3. User Flow & UI/UX

### 3.1 Entry Point

The mode row above the shutter: **Photo · Video · Dual**. Selecting Dual keeps the user on the same
camera screen — there is no separate activity, screen or demo entry point.

Entering Dual releases the single-camera CameraX session (`CameraManager.cancel()`) before the dual
session binds, because one provider can only run one set of use cases. Leaving Dual releases the
dual session and re-binds the single camera. `MCamera` owns this hand-off.

### 3.2 Permission Flow

```
Start Camera
  → check CAMERA permission
    → not determined → system dialog
    → denied → screen guiding to Settings
    → granted → capability check → camera screen
  → check Photos permission AT SAVE TIME, not at app launch
```

[VERIFIED] Apple/Android both recommend requesting permission at the moment it is needed. Declare `NSCameraUsageDescription`/`CAMERA` in the manifest.

### 3.3 Main Camera Screen

The chrome is the camera chrome, not a dual-specific one: `CameraTopBar` / `CameraBottomBar` are
shared with `DefaultCameraScreen` through `ui/components/CameraChrome.kt`.

| Position | Component |
|---|---|
| Top bar, leading | AUTO / MANUAL capture-mode pill (Dual only) |
| Top bar, trailing | Light (hidden in Dual), Grid, Mirror, Flash |
| Main area | Main camera preview (back by default) |
| Floating area | Front camera PiP, draggable, snaps to a corner |
| Bottom | Mode row (Photo · Video · Dual), Shutter, camera switch |

Hidden in Dual: zoom presets and the torch/light controls (documented limitations, §12.3). The
gallery button stays available and overlays the Dual screen.

Interactions:
- Tap Shutter → dual capture (§3.5)
- Drag PiP → the panel snaps to the nearest corner; the corner is reused by the composed image
- Tap the camera-switch button → swap Main/PiP (both tiers; sequential rebinds its one live camera)
- Tap AUTO / MANUAL → one tap for both frames, or one tap per frame
- Tap Photo / Video → leave Dual mode

### 3.4 Layout

PiP is the only arrangement. There is no layout chooser, so the viewfinder and the composed image can
never disagree about the framing: both call `DualGeometry.pipRect` with their own frame size, and the
PiP width / margin are fractions of that frame.

Swap (FR-014) exchanges which camera fills the main panel and which one fills the PiP.

### 3.5 Capture & Review Flow

AUTO — one tap captures both cameras:

```
Shutter
  → state: CAPTURING (preview stays visible under a scrim)
  → decode + compose
  → both OK   → `onImageCaptured(combined)` → state: READY
  → any fail  → state: READY + inline "Couldn’t capture. Try again."
```

MANUAL — one tap per frame, the app alternates the capture target:

```
Tap 1 → CAPTURING(1/2) → first frame held → main panel moves to the other lens
        → READY (awaiting second, gallery + swap hidden, hint shown)
Tap 2 → CAPTURING(2/2) → capture the other lens → main panel returns to the step-0 lens
        → compose with the held frame → onImageCaptured(combined) → READY
```

The composed image puts the step-0 frame in the main area and the second frame in the PiP, so the
output matches the panel order at rest. Only the slot holding the front camera is mirrored, and only
when `mirrorSelfie` is on (default off). Sequential rebinds the main panel between the two taps; its
PiP stays a placeholder throughout, because only one camera is ever live.

There is no review screen and no partial save: either a complete combined image is delivered or the
session returns to READY with a failure message. Switching AUTO/MANUAL drops a held frame.

### 3.6 UI States

`Preparing` · `Ready` · `Capturing(step, total)` · `Unsupported` · `PermissionDenied`

`Ready` carries everything the chrome renders: PiP corner, which panel is front, capture mode,
`awaitingSecond`, `captureFailed`, grid / flash / mirror state. There is no tier field.

---

## 4. Technical Architecture

### 4.1 Technology Stack

See §1.3.

### 4.2 Architecture Overview

```
Camera UI Layer
  Preview · Layout · Shutter · Controls
        |
Capability Manager
  FEATURE_CAMERA_CONCURRENT · getConcurrentCameraIds · bind probe
        |
Dual Capture Engine
  Tier 1: CameraX ConcurrentCamera
  Tier 2: Sequential capture
  Tier 3: Unsupported screen  (REDUNDANT — display only)
        |
Capture Controller
  Shutter state · timeout · partial failure · timestamp
        |
Image Processor
  Orientation · Mirror · Crop · Scale · Composite
        |
Media Manager
  MediaStore · 2 originals + 1 combined · Share sheet
```

### 4.3 Components & Responsibilities

| Component | Responsibility |
|---|---|
| `CapabilityManager` | Detect tier 1 / tier 2 / unsupported. Probe once, cache by `Build.MODEL` |
| `DualCaptureEngine` | Manage both cameras for the selected tier |
| `CaptureController` | Shutter state machine, timeout, partial result, delta |
| `ImageProcessor` | PiP/Split composition, orientation, mirror, crop |
| `MediaStoreSaver` | Save 2 originals + 1 combined, return URIs |
| `DualCameraViewModel` | UI state, flow, errors |

### 4.4 Data Flow

```
User presses shutter
  → Capture Controller
  → Execute strategy for the tier
  → Receive front + back Bitmap (+ timestamp)
  → Validate (both? timeout? partial?)
  → Image Processor (if combined is needed)
  → Review UI
  → MediaStore
```

### 4.5 Interface Contracts

```kotlin
sealed interface DualCapability {
    data class Concurrent(val configs: List<SingleCameraConfig>) : DualCapability
    data class Sequential(val frontId: String, val backId: String) : DualCapability
    data object Unsupported : DualCapability
}

data class CaptureResult(
    val front: ImageResult?,   // null if failed
    val back: ImageResult?,
    val deltaMs: Long?,
    val tier: Tier
)

sealed interface CaptureState {
    data object Idle : CaptureState
    data object Capturing : CaptureState
    data object Processing : CaptureState
    data class Done(val result: CaptureResult) : CaptureState
    data class Partial(val result: CaptureResult) : CaptureState
    data class Failed(val reason: ErrorReason) : CaptureState
}
```

---

## 5. Camera Capability & Strategy

### 5.1 Camera Capability Detection

> **Current code (21/12/2026):** the concurrent design below is obsolete. `DualCapabilityDetector`
> is a pure check over the camera id list: a front and a back camera must both exist. It reads no
> `SharedPreferences`, caches nothing, and never probes a concurrent binding. The snippet below is
> kept only as historical reference.

```kotlin
fun detect(context: Context, provider: ProcessCameraProvider): DualCapability {
    // Gate 1: feature flag
    if (!context.packageManager
            .hasSystemFeature(PackageManager.FEATURE_CAMERA_CONCURRENT))
        return trySequential(context)

    // Gate 2: real Camera2 combination query
    val cm = context.getSystemService(CameraManager::class.java)
    val hasPair = cm.getConcurrentCameraIds().any { ids ->
        ids.any { cm.getCameraInfo(it).lensFacing == LENS_FACING_FRONT } &&
        ids.any { cm.getCameraInfo(it).lensFacing == LENS_FACING_BACK }
    }
    if (!hasPair) return trySequential(context)

    // Gate 3: bind probe — the flag can be set while the HAL still rejects it
    return try {
        buildConcurrentConfig(provider)   // throw → Sequential
    } catch (e: Exception) {
        logCapabilityFailure(e)            // send analytics
        trySequential(context)
    }
}
```

**Rules:**
- `[MUST]` FEATURE_CAMERA_CONCURRENT is only the first step, **not sufficient**. A bind probe is required.
- `[MUST]` Cache the result by `Build.MODEL + Build.DEVICE` — probe once.
- `[MUST]` Log the detection result to analytics. Real model data decides expansion.
- `[UNVERIFIED]` List of concurrent-capable models — no benchmark yet.

### 5.2 Concurrent Camera (Tier 1)

[VERIFIED] CameraX `ConcurrentCamera` allows binding 2 cameras when the device supports it.

Configuration per camera: **1 `Preview` + 1 `ImageCapture`**, grouped in a single `UseCaseGroup`.

```kotlin
val frontGroup = UseCaseGroup.Builder()
    .addUseCase(frontPreview).addUseCase(frontCapture).build()
val backGroup  = UseCaseGroup.Builder()
    .addUseCase(backPreview).addUseCase(backCapture).build()

val concurrent = cameraProvider.bindToLifecycle(
    listOf(
        SingleCameraConfig(backSelector,  backGroup,  lifecycleOwner),
        SingleCameraConfig(frontSelector, frontGroup, lifecycleOwner)
    )
)
```

Preview: 2 separate `PreviewView`s. `[MUST]` Do not assume one `PreviewView` can display 2 cameras.

**Known limits [VERIFIED]:**
- At most 2 cameras in concurrent mode
- At most 2 UseCases per camera
- Concurrent preview may be capped at 720p/1440p — **preview cap ≠ ImageCapture quality**, measure separately

### 5.3 CameraX Implementation Strategy

- `[MUST]` CameraX is the primary implementation.
- `[MUST]` Bind to the `LifecycleOwner` — do not manage lifecycle manually.
- `[MUST]` Wrap every binding in try/catch; on failure downgrade to tier 2.
- `[SHOULD]` Use `ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY` for both cameras.

### 5.4 Camera2 Considerations

- `[MUST]` Use Camera2 **ONLY** to **query** capability (`getConcurrentCameraIds()`).
- `[MUST]` Do **NOT** build a separate Camera2 capture engine as an intermediate tier.
- Reason: if CameraX concurrent fails because the HAL does not support the camera pair, Camera2 fails too. Retrying is wasted effort. Only fall back to Camera2 when a CameraX bug is suspected, not for missing hardware support. `[DECISION PENDING: is a Camera2 capture debug switch needed]`

### 5.5 Fallback Strategy — 2 TIERS + UNSUPPORTED

**Final strategy: only 2 capture tiers; after that, the unsupported screen. Tier 3 (burst+flip) and Tier 4 (manual capture) have been removed.**

```
detect()
  ├─ Concurrent OK          → TIER 1: concurrent capture
  ├─ Sequential OK          → TIER 2: sequential one-shutter capture
  └─ both fail              → UNSUPPORTED SCREEN
```

#### TIER 1 — Concurrent (best)

Both cameras open in parallel; 1 Shutter → 2 capture requests at the same time. Smallest delta.

#### TIER 2 — Sequential fallback (default when tier 1 fails)

Single condition: front and back cameras must be able to capture **individually**. Almost 100% of devices satisfy this.

```
User presses shutter
  → capture Main (back)     [CAPTURE_MODE_MINIMIZE_LATENCY]
  → onCaptureSuccess → close ImageProxy
  → capture Secondary (front)
  → onCaptureSuccess → close ImageProxy
  → validate both → Processor → Review
```

**Reducing delta:**
- For now: keep cameras warm — do not release between the two consecutive captures
- Capture the camera that was **not** just used first if it is already open
- `[SHOULD]` Pre-warm the second camera while the user **holds** the shutter, capture on release
- `[SHOULD]` Show a "Capturing 2/2" progress for ~300ms to mask the gap

**Result is measured by `CaptureResult.deltaMs`.** Exceeding the threshold → see §6.3.

#### UNSUPPORTED

When `detect()` returns `Unsupported` (either camera missing, or sequential bind also fails):

- `[MUST]` Do not open the camera screen.
- `[MUST]` Show a clear screen; never fail silently.
- `[MUST]` Provide a way out: Settings CTA (if permission-related) or back to Home.

Suggested copy:

> **Dual Photo is not available on this device**
>
> Your device does not allow capturing with the front and back cameras at the same time.
>
> You can still use the regular camera in the app.
>
> `[Try again]` `[Back]`

- `[SHOULD]` Record `Build.MODEL` + failure reason in analytics.
- `[MUST]` Do not crash, do not block the main app flow.

### 5.6 Capability Failure Handling

| Situation | Behavior |
|---|---|
| Flag = false | → Sequential probe |
| Flag = true, bind throws | → log + Sequential probe |
| Sequential bind throws | → Unsupported screen |
| Only 1 physical camera | → Unsupported screen |
| Capability changes mid-session (phone call, another app takes the camera) | → pause, re-probe on resume, if it fails → Unsupported |

---

## 6. Capture Specification

### 6.1 Capture Flow

```
Shutter tap
  → if state != Idle: SKIP (no queueing, no overlap)   [MUST]
  → state = Capturing
  → execute strategy(tier)
  → state = Processing
  → validate results
  → Done / Partial / Failed
```

### 6.2 Capture Sequence

**Tier 1:** issue both `takePicture()` calls at nearly the same time, gather results asynchronously.
**Tier 2:** sequential Main → Secondary, closing each `ImageProxy` as soon as it is converted.

### 6.3 Timestamp & Synchronization

- `[MUST]` Read `ImageProxy.imageInfo.timestamp` from both images.
- `[MUST]` Compute `deltaMs = abs(T_front − T_back)`.
- `[SHOULD]` Write the delta into metadata + analytics.
- `[DECISION PENDING]` Default warning threshold: **300ms** (not benchmarked).

UX when the threshold is exceeded (tier 2):

```
Δ 450ms
The two photos are 0.45s apart — the moment may differ.
[Retake]  [Keep]
```

> 300ms is a suggested UX threshold, **not** an Android standard. Must be tested in practice before locking it in.

[UNVERIFIED] There is no official sync threshold from Google/Apple.

### 6.4 Timeout & Retry

- `[MUST]` Timeout per camera: **3000ms** `[DECISION PENDING]`.
- On timeout → treat that camera as failed, handle as partial.
- `[MUST]` No automatic retry — let the user choose Retake.

### 6.5 Partial Capture Failure

```
1 image OK, 1 image failed
  → state = Partial
  → Review shows the remaining image + banner
  → Options: [Save remaining image] [Retake]
```

- `[MUST]` Do not report a total failure when one image was preserved.
- `[MUST]` Never show a success screen with only 1 image and no banner.

### 6.6 Shutter State Management

| State | Shutter |
|---|---|
| Idle | enabled |
| Capturing / Processing | **disabled** |
| Done / Partial | → Review |
| Failed | enabled + toast |

- `[MUST]` Debounce double-taps.
- `[MUST]` Rapid taps must not create overlapping capture sessions.

---

## 7. Image Processing & Composition

### 7.1 Input Image Specification

| Attribute | Handling |
|---|---|
| Resolution | Keep maximum, do not downscale without reason |
| Aspect ratio | Main is the background, Secondary is cropped to the frame ratio |
| Orientation | Normalize EXIF to 0° before composing `[MUST]` |
| Mirror | Selfies may be flipped — normalize before composing `[MUST]` |
| Color space | Same color on both images |

### 7.2 PiP Composition

```
canvas.drawBitmap(main, 0, 0)          // full-frame background
canvas.clipRoundRect(inset)            // rounded frame
canvas.drawBitmap(secondary, null, rect, paint)   // overlay
```

Default: inset ~28% of the width, top-right corner, radius 24dp `[SHOULD]` — tune by eye.

### 7.3 Split Screen Composition

- 50:50 default. 70:30 is an option.
- Each half: center-crop to the half ratio, scale to fill, draw in order.

### 7.4 Crop & Scaling

- `[MUST]` Preserve the original ratio; never stretch.
- `[MUST]` Center-crop to the target frame.
- The combined image is a **new** image — never replace an original with the combined one.

### 7.5 Orientation & Rotation

- `[MUST]` Normalize both images to the same orientation before composing.
- `[MUST]` Handle rotation when the device orientation changes between capture and review.

### 7.6 Output Image Specification

| Output | Format | Notes |
|---|---|---|
| 2 Originals | JPEG `[DECISION PENDING: HEIF]` | Maximum quality |
| Combined | JPEG | Quality 90–95 `[SHOULD]` |
| Resolution | Match input, no upscale | `[UNVERIFIED]` actual per-tier resolution |

---

## 8. Data & Storage

### 8.1 Original Images

Not persisted. Both frames are decoded downsampled (`COMPOSE_MAX_LONG_EDGE = 2048`), composed, and
recycled. The temporary JPEGs in `cacheDir/dual_capture` are deleted as soon as they are decoded.

### 8.2 Combined Image

`[MUST]` One image per shutter sequence, handed to `MCameraConfig.onImageCaptured` — the same path as
a single photo. Ownership transfers to the receiver; the library never recycles it.

### 8.3 File Format & Naming

Decided by the host app. The demo saves `capture_<timestamp>.jpg` (JPEG, quality 95) into the stock
gallery (`DCIM/Camera` through MediaStore) and then refreshes the in-camera gallery, exactly as for a
single photo.

### 8.4 Metadata

`[SHOULD]` Write: `dual_capture_id`, `layout`, `device_model`. (`tier` and `delta_ms` are removed
with the tier/delta code; no such metadata is written today.)

### 8.5 Storage & Gallery Integration

- `[MUST]` MediaStore — do not write directly to `/storage/emulated/0/...`
- `[MUST]` Run the write on a background executor.
- `[MUST]` Check permission per API level.
- `[SHOULD]` On save failure → keep the image in app cache, allow retry.

---

## 9. Error Handling & Edge Cases

| # | Case | Expected behavior |
|---|---|---|
| 1 | Camera permission denied | Settings guidance screen. No camera screen |
| 2 | Photos permission denied / limited | Preview still runs, save per granted permission, show CTA when needed |
| 3 | Front camera unavailable | Banner "front camera error" + allow saving the remaining image |
| 4 | Back camera unavailable | Banner "back camera error" + allow saving the remaining image |
| 5 | Concurrent bind failed | Log → downgrade to tier 2, **no error shown to the user** |
| 6 | Both tiers fail | Unsupported screen (§5.5) |
| 7 | Capture timeout | Partial flow (§6.5) |
| 8 | 1 image fails | Partial flow, always keep the OK image |
| 9 | Rapid shutter taps | Shutter disabled, extra taps dropped |
| 10 | App → background | `unbindAll`, keep the temporary result if processing |
| 11 | Incoming call / camera taken | `onStop` → pause session → re-probe on resume |
| 12 | Overheating (thermal) | Reduce preview resolution → if it still fails → stop dual, show banner |
| 13 | Low memory | Decode downsampled, recycle old bitmaps, memory-efficient `Bitmap.Config` |
| 14 | Storage full | Check before saving, show a message, keep cache |
| 15 | User exits while processing | Keep the temporary result for 60s `[OPTIONAL]`, otherwise drop it |

- `[MUST]` Catch every camera error; never crash the app.
- `[MUST]` Recovery always has an exit: Retake / Save partial / Back.

---

## 10. Acceptance Criteria & Testing

### 10.1 Functional Test Cases

| ID | Scenario | Steps | Expected | Pass |
|---|---|---|---|---|
| TC-001 | Dual preview tier 1 | Open the app on a supported device → see 2 previews | 2 live previews, 60fps | 100% |
| TC-002 | 1 shutter → 1 combined image | Tap Shutter | One combined image delivered to `onImageCaptured`, no originals kept | 100% |
| TC-003 | Fallback tier 2 | Open the app on a device WITHOUT concurrent support | 2 previews, sequential capture, same UX | 100% |
| TC-004 | Unsupported | Open the app on a device with only 1 camera / sequential failure | Unsupported screen with the exact copy | 100% |
| TC-005 | One frame fails | Block 1 camera (call/another camera app) | Nothing delivered, back to READY with "Couldn’t capture. Try again." | 100% |
| TC-006 | Rapid shutter | Tap 10 times in a row | 1 capture session, no crash | 100% |
| TC-007 | 20 consecutive captures | Loop capture 20× | 0 crash, 0 OOM | 100% |
| TC-008 | PiP drag + swap | Drag the PiP, then swap, then capture | Combined image uses the dragged corner and the swapped panel order | 100% |
| TC-011 | AUTO / MANUAL | Toggle the pill, capture in both | AUTO: 1 tap per shot. MANUAL: 2 taps, alternating camera | 100% |
| TC-009 | Delta recording | Read tier 2 timestamps | Delta recorded + logged | 100% |
| TC-010 | Permission deny | Deny CAMERA | Settings guidance, no crash | 100% |

### 10.2 Camera Compatibility Tests

| Check | Pass condition |
|---|---|
| `FEATURE_CAMERA_CONCURRENT` = true but bind fails | No crash, fallback tier 2 |
| Only front or only back present | Unsupported screen |
| Camera taken by another app | Message + retry |

### 10.3 Image Quality Tests

- Output resolution ≥ 90% of the camera native resolution `[UNVERIFIED]`
- Combined image not distorted, no color shift, correct EXIF orientation
- Selfie mirror consistent

### 10.4 Performance Tests

| Metric | Target |
|---|---|
| Shutter response | < 100ms |
| Tier 1 total capture | < 1000ms `[UNVERIFIED]` |
| Tier 2 delta | < 300ms `[UNVERIFIED]` |
| Peak RAM during dual capture | < 400MB `[DECISION PENDING]` |

### 10.5 Lifecycle & Error Tests

Background · foreground · rotation · incoming call · storage full · low memory.

### 10.6 Device Test Matrix

**Minimum 8 devices, 7 OEMs:**

| Group | Representative | Goal |
|---|---|---|
| Samsung flagship | Galaxy S | High performance |
| Samsung mid | Galaxy A | Hardware limits |
| Google | Pixel | Reference |
| Xiaomi / Redmi | — | Different OEM |
| OPPO | Reno / Find | Camera HAL |
| Vivo | V / X | Camera pipeline |
| OnePlus | Number | Concurrent performance |
| Unusual chip / entry | — | Fallback tier 2 + unsupported |

Measure per device: bind OK? 2 `ImageCapture` in parallel? Actual resolution? Delta? 20× consecutive capture? Background/foreground?

**[MUST] Do not test 1 model and generalize to the whole brand. Do not use Android version as the only criterion.**

---

## 11. Implementation Plan

### 11.1 Development Phases

| # | Phase | Deliverable |
|---|---|---|
| 1 | Capability detection | `CapabilityManager`, detect + cache + log |
| 2 | Concurrent PoC | Tier 1: 2 previews + 2 captures on a supported device |
| 3 | Sequential fallback | Tier 2: 1 shutter, sequential |
| 4 | Unsupported screen | Screen + copy + analytics |
| 5 | Capture controller | State machine, timeout, partial |
| 6 | Image composition | PiP + Split, orientation, mirror |
| 7 | UI integration | 3-tab review, shutter states |
| 8 | Storage | MediaStore, 2 originals + 1 combined |
| 9 | Error handling | Table in §9 |
| 10 | Test matrix + perf | §10, benchmark delta/thermal/RAM |

### 11.2 Dependencies

Phase 2 → 3 → 5 (capability first, sequentially). Phase 6 in parallel with 5. Phase 7 needs 5+6. Phase 8 needs 6.

### 11.3 Definition of Done

- [ ] Front + back previews visible simultaneously on a supported device
- [ ] Both frames captured with 1 Shutter (AUTO) or 2 taps (MANUAL)
- [ ] 1 PiP combined image created and delivered through `onImageCaptured`
- [ ] The two originals are recycled, never persisted
- [ ] Sequential fallback works on devices without concurrent support
- [ ] Unsupported screen shown correctly when both tiers fail
- [ ] Tested on ≥ 5 models from ≥ 3 OEMs
- [ ] 20 consecutive captures without failure

---

## 12. Open Questions & Known Limitations

### 12.1 Pending Decisions

| Question | Status |
|---|---|
| Default layout | Decided 28/11/2026 — PiP only, no layout chooser |
| Format JPEG or HEIF? | `[DECISION PENDING]` — the host app decides |
| Delta warning threshold? | Removed with the delta/partial flow |
| Min SDK | Decided — 24; concurrent tier gated at API 30 |
| Compose or Views? | Decided — Jetpack Compose |
| Timeout per camera? | Decided — 3000ms (tier 1, per camera), 5000ms (tier 2, includes the camera switch) |

### 12.2 Unverified Assumptions

- `[UNVERIFIED]` Concurrent capture compatibility on target devices — **no benchmark**
- `[UNVERIFIED]` Actual ImageCapture resolution in concurrent mode
- `[UNVERIFIED]` Actual delta of sequential capture (target < 300ms)
- `[UNVERIFIED]` Peak RAM, thermal behavior
- Competitor features taken from App Store descriptions — not independently tested

### 12.3 Known Limitations

- Concurrent capture is not implemented; Dual always uses the sequential path
- Sequential capture always has a time delta > 0 between the two frames
- The Dual preview uses `PreviewView.ImplementationMode.PERFORMANCE` (SurfaceView); the single
  preview switches to `COMPATIBLE` only on API 31+ where a preview `RenderEffect` can apply
- No published device model database — must be measured
- Tier 3 (burst+flip) and Tier 4 (manual capture) are **removed from scope**
- Zoom presets and the torch/light controls are hidden while Dual is active: they act on the
  single-camera session, which is unbound. The gallery button stays available: opening it overlays
  Dual, and closing it skips the single-camera rebind while `outputType == DUAL`
- Swap rebinds the one live camera (short black frame); panel rebinds are serialised and a busy
  state ignores repeat swap/capture taps while a rebind runs
- Only the main panel is live at any time; the PiP is a placeholder or the frozen first frame
- Torch/light is not offered in Dual

### 12.4 Future Improvements

- Draggable / resizable PiP
- Independent exposure, flash, zoom per camera
- Live Photo, HDR, filters
- Smart sync (auto-retake when delta is large)
- Capability library per model based on analytics data
- Photo pairing in the Gallery (1 shot = 1 pair)

---

## Appendix

### A. References

| Document | Content |
|---|---|
| [CameraX — Select multiple cameras concurrently](https://developer.android.com/media/camera/camerax/configuration) | Front + back guide |
| [ConcurrentCamera API](https://developer.android.com/reference/kotlin/androidx/camera/core/ConcurrentCamera) | API reference |
| [Camera2 — Multiple camera streams simultaneously](https://developer.android.com/media/camera/camera2/multiple-camera-streams-simultaneously) | Stream config + hardware limits |
| [AOSP — Concurrent camera streaming](https://source.android.com/docs/core/camera/concurrent-streaming) | Camera HAL |
| [CameraManager.getConcurrentCameraIds](https://developer.android.com/reference/android/hardware/camera2/CameraManager) | Combination query |
| [Jetpack Camera App](https://github.com/google/jetpack-camera-app) | Sample dual concurrent + PiP |
| [AVCaptureMultiCamSession](https://developer.apple.com/documentation/avfoundation/avcapturemulticamsession) | iOS equivalent (separate spec) |
| [WWDC19 — Multi-Camera Capture](https://developer.apple.com/videos/play/wwdc2019/249/) | ISP limits, hardware/thermal cost |

### B. iOS Cross-Reference

If expanded to iOS: `AVCaptureMultiCamSession` (iOS 13+, iPhone XS+), `AVCaptureDataOutputSynchronizer`, `hardwareCost` / `systemPressureCost` > 1.0 = fail. Module architecture identical to §4 — only swap the engine for Swift/AVFoundation. See the separate iOS research.

### C. Test Results

*(Fill in when the device matrix runs — no data yet.)*

| Model | Tier | Bind | Delta | 20× capture | Notes |
|---|---|---|---|---|---|
| — | — | — | — | — | not tested |
