# Flip While Recording — Implementation Specification

> Source of truth for switching front/back camera during an active video recording.
> Audited from the `camerax-android` implementation (`CameraViewModel`, `CameraSession`, settings).
> Date: 26/11/2026.

Tag legend: `[MUST]` mandatory · `[SHOULD]` recommended · `[OPTIONAL]` optional ·
`[VERIFIED]` confirmed in source/docs · `[UNVERIFIED]` must be validated on hardware ·
`[PENDING]` decision required.

## 1. Overview

### 1.1 Description

The user starts a video recording, taps the flip button, and the camera switches from back to
front (or front to back) **without stopping or splitting the clip**. The MP4 keeps recording into
the same output file and the preview re-attaches to the new lens.

### 1.2 Objectives

- [MUST] Keep one continuous recording across a lens switch.
- [MUST] Never expose a broken preview or a crash when the new lens fails to bind.
- [MUST] Be opt-in (Settings toggle, default off) because support depends on the device/HAL.
- [SHOULD] Keep the lens-switch latency low enough that the clip does not show a long frozen frame.

### 1.3 Scope

| In scope | Out of scope |
|---|---|
| Back ↔ front switch during a normal VIDEO recording | Switching lens during slow-motion / high-speed recording |
| Single output file for the whole clip | Dual-photo simultaneous sessions |
| Persisting the option across launches | Seamless transition animation (no cross-fade) |
| Fallback when the bind fails | Switching during still capture or motion-photo capture |

### 1.4 Dependencies

| Item | Value |
|---|---|
| Platform | Android |
| Framework | CameraX (`Preview` + `VideoCapture<Recorder>`) |
| CameraX API | `PendingRecording.asPersistentRecording()` (`@ExperimentalPersistentRecording`) |
| Settings | `SharedPreferences` key `key_flip_while_recording`, default `false` |
| Permissions | `CAMERA`, optional `RECORD_AUDIO` (unchanged by this feature) |

## 2. Requirements & User Flow

### 2.1 Functional requirements

| ID | Requirement | Tag |
|---|---|---|
| FR-001 | Flip control is always visible during recording. | `[MUST]` |
| FR-002 | Tapping flip while recording switches lens and continues the same recording. | `[MUST]` |
| FR-003 | The recording is created as a *persistent* recording so it survives the rebind. | `[MUST]` |
| FR-004 | After the switch the preview stays live and correctly oriented. | `[MUST]` |
| FR-005 | Stop/pause/mute still operate on the same recording after the switch. | `[MUST]` |
| FR-006 | When the setting is off, the flip control disappears while recording. | `[MUST]` |
| FR-007 | Mode changes / timer / extensions remain blocked during recording. | `[MUST]` |
| FR-008 | If the new lens cannot be bound, show an error and fall back to the previous lens. | `[SHOULD]` — partially implemented, see §4.6 |
| FR-009 | Flip during slow-motion (high-speed) recording is rejected. | `[MUST]` |
| FR-010 | Flip during motion-photo capture is rejected. | `[MUST]` |

### 2.2 Non-functional requirements

| ID | Requirement | Tag |
|---|---|---|
| NFR-001 | No crash, no orphaned video file, no duplicated MediaStore row on failure. | `[MUST]` |
| NFR-002 | Recording timeline stays monotonic; duration is not reset by the switch. | `[MUST]` |
| NFR-003 | Audio track continues uninterrupted (same `Recorder`). | `[MUST]` — `[UNVERIFIED]` on hardware |
| NFR-004 | Preview resumes within a few frames after rebind. | `[SHOULD]` — `[UNVERIFIED]` latency |

### 2.3 User flow

```
VIDEO mode, idle
  → tap shutter            → recording starts (persistent when setting on)
  → flip button visible     (setting on + mode allows persistent recording)
  → tap flip
      → lens toggles, bindRevision++          [state updated immediately]
      → CameraSession sees retainRecording
      → reuse Preview + VideoCapture, rebind to new selector
      → preview live again, recording still running
  → tap shutter            → recording stops and is finalized/published once
```

### 2.4 UI behavior

| State | Flip control |
|---|---|
| Photo / Dual Photo idle | Visible (normal behavior) |
| VIDEO idle | Visible |
| Recording, setting off | Hidden (replaced by a 48dp spacer) |
| Recording, setting on, mode supports persistence | Visible |
| Recording, slow motion / motion capture | Hidden or no-op |
| Rebinding | Enabled (no spinner in current implementation) |

## 3. Technical Design

### 3.1 Architecture

```
CameraViewModel
  toggleLens() ──┬─ guard: mode.showsFlip, !motionCapturing,
                 │         (!isRecording || (flipWhileRecording && allowsPersistentRecording))
                 ├─ lens = lens.toggle(); bindRevision++
                 └─ bind() builds CameraBindConfig(retainRecording = …)

CameraSession.bind()
  ├─ retainRecording && canRetainRecording()
  │     → rebindWhileRecording()   // same Preview + VideoCapture, new selector
  └─ else → full unbind/rebind path

Recorder
  └─ startRecording(persistent) → PendingRecording.asPersistentRecording()
```

