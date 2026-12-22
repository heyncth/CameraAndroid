# Gallery — Implementation Specification

> Source of truth for the in-camera gallery (iPhone Photos–style library grid + viewer).
> Audited against the current `mijickcamera` Android port and the `:app` demo.
> Date: 26/11/2026.

Tag legend: `[MUST]` mandatory · `[SHOULD]` recommended · `[OPTIONAL]` optional ·
`[VERIFIED]` confirmed in source/docs · `[UNVERIFIED]` must be validated on hardware ·
`[PENDING]` decision required.

## 1. Overview

### 1.1 Description

The camera screen gains a gallery entry point in the bottom-left slot (where the torch button
currently sits). Tapping it opens a full-screen, iPhone Photos–style library:

- thumbnail grid grouped by month, with pinch density (5 / 3 / 1 columns),
- Select mode with multi-select and bottom actions,
- full-screen viewer with horizontal swipe, pinch / double-tap zoom, tap-to-hide chrome,
- inline video playback.

The gallery is library code (`:mijickcamera`), not demo code. Media comes from a
`GalleryMediaSource`, because the library itself does **not** persist captures today:
photos stay as an in-memory `Bitmap` and videos are written to `cacheDir/MijickCamera.mp4`
(see §7.1). The demo already persists both into an app-owned `captures/` directory, which is the
default source for the sample.

### 1.2 Objectives

- [MUST] Give users a way to review what they just captured without leaving the camera.
- [MUST] Match the recognisable iPhone Photos library behaviours: dense grid, pinch densities,
  month headers, Select mode, swipeable full-screen viewer.
- [MUST] Work with **zero storage permission** for app-owned media.
- [MUST] Keep the camera session released while the gallery is open.
- [SHOULD] Stay dependency-free (no Coil / Paging / Media3), matching the current module.

### 1.3 Target platform

| Item | Value |
|---|---|
| Module | `:mijickcamera` (Android library) |
| UI | Jetpack Compose (BOM `2026.08.00`), Material 3 |
| minSdk / compileSdk | 24 / 37 |
| Demo host | `:app` (`com.mijick.camera.sample`) |
| Theme | `MijickCameraTheme` (dark, `MijickColors`) |

### 1.4 Scope

| In scope | Out of scope |
|---|---|
| Gallery entry + last-media thumbnail on the camera screen | Camera UI redesign beyond moving the torch button |
| Camera session pause/resume around the gallery | Cloud sync, albums, search, favourites, "For You" |
| Grid: month sections, 5/3/1 density pinch, square thumbs | Years view, Collections / Search tabs |
| Select mode: checkmarks, share, delete | Drag-to-multi-select, context menus |
| Viewer: swipe, pinch zoom, double-tap zoom, chrome toggle | Editing, crop, filters, EXIF panel |
| Video thumbnails and inline playback | Trim, slow-motion playback controls |
| App-directory source (default) and MediaStore source | MediaStore write / camera-roll replacement |

### 1.5 Dependencies

| Item | Status |
|---|---|
| Compose Foundation `LazyVerticalGrid`, `HorizontalPager`, `detectTransformGestures` | Already available via BOM |
| `androidx.compose.material.icons.core` (`ArrowBack`, `Share`, `Delete`, `PlayArrow`) | Already available |
| `MediaMetadataRetriever` (video thumbnail + duration) | Framework, API 10+ |
| `androidx.exifinterface` | **Not added** — not required; orientation is handled by `BitmapFactory` + metadata only if needed |
| Coil / Paging 3 / Media3 | **Not added** — see §7.4 `[PENDING]` |

## 2. Requirements & User Flow

### 2.1 Functional requirements