### 3.2 Components

| Component | Responsibility | Location |
|---|---|---|
| `CameraViewModel.toggleLens()` | Guarding + lens state + bind revision | `ui/home/camera/CameraViewModel.kt` |
| `CameraUiState.showsFlipControl` | UI visibility rule | `ui/home/camera/CameraModels.kt` |
| `CameraBindConfig.retainRecording` | Requests the retain path | `data/camera/CameraSession.kt` |
| `CameraSession.rebindWhileRecording()` | Rebinds preview+video without dropping the recorder | `data/camera/CameraSession.kt` |
| `CameraSession.persistentPending()` | Applies `asPersistentRecording()` | `data/camera/CameraSession.kt` |
| `PreferenceSettingsRepository` | Persists the setting | `data/settings/PreferenceSettingsRepository.kt` |
| `SettingsCatalog` | Exposes the toggle (default off) | `ui/settings/SettingsCatalog.kt` |

### 3.3 Core logic (verified in code)

1. Setting read once per settings emission into `flipWhileRecordingEnabled`; state copy also carries
   `flipWhileRecording` for UI.
2. `startRecording()` passes
   `persistent = flipWhileRecordingEnabled && mode.profile().allowsPersistentRecording`.
3. `persistentPending()` calls `asPersistentRecording()` only when `persist && !highSpeedSession &&
   !motionAwaitingVideo`.
4. `bind()` sets `retainRecording = flipWhileRecordingEnabled && isRecording && !motionCapturing &&
   profile.allowsPersistentRecording`.
5. `bindSession()` short-circuits to `rebindWhileRecording()` when
   `config.retainRecording && canRetainRecording()`.
6. `canRetainRecording()` = `recording != null && videoCapture != null && preview != null &&
   !highSpeedSession`.
7. `rebindWhileRecording()` reuses the existing `Preview` and `VideoCapture`, re-points
   `surfaceProvider`, calls `provider.unbindAll()`, binds a `UseCaseGroup(preview, video)` with the
   new selector (with `viewPort` when available), then `finishBind(...)`.
8. Only `CameraMode.VIDEO` sets `allowsPersistentRecording = true`; slow-motion and dual-photo
   profiles do not.

### 3.4 APIs

```kotlin
// ViewModel
fun toggleLens()                       // guarded flip + bindRevision++
fun updateTargetRotation(rotation: Int)

// Session contract
suspend fun bind(host: CameraHost, config: CameraBindConfig): CameraBindResult

data class CameraBindConfig(..., val retainRecording: Boolean = false)
```

## 4. Implementation Details

### 4.1 State management

- `lens` flips immediately; `bindRevision` increments to trigger the `LaunchedEffect` bind.
- `bindMutex` serializes binds so two rapid flips cannot interleave.
- Recording state (`isRecording`, `recordingNanos`, `isMuted`) lives in the ViewModel and is not
  reset by the flip.

### 4.2 Rotation / orientation while recording

- `CameraScreen` pushes `PreviewView.display.rotation` into `updateTargetRotation` on bind, on
  configuration change, on `DisplayManager` display changes, and from an `OrientationEventListener`
  (degrees mapped to `Surface.ROTATION_*`).
- `CameraSession.setTargetRotation()` applies the value to `preview`, `imageCapture`,
  `dualImageCapture`, `videoCapture`, and `imageAnalysis`.
- [VERIFIED] Rebinding reuses the same use cases, so the rotation last applied remains in effect;
  `rebindWhileRecording()` does not re-apply it explicitly.
- [UNVERIFIED] Rotating the device mid-clip relies on CameraX updating the encoded orientation
  metadata; visual rotation of the already-recorded segment is not guaranteed.

### 4.3 Validation & guards

| Guard | Result |
|---|---|
| `profile.showsFlip == false` | No-op (mode without flip, e.g. some extensions) |
| `motionCapturing` | No-op |
| `isRecording` and setting off | No-op; control hidden |
| `isRecording` and profile lacks `allowsPersistentRecording` | No-op; control hidden |
| High-speed (slow-mo) session | `canRetainRecording() == false`, so full rebind path would drop the clip; UI prevents it |

### 4.4 Data & storage

- One persistent recording → one output file → one publish on finalize.
- No new storage model; MediaStore publishing is unchanged and happens on `Finalized`.

### 4.5 Error handling

- `rebindWhileRecording()` wraps the bind in try/catch, logs
  `"Flip while recording failed: …"`, and rethrows.
- The ViewModel bind `catch` shows the error as a toast/message; if the target lens was FRONT it
  resets `lens = BACK`, increments `bindRevision`, and reports "Front camera unavailable".
- [UNVERIFIED] Because `unbindAll()` runs before the failing bind, the active `Recording` may be
  terminated by CameraX; the finalize path should still publish or discard consistently — needs
  device testing.

### 4.6 Edge cases

| # | Case | Expected |
|---|---|---|
| 1 | Flip twice quickly | Second tap queued behind `bindMutex`; ends on the second lens |
| 2 | Flip while paused recording | Allowed; paused state preserved |
| 3 | Flip while muted | Mute preserved |
| 4 | Incoming call / camera stolen | Session interrupt stops recording; flip irrelevant |
| 5 | Front camera missing | Error message; reverts to back |
| 6 | Setting changed mid-recording | State syncs from settings flow; if turned off while recording, flip control disappears |
| 7 | App backgrounded while recording | `onHostStopped()` stops recording (existing behavior) |
| 8 | Back press during recording | Exit dialog: Save / Discard |

## 5. Constraints & Considerations

- [VERIFIED] `asPersistentRecording()` is experimental CameraX API; behavior depends on the
  `Recorder`/encoder supporting reuse across unbind.
- [VERIFIED] Only one `VideoCapture` is reused; a second `Recorder` must not be created.
- `provider.unbindAll()` is still executed inside `rebindWhileRecording()`, so the persistence
  guarantee comes from CameraX retaining the recording, not from avoiding unbind.
- High-speed (slow-motion) sessions cannot retain recording (`highSpeedSession` excluded).
- Permissions unchanged; no new manifest entries.
- Thermal/performance: repeated flips cause repeated binds; no throttling exists.
- Known limitation: no visual transition; the preview may briefly freeze on rebind.

## 6. Testing & Acceptance Criteria

### 6.1 Functional tests

| ID | Scenario | Expected |
|---|---|---|
| TC-001 | Setting off, record, observe controls | No flip button while recording |
| TC-002 | Setting on, record 3s, flip, record 3s, stop | One video, both scenes, duration ≈ 6s |
| TC-003 | Flip back and forth 5× during one clip | One video, no crash, monotonic duration |
| TC-004 | Flip while paused, resume, stop | One video, pause honored |
| TC-005 | Flip while muted | Audio stays muted after switch |
| TC-006 | Slow motion mode | Flip unavailable |
| TC-007 | Photo mode | Flip behaves as before (no recording) |
| TC-008 | Rapid double flip | Ends consistent, no interleaved binds |
| TC-009 | Force front-camera failure (e.g. camera blocked) | Message shown, back lens selected, no crash |
| TC-010 | Rotate device during recording and after flip | Preview upright; output orientation sane |

### 6.2 Integration / lifecycle

- Background/foreground during recording, back-press save/discard, incoming call, storage full.
- MediaStore: exactly one row per clip, no orphan temp files after failure.

### 6.3 Compatibility

- Test at least one device that supports persistent recording and one that rejects the rebind.
- [UNVERIFIED] Vendor HAL behavior on Huawei/Samsung/Xiaomi; encoder reuse is the risk.

### 6.4 Definition of Done

- [ ] TC-001 … TC-010 pass on ≥ 3 OEM devices.
- [ ] No ANR/crash in logcat during 20 consecutive flips.
- [ ] Video file plays end-to-end with both scenes and one continuous audio track.
- [ ] Setting persists across app restarts and defaults to off.

## 7. References & Pending Decisions

### 7.1 Verified facts (source)

| Fact | File |
|---|---|
| Guard + bind revision | `CameraViewModel.kt` — `toggleLens()` |
| Visibility rule | `CameraModels.kt` — `showsFlipControl` |
| Retain flag | `CameraViewModel.kt` — `CameraBindConfig(retainRecording = …)` |
| Persistent recording | `CameraSession.kt` — `persistentPending()` |
| Retain eligibility | `CameraSession.kt` — `canRetainRecording()` |
| Rebind implementation | `CameraSession.kt` — `rebindWhileRecording()` |
| Mode gate | `CameraModeCatalog.kt` — `VIDEO.allowsPersistentRecording = true` |
| Setting default off | `PreferenceSettingsRepository.kt`, `SettingsCatalog.kt` |
| Rotation plumbing | `CameraScreen.kt` (display/orientation listeners), `CameraSession.setTargetRotation` |

### 7.2 External docs

- CameraX `PendingRecording.asPersistentRecording` (experimental persistent recording).
- CameraX `ProcessCameraProvider.bindToLifecycle` / `UseCaseGroup`.
- `OrientationEventListener` and `PreviewView.getDisplay().getRotation()`.

### 7.3 Pending / unverified

- [PENDING] Should the flip control show a progress state while rebinding?
- [PENDING] Should a failed flip stop the recording explicitly instead of relying on CameraX?
- [UNVERIFIED] Audio continuity across the rebind on real devices.
- [UNVERIFIED] Exact preview freeze duration after rebind.
- [UNVERIFIED] Whether all OEM HALs accept binding the same `VideoCapture` to a different lens
  while recording.