| ID | Requirement | Tag |
|---|---|---|
| FR-001 | A gallery button is shown in the bottom-left control slot when a gallery source is configured. | `[MUST]` |
| FR-002 | The gallery button shows the most recent item's thumbnail, or a neutral gallery glyph when empty. | `[SHOULD]` |
| FR-003 | The torch button lives in the top-right control row, is shown only in Video mode (`outputType == VIDEO`, replacing the flash button there), and stays visible while recording. Gating: `lightButtonAllowed && hasLight && isSessionRunning`. | `[MUST]` |
| FR-004 | The gallery button is hidden while recording. | `[MUST]` |
| FR-005 | Opening the gallery releases the CameraX use cases (no live camera behind the grid). | `[MUST]` |
| FR-006 | Closing the gallery re-binds the camera and restores the previous mode / lens / torch state. | `[MUST]` |
| FR-007 | Items are listed newest-first from the configured source. | `[MUST]` |
| FR-008 | Items are grouped under month headers (`November 2026`). | `[MUST]` |
| FR-009 | Grid density supports 5, 3 and 1 columns, default 3. | `[MUST]` |
| FR-010 | Pinch-out increases density, pinch-in decreases it; the change is discrete and stable (no flicker). | `[MUST]` |
| FR-011 | Tapping a tile opens the viewer at that item. | `[MUST]` |
| FR-012 | Swiping horizontally in the viewer moves to the adjacent item. | `[MUST]` |
| FR-013 | Pinch and double-tap zoom the viewer image (1×–5×), with panning bounded to the image. | `[MUST]` |
| FR-014 | Tapping the viewer toggles chrome (top bar / bottom bar) visibility. | `[MUST]` |
| FR-015 | Select mode is entered from the "Select" action; tapping tiles toggles selection. | `[MUST]` |
| FR-016 | Select mode shows `N selected` and bottom actions (share, delete); 0 selected disables them. | `[MUST]` |
| FR-017 | Videos show a duration badge in the grid and play inline in the viewer. | `[MUST]` |
| FR-018 | Empty sources show an empty state instead of a blank screen. | `[MUST]` |
| FR-019 | A permission-denied MediaStore source shows an actionable state, not a crash or empty grid. | `[MUST]` |
| FR-020 | App-directory sources require no runtime storage permission. | `[MUST]` |
| FR-021 | Deleting selected app-owned files removes them from the grid and refreshes the cover. | `[SHOULD]` |
| FR-022 | Share sends the selected items through the system chooser. | `[SHOULD]` |

### 2.2 Non-functional requirements

| ID | Requirement | Tag |
|---|---|---|
| NFR-001 | Thumbnail decode happens off the main thread with bounded memory; no `OutOfMemoryError` on 1,000+ items. | `[MUST]` |
| NFR-002 | Scrolling stays at 60 fps on the target device with ≥ 300 items. | `[SHOULD]` — `[UNVERIFIED]` until measured |
| NFR-003 | Opening the gallery shows the first screenful within 500 ms for ≤ 500 items. | `[SHOULD]` — `[UNVERIFIED]` |
| NFR-004 | Camera state is never lost across open/close (mode, lens, grid, torch, filters). | `[MUST]` |
| NFR-005 | No ANR from synchronous file IO on the main thread. | `[MUST]` |
| NFR-006 | All controls meet a 48 dp touch target and expose content descriptions. | `[MUST]` |

### 2.3 User flow

```
Camera screen (bottom-left = gallery thumb)
  → tap gallery
      → gallery.open()
      → camera.cancel()                         (unbind use cases)
      → source.load() on Dispatchers.IO         (scan + sort)
      → grid, month sections, cover = items[0]
  → pinch out / in                              (3 → 5 → 1 columns)
  → tap tile                                    (viewer at index; swipe / zoom / play)
  → back                                        (grid, same scroll position)
  → Select                                      (checkmarks, bottom share/delete)
  → back / close                                (gallery.close(); camera.setup() again)
```

### 2.4 UI / UX behavior

| State | Grid | Top bar | Bottom bar |
|---|---|---|---|
| Loading | Skeleton tiles / spinner | `Photos` | Hidden |
| Loaded | Month sections, square thumbs | `Photos` + `Select` | Hidden |
| Empty | "No Photos or Videos" + hint | `Photos` | Hidden |
| Error (permission) | Message + `Allow access` / `Open settings` | `Photos` | Hidden |
| Select mode | Checkmark overlay, dimmed unselected chrome | `Cancel` + `N selected` | `Share` · `Delete` |
| Viewer | — | `Back` + date + `Share` | Video: play/pause + scrubber |
| Viewer, chrome hidden | — | Hidden | Hidden |

## 3. Technical Design

### 3.1 Architecture

```
MCamera (host)
  ├─ CameraManager            (existing, ViewModel)
  │    └─ gallery: GalleryManager        ← new
  │         ├─ source: GalleryMediaSource
  │         ├─ state: GalleryState (items, groups, selection, visible, loading, error)
  │         └─ thumbnails: GalleryThumbnailLoader (LruCache)
  ├─ DefaultCameraScreen      (manager, close)
  │    └─ GalleryButton → manager.gallery.open()
  └─ DefaultGalleryScreen(galleryManager)
       ├─ GalleryGrid            (LazyVerticalGrid + pinch density)
       ├─ GallerySelectionBar
       └─ GalleryViewerScreen    (HorizontalPager + zoom + video)
```

`MCameraContent` observes `manager.gallery.state`; when `isVisible`, it renders
`config.galleryScreen` instead of the camera screen (mirroring the existing
`capturedMediaScreen` switch).

### 3.2 Components

| Component | Responsibility | Location (new unless noted) |
|---|---|---|
| `GalleryManager` | Load, sort, group, selection, delete, visibility, session pause/resume | `core/` or `manager/GalleryManager.kt` |
| `GalleryState` / `GalleryMedia` / `GalleryGroup` | Immutable UI state + item model | `core/GalleryModels.kt` |
| `GalleryMediaSource` | Abstraction over media locations | `core/GalleryMediaSource.kt` |
| `FileDirectoryMediaSource` | Scans an app-owned directory | same |
| `MediaStoreMediaSource` | Queries images + videos from MediaStore | same |
| `GalleryThumbnailLoader` | Bounded async decode (`BitmapFactory`, `MediaMetadataRetriever`) | `manager/GalleryThumbnails.kt` |
| `DefaultGalleryScreen` | Grid + select chrome | `ui/screens/gallery/` |
| `GalleryViewerScreen` | Pager viewer, zoom, video | same |
| `GalleryButton` | Bottom-left entry with cover thumbnail | `ui/screens/DefaultCameraScreen.kt` |
| `MCameraConfig.gallery` | Enables/parameterises the gallery | `ui/MCameraConfig.kt` (existing) |
| `MCameraController.openGallery()` / `refreshGallery()` | Host-facing actions | `ui/MCameraConfig.kt` (existing) |

### 3.3 Data flow

1. `MCamera` receives `MCameraConfig.gallery`; on first composition it calls
   `manager.configureGallery(galleryConfig)`.
2. `GalleryManager.open()` sets `isVisible = true`, clears selection, and launches
   `source.load()` on `Dispatchers.IO`.
3. Load result is sorted by `takenAtMillis` desc, then grouped by month key
   (`yyyy-MM`); groups preserve that order.
4. The grid requests thumbnails per visible tile; the loader caches by `media.id + sizePx`.
5. Selection mutates a `Set<String>` of ids; delete maps ids to items and delegates to the source.
6. `close()` unbinds gallery UI state (keeps `cover`) and asks the host to re-bind the camera.

### 3.4 APIs

```kotlin
// ---- models -------------------------------------------------------------
enum class GalleryMediaKind { IMAGE, VIDEO }

data class GalleryMedia(
    val id: String,                 // stable: file path or MediaStore id
    val uri: Uri,                   // content:// or file://
    val takenAtMillis: Long,
    val kind: GalleryMediaKind,
    val durationMillis: Long? = null,
    val width: Int = 0,
    val height: Int = 0,
    val displayName: String = "",
)

data class GalleryGroup(val key: String, val label: String, val items: List<GalleryMedia>)

data class GalleryState(
    val isVisible: Boolean = false,
    val isLoading: Boolean = false,
    val items: List<GalleryMedia> = emptyList(),
    val groups: List<GalleryGroup> = emptyList(),
    val selection: Set<String> = emptySet(),
    val cover: GalleryMedia? = null,
    val error: GalleryError? = null,
)

sealed interface GalleryError {
    data object PermissionDenied : GalleryError
    data object LoadFailed : GalleryError
    data class DeleteFailed(val failed: List<String>) : GalleryError
}

// ---- source -------------------------------------------------------------
interface GalleryMediaSource {
    suspend fun load(): GalleryLoadResult
    suspend fun delete(items: List<GalleryMedia>): GalleryDeleteResult =
        GalleryDeleteResult.Unsupported
    val requiresReadPermission: Boolean get() = false
}

class FileDirectoryMediaSource(
    private val directory: File,
    private val extensions: Set<String> = setOf("jpg", "jpeg", "png", "webp", "mp4", "webm", "3gp"),
) : GalleryMediaSource

class MediaStoreMediaSource(private val context: Context) : GalleryMediaSource {
    override val requiresReadPermission = true
}

// ---- manager ------------------------------------------------------------
class GalleryManager internal constructor(/* scope, source provider */) {
    val state: StateFlow<GalleryState>
    fun open()
    fun close()
    fun refresh()
    suspend fun toggleSelection(id: String)
    fun clearSelection()
    suspend fun deleteSelected()
    fun setColumnCount(columns: Int)   // persisted in SavedStateHandle
}

// ---- config additions ---------------------------------------------------
data class MCameraGalleryConfig(
    val source: GalleryMediaSource,
    val allowShare: Boolean = true,
    val allowDelete: Boolean = true,
    val requestPermissionOnOpen: Boolean = true,
)

data class MCameraConfig(
    /* … existing fields … */
    val gallery: MCameraGalleryConfig? = null,   // null ⇒ no gallery button
    val galleryScreen: (@Composable (manager: GalleryManager) -> Unit) =
        { DefaultGalleryScreen(manager = it) },
)

class MCameraController {
    fun openGallery()
    fun refreshGallery()
}
```

### 3.5 Core logic

**Density snapping** — one continuous scale accumulator, discrete columns with hysteresis:

```kotlin
// default 3; pinch out → 5; pinch in → 1
fun columnsFor(scale: Float, current: Int): Int = when {
    scale >= 1.35f -> 5
    scale <= 0.70f -> 1
    current == 5 && scale >= 0.90f -> 5
    current == 1 && scale <= 0.95f -> 1
    else -> 3
}
```

**Month grouping** (API 24–safe formatting):

```kotlin
private val monthFormat = SimpleDateFormat("LLLL yyyy", Locale.getDefault())
private val monthKeyFormat = SimpleDateFormat("yyyy-MM", Locale.getDefault())
```

**Session pause/resume** — reuse existing lifecycle hooks and add only a thin `resumeSession()`
wrapper around `setup(context, lifecycleOwner)`; do not fork the camera session:

```kotlin
fun GalleryManager.open() {
    if (cameraState.isRecording) return          // UI already hides the button
    camera.cancel()                              // provider.unbindAll(), state reset
    state = state.copy(isVisible = true, isLoading = true, selection = emptySet())
    scope.launch(io) { /* load + group */ }
}

fun GalleryManager.close() {
    state = state.copy(isVisible = false)
    camera.resumeSession()                       // new: delegates to setup(context, lifecycleOwner)
}
```

## 4. Implementation Details

### 4.1 Camera screen integration

- Remove the torch (`MijickBottomButton`, `mijick_icon_light`) from `BottomBar`'s start slot.
- Add the torch to the `TopBar` control row **before** grid/flip/flash, gated by
  `lightButtonAllowed && manager.hasLight && state.isSessionRunning && state.outputType == VIDEO`
  with the same yellow-on state. Video is the only mode that shows it, and it stays on screen while
  recording (the top bar keeps its trailing row during a clip; only the leading settings row hides).
- Put `GalleryButton` in the freed bottom-left slot:
  - 48 dp circular button on `colors.backgroundSecondary`;
  - cover image clipped to a rounded square, `contentScale = ContentScale.Crop`;
  - empty/placeholder drawable `mijick_icon_gallery` (new, vector 24 dp);
  - visible only when `config.gallery != null && state.isSessionRunning && !state.isRecording`.
- Add `DefaultScreenButtonsConfig.galleryButtonAllowed = true`.
- After capture, call `gallery.refresh()` from `MCameraController.reopenCameraScreen()`; the
  demo's `onImageCaptured` / `onVideoCaptured` already save before reopening.
- Note: removing the top-left close (X) is a separate demo decision and is **not** required by
  this feature; the gallery back affordance is independent.

### 4.2 Grid behavior

| Property | Behavior |
|---|---|
| Container | `LazyVerticalGrid(GridCells.Fixed(columns))`, spacing `1.dp`, content padding 1 dp on start/end/top and 4 dp at the bottom; the screen column carries `statusBarsPadding()` + `navigationBarsPadding()`, so the last row clears the system nav bar |
| Aspect | multi-column: `aspectRatio(1f)` + `ContentScale.Crop`; single column: natural ratio clamped to `0.5f..1.5f`, fallback `3f/4f` |
| Headers | Full-span item per month: label left-aligned, 17 sp semibold, 16 dp horizontal padding, 12 dp top |
| Section pinning | `[OPTIONAL]` sticky header per month |
| Scroll restore | `rememberLazyGridState()` held in `DefaultGalleryScreen` above the viewer early-return; the position survives the viewer round-trip and a density change |
| Pinch | Horizontal-dominant pinch on the grid; `scale` accumulated from `detectTransformGestures`; snapped via §3.5; vertical drags still scroll |
| Density memory | `rememberSaveable` within the gallery session; `[PENDING]` whether to persist app-wide |
| Tile badge | Video: bottom-left duration `m:ss`, black 50 % pill, 11 sp |
| Empty source | Centered icon + "No Photos or Videos" + "Captures will appear here." |

### 4.3 Selection

- `Select` in the top bar replaces the title area with `N selected` and a `Cancel` action.
- Tapping a tile toggles selection instead of opening the viewer; selected tiles get a
  translucent overlay, a filled circle (brand `textBrand`) with a white check, and a subtle
  scale-down (0.95) press state.
- Bottom bar: `Share` (enabled when `N > 0 && allowShare`) and `Delete`
  (enabled when `N > 0 && allowDelete`). Destructive delete asks for confirmation.
- `[SHOULD]` Long-press a tile to enter Select mode with that tile selected.
- Leaving the gallery clears the selection.

### 4.4 Viewer

| Gesture / state | Expected result |
|---|---|
| Horizontal swipe (scale == 1) | Moves one item; pager settles with `beyondViewportPageCount = 1` |
| Pinch | 1×–5× zoom, focal-point anchored |
| Double tap | Toggles 1× ↔ 2.5× at tap point |
| Drag while zoomed | Pans; clamps to image bounds |
| Tap (no zoom) | Toggles chrome |
| Swipe down (`[OPTIONAL]`) | Dismiss back to grid |
| Page changed | Resets zoom and stops the previous video |
| Video page | Inline `VideoView`, tap play/pause overlay, duration + elapsed, audio focus on play, release on dispose |
| Chrome | Top: back, date (`26 November 2026 at 14:05`), share; bottom: video controls |
| Missing item | Item dropped from the list; if empty, close viewer |

### 4.5 Thumbnails

```kotlin
// decode bounds first, then sample to the requested size
val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
BitmapFactory.decodeFile(path, opts)
opts.inSampleSize = sampleSize(opts.outWidth, opts.outHeight, targetPx)
opts.inJustDecodeBounds = false
```

- Target size: `min(tileSizePx, 512)`; single-column tiles request `1080`.
- Video: `MediaMetadataRetriever.setDataSource(path)` → `getFrameAtTime(0, OPTION_CLOSEST_SYNC)`,
  3 s timeout, placeholder on failure.
- Cache: `LruCache<String, Bitmap>` budget = `Runtime.maxMemory() / 8`, entries measured in bytes.
- Cancellation: decode runs in `produceState`/`LaunchedEffect` and is cancelled when the tile
  leaves composition.
- MediaStore items decode through `contentResolver.openInputStream(uri)`.

### 4.6 Data models and storage

- No new database. The source of truth stays the file system / MediaStore.
- File source sorts by `File.lastModified()`; when a capture writes a filename timestamp it
  `[SHOULD]` prefer that over mtime (demo uses `capture_<millis>.jpg`).
- Delete (file source): `File.delete()` per item; failures are collected and reported once.
- Delete (MediaStore, API 30+): `MediaStore.createDeleteRequest`; API 29: delete own items or
  surface `RecoverableSecurityException` as "Couldn't delete". `[PENDING]` whether the library
  should own MediaStore deletion at all (see §7.4).
- Share: `Intent.ACTION_SEND_MULTIPLE` with `type = "*/*"` and `FLAG_GRANT_READ_URI_PERMISSION`,
  wrapped in `Intent.createChooser`.

### 4.7 Validation

| Input | Rule | Failure |
|---|---|---|
| Source configured, directory missing | Treat as empty; create lazily only on first capture | Empty state |
| Unsupported extension | Skipped during scan | — |
| Zero-byte / corrupt image | Tile shows placeholder; excluded from viewer open? No — openable, viewer shows placeholder | No crash |
| Zero-byte video | No duration badge; viewer shows "Can't play this video" | No crash |
| Duplicate ids | Deduplicate keeping the newest `takenAtMillis` | — |
| Item count > 5,000 | Load first 5,000 newest; `[PENDING]` paging | Grid remains responsive |
| Selected item deleted externally | Removed from selection and list on next refresh | Count updates |

### 4.8 State management

- `GalleryManager` owns a `MutableStateFlow<GalleryState>`; UI collects lifecycle-aware.
- The manager lives in the existing `CameraManager` (a `ViewModel`), so a configuration change
  keeps the gallery open, the scroll position (via `rememberSaveable`), and the selection.
- Column count is session state; `[PENDING]` app-wide persistence.
- Camera attributes are untouched by gallery open/close; `cancel()`/`resumeSession()` restore
  from `attributes`, so mode, lens, torch and filters survive.

### 4.9 Error handling

| Failure | UI | Recovery |
|---|---|---|
| Read permission denied | Card: "Allow access to your photos" + button | Re-request, or "Open settings" after `shouldShowRequestPermissionRationale == false` |
| Partial access (API 34+) | Grid shows allowed subset | "Manage" hint `[OPTIONAL]` |
| Source load throws | "Couldn't load photos" + Retry | Retry calls `refresh()` |
| Thumbnail decode fails | Grey placeholder with image glyph | Retried on next bind |
| Delete partially fails | Snackbar "Couldn't delete N items" | Failed items stay selected |
| Camera re-bind fails on close | Existing `CANNOT_SETUP_CAMERA` error card | Existing error card handles it |

### 4.10 Edge cases

| # | Case | Expected |
|---|---|---|
| 1 | Open gallery with 0 items | Empty state; gallery button still available |
| 2 | Open gallery with 1 item | Viewer opens; no swipe pages beyond it |
| 3 | Rotate in gallery | Grid columns and selection preserved |
| 4 | Rotate in viewer | Same item and zoom reset to 1× |
| 5 | Press system back in viewer | Returns to grid, not to the camera |
| 6 | Press system back in Select mode | Exits Select mode |
| 7 | Press system back in grid | Returns to camera and re-binds |
| 8 | App backgrounded in gallery | Camera stays released; no capture occurs |
| 9 | Incoming call while gallery open | No camera conflict; session resumes on return |
| 10 | Capture saved while gallery open (external) | Not required to live-update; refresh on next open |
| 11 | Very large image (e.g. 108 MP) | Downsampled decode; no OOM |
| 12 | Video > 4 GB / unsupported codec | Error text in viewer; app stable |

## 5. Constraints & Considerations

### 5.1 Platform limitations

- `[VERIFIED]` minSdk is 24, so `java.time` formatters are unavailable without desugaring; use
  `SimpleDateFormat` for month labels.
- `[VERIFIED]` The module has no Coil, Paging or Media3 dependency; the first version decodes
  with platform APIs to avoid expanding the library's dependency surface.
- `[VERIFIED]` CameraX is fully unbound while the gallery is open; reopening re-binds from
  `CameraManagerAttributes`, which is the same path used on permission grant.
- `[VERIFIED]` Photos are not persisted by the library (`PhotoCapture.kt` hands over a `Bitmap`);
  a gallery therefore only shows media the host app saved.

### 5.2 Permissions and security

| Source | API 24–28 | API 29–32 | API 33+ | API 34+ |
|---|---|---|---|---|
| App directory (`getExternalFilesDir`) | None | None | None | None |
| MediaStore (whole device) | `READ_EXTERNAL_STORAGE` | `READ_EXTERNAL_STORAGE` | `READ_MEDIA_IMAGES` + `READ_MEDIA_VIDEO` | same + optional `READ_MEDIA_VISUAL_USER_SELECTED` |

- [MUST] The library must **not** declare storage permissions in its own manifest, so consumers
  without a gallery are unaffected. Document the consumer-side entries instead.
- [MUST] Request media permissions only when `gallery.requiresReadPermission` and
  `requestPermissionOnOpen`.
- `[VERIFIED]` Google Play restricts broad photo/video access to apps whose core function needs
  it, with a declaration; an app-owned-directory gallery avoids that review entirely.
- URIs passed to the system chooser must be granted per-intent; no `file://` URIs leak
  (`FileProvider` or MediaStore content URIs only).

### 5.3 Performance

- Thumbnail work is IO-bound and bounded by tile size; no full-resolution decodes in the grid.
- `MediaMetadataRetriever` is the most expensive path; cache aggressively and reuse one retriever
  per decode (never keep it alive globally).
- The item list is held in memory; 5,000 items ≈ a few hundred KB of metadata, acceptable for v1.

### 5.4 Compatibility

- Test API 29 (Huawei HMA-L29, current target), API 33 and API 34+ for the permission split.
- OEM galleries do not matter; the app owns its own UI.
- Compose `HorizontalPager` and `LazyVerticalGrid` APIs are covered by the pinned BOM.

### 5.5 Known limitations

- No Years view, albums, search, favourites, or cloud items.
- MediaStore source is read-only aside from delete, and broad access depends on Play approval.
- Video thumbnails may be black for some codecs; the player still works.
- No paging: very large libraries load a capped list.

## 6. Testing & Acceptance Criteria

### 6.1 Functional test cases

| ID | Scenario | Expected |
|---|---|---|
| TC-001 | Configure gallery and open the camera | Bottom-left shows gallery button with newest thumbnail |
| TC-002 | No gallery config | No gallery button; torch position change still applies |
| TC-003 | Capture photo, open gallery | New photo appears first under the current month |
| TC-004 | Record video, stop, open gallery | Video tile with duration badge appears first |
| TC-005 | Tap a tile | Viewer opens at that item |
| TC-006 | Swipe viewer left/right | Moves to adjacent items, stops at ends |
| TC-007 | Pinch out on grid | Columns go 3 → 5; no flicker |
| TC-008 | Pinch in on grid | Columns go 3 → 1; full-width tiles keep aspect |
| TC-009 | Tap `Select`, tap two tiles | Header shows `2 selected`; actions enable |
| TC-010 | Cancel selection | Checkmarks cleared; normal tap opens viewer |
| TC-011 | Delete selected app-owned items | Files removed, grid and cover updated |
| TC-012 | Share one item | System chooser opens with a readable URI |
| TC-013 | Open gallery while recording | Not possible (button hidden) |
| TC-014 | Close gallery | Camera re-binds; mode/lens/torch unchanged |
| TC-015 | Tap video tile | Inline playback starts; leaving the page stops audio |
| TC-016 | Tap viewer | Chrome hides; second tap restores it |

### 6.2 Edge case tests

- Empty directory; directory deleted while the app runs.
- Corrupt JPEG, zero-byte MP4, 108 MP JPEG.
- 5,000 generated files: scroll smoothness, memory ceiling, open latency.
- Rotation in grid, viewer and Select mode.
- Permission denied / revoked, API 34 partial access.
- Back stack: viewer → grid → camera; Select → grid.

### 6.3 Integration tests

- `MCameraConfig.gallery` wired through `MCamera`; existing captured-media flow still works.
- Capture callbacks save → `refreshGallery()` → cover updates without reopening.
- Camera error card still renders above the camera screen (gallery closed).
- `:app:assembleDebug` and unit tests must exit 0 (`[VERIFIED]` current baseline).

### 6.4 Unit tests (new)

| Test | What it proves |
|---|---|
| `GalleryGroupingTest` | Month keys, ordering, empty groups omitted |
| `GalleryColumnsTest` | Scale → column snapping with hysteresis |
| `GallerySelectionTest` | Toggle, clear, count, delete payload |
| `FileDirectoryMediaSourceTest` | Extension filtering, newest-first, dedupe, missing dir |
| `GalleryThumbnailSamplingTest` | `inSampleSize` math for target sizes |

### 6.5 Expected results / Definition of Done

- [ ] All P0 requirements implemented and TC-001 … TC-016 pass on API 29 and API 33+ hardware.
- [ ] `:app:assembleDebug` and `:mijickcamera:testDebugUnitTest` exit 0.
- [ ] No storage permission prompt on the demo's app-owned gallery.
- [ ] Camera session is released while the gallery is open (verified via `dumpsys media.camera`
      or logcat "Camera closed").
- [ ] No `OutOfMemoryError` with a 1,000-item directory.
- [ ] Grid, viewer and Select mode are usable with TalkBack (labels + 48 dp targets).

## 7. References & Pending Decisions

### 7.1 Verified facts (source)

| Fact | File |
|---|---|
| Photos are delivered as an in-memory `Bitmap`, not saved by the library | `manager/PhotoCapture.kt` |
| Videos are recorded to `cacheDir/MijickCamera.mp4` | `manager/VideoRecorder.kt` |
| Camera ↔ captured-media switching in the host | `ui/MCamera.kt` |
| Captured media state + setters | `manager/CameraManager.kt` (`setCapturedMedia`, `clearCapturedMedia`) |
| Session setup / teardown | `manager/CameraManager.kt` (`setup`, `cancel`) |
| Bottom-left torch, top-right grid/flip/flash | `ui/screens/DefaultCameraScreen.kt` (`TopBar`, `BottomBar`) |
| Button visibility flags | `ui/screens/DefaultCameraScreen.kt` (`DefaultScreenButtonsConfig`) |
| Demo persists to `getExternalFilesDir("captures")` | `app/.../MainActivity.kt` |
| No Coil / Paging / Media3; minSdk 24 | `mijickcamera/build.gradle.kts`, `gradle/libs.versions.toml` |
| Theme colours incl. `textBrand` / selection accent | `theme/MijickColors.kt` |

### 7.2 External documentation

- Android shared media / MediaStore: <https://developer.android.com/training/data-storage/shared/media>
- Partial photo & video access (API 34): <https://developer.android.com/about/versions/14/changes/partial-photo-video-access>
- Runtime permissions: <https://developer.android.com/training/permissions/requesting>
- Play photo/video permission policy: <https://support.google.com/googleplay/android-developer/answer/14115180>
- Compose lazy grid: <https://developer.android.com/develop/ui/compose/lists#grids>
- Compose gestures: <https://developer.android.com/develop/ui/compose/touch-input/pointer-input/multi-touch>
- Apple Photos browsing basics: <https://support.apple.com/guide/iphone/browse-photos-iph3d267114/ios>
- `MediaMetadataRetriever`: <https://developer.android.com/reference/android/media/MediaMetadataRetriever>

### 7.3 Unverified assumptions

- `[UNVERIFIED]` Exact iOS default column count and whether the 5-column density is reachable on
  all device classes; this spec fixes the ladder at 5 / 3 / 1 with 3 as the default.
- `[UNVERIFIED]` Whether the long-press-to-select gesture is expected by Android users; kept as
  `[SHOULD]`.
- `[UNVERIFIED]` Performance targets in §2.2 on the Huawei HMA-L29; must be measured.
- `[UNVERIFIED]` Video thumbnail availability across OEM codecs.

### 7.4 Pending decisions

- `[PENDING]` Persist the grid density across sessions? (Currently session-only.)
- `[PENDING]` Ship `MediaStoreMediaSource` in v1, or app-directory only with MediaStore as a
  follow-up? MediaStore adds permissions, Play declaration and API-29 delete complexity.
- `[PENDING]` Should delete be library-owned for MediaStore, or delegated to an
  `onDeleteMedia` callback so the host applies its own policy?
- `[PENDING]` Add Coil (async image loading) vs. keep the in-house thumbnail loader.
- `[PENDING]` Add Paging 3 for libraries above ~5,000 items?
- `[PENDING]` Light theme variant (iPhone follows system appearance; MijickCamera is dark-only).

### 7.5 Open questions

- Should the gallery entry open the system photo picker instead of an in-app grid when the host
  only needs "recent capture" review? (iPhone-style grid assumes in-app browsing.)
- Should a freshly captured photo auto-open the viewer, replacing the removed review screen?
- Does the host need a callback when the gallery deletes something, to update its own state?

### 7.6 Out-of-scope follow-ups

- Years view and Collections/Search tabs (iOS 26 library structure).
- Drag-to-select ranges and item context menus.
- Editing, filters, favourite, hide.
