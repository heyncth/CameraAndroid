# Codebase Audit — MijickCamera (Huawei Mate 20 / HMA-L29, Kirin 980, API 29)

Read-only audit of `mijickcamera` + `app` + `docs`. No source file was modified.
Device facts used below come from `camera_profile_hma_l29.md` (API 29, no `MANUAL_SENSOR`, HDR path API 33+, no 60 fps photo AE, logical back 0 / front 1, UW cam 3, "tele" cam 4 collapses to 1x, 4:3 capture targets).

**Legend:** Effort = S (local edit) / M (few files) / L (design change). Impact = user-visible or risk reduction.
**Summary:** 13 quick wins, 7 high-value improvements, 6 nice-to-have / skip items. The biggest wins for this device are: stop blocking the main thread on enhancement (Q2), stop leaving failure state stuck (Q3), serialise camera bind/Dual rebinds (H1, H2), and delete the dead concurrent-dual/API-33 surface (Q6, H4).

---

## Quick wins

### Q1. Initial config overwrites live camera state on Activity recreation — S / High
- **Where:** `ui/MCamera.kt:78-88`, `manager/CameraManager.kt:717-731`, `manager/CameraManager.kt:156-171`, `app/.../MainActivity.kt:52-130`.
- **Now:** `LaunchedEffect(config)` calls `manager.configure(config.initialAttributes())` whenever the `MCameraConfig` instance changes. `configure` overwrites every field (`outputType`, `cameraPosition`, `zoomFactor`, `flashMode`, `lightMode`, `cameraFilters`, `gridVisible`, `isMotionEnabled`, `resolution`, …) with config defaults and keeps only session flags. On rotation/theme change/process recreation the Activity builds a fresh `MCameraConfig` while the `CameraManager` ViewModel survives → user's mode, zoom, flash, motion, grid and filters silently reset. `configure` does not rebind, so `outputType` can also disagree with the actually bound use cases (e.g. reset to `PHOTO` while VideoCapture is bound). Same happens in any host that builds config inside composition.
- **Better:** Apply initial attributes once per manager instance (`private var configured = false` in `CameraManager.configure`, or configure in `init`/factory from a stable snapshot), and make `configure` either not touch session-owned fields after the first bind or trigger `rebind()` when `outputType`/`isMotionEnabled` actually change. Keep config callbacks updated with `rememberUpdatedState` instead of keying effects on the whole config object.
- **Gain:** Settings survive rotation/recreation; no UI-vs-binding desync; fewer accidental config resets.
- **HMA-L29 risk:** Verify rotate after changing flash/zoom/mode; confirm no unexpected rebind black frame if `configure` is changed to rebind.

### Q2. Auto-enhance blocks the main thread for up to 1.5 s — S / High
- **Where:** `manager/PhotoCapture.kt:100-116`, `enhance/AutoEnhancer.kt:33,47-63`, `manager/CameraManager.kt:129`.
- **Now:** `scope = viewModelScope` (Main). `enhanceAndDeliver` does `scope.launch { enhanceKeyPhoto(...) }`; `AutoEnhancer.enhanceWithTimeout` calls `future.get(timeoutMs = 1500)` on that Main dispatcher, so OpenCV work blocks UI up to 1.5 s. `isCapturing` is cleared only after enhancement (`PhotoCapture.kt:103-104`), so the next shutter is also locked. On timeout `future.cancel(true)` cannot stop native OpenCV work; the single-thread executor (`AutoEnhancer.kt:33`) then queues the next shot behind the stale frame, potentially hitting the timeout again.
- **Better:** Run `enhanceKeyPhoto` inside `withContext(Dispatchers.Default)` (or await the future with `suspendCancellableCoroutine` on the executor) so Main never blocks. Clear `isCapturing` at decode success and treat enhancement as best-effort finishing work; optionally skip enhancement for a shot while a timed-out job is still running (deliver original immediately) instead of queueing.
- **Gain:** No main-thread stall/jank on Kirin 980; blink/spinner remains accurate; shutter-to-shutter latency no longer includes a stuck enhance.
- **HMA-L29 risk:** Verify actual enhance durations for `HD_1080` (default) and `UHD_4K`; confirm OpenCV stays single-threaded (executor already serialises) and that a late result cannot overwrite a newer shot.

### Q3. Failure state is never cleared after recovery — S / High
- **Where:** `manager/PhotoCapture.kt:86-94`, `manager/CameraManager.kt:173-186,433-462,465-500,679-692`, `ui/MCamera.kt:217-228`.
- **Now:** A failed photo sets `MCameraError.CAPTURE_FAILED`; setup/flip/zoom bind failures set `CANNOT_SETUP_CAMERA`. No success path calls `updateError(null)`: next successful capture, a successful lens-flip rollback, or a successful zoom rollback leaves the old error. `MCamera` renders `errorContent` over the preview whenever `state.error != null`, and the default card's dismiss action is `closeMCameraAction` (finishes the camera in the demo). One transient failure therefore leaves a stuck error card / "close camera" outcome even after the camera recovered.
- **Better:** Clear capture errors at the start of a new capture (and on `setCapturedMedia`/success), and clear `CANNOT_SETUP_CAMERA` after a successful rollback `rebind()`. Prefer returning a boolean / explicit result from `bindUseCases` for rollback decisions instead of comparing `_attributes.value.error != previousError`.
- **Gain:** A single failed frame or rebind no longer ejects the user from the camera; retry works naturally.
- **HMA-L29 risk:** Verify genuine errors (permission revoked, bind failure without rollback) still show the card; check both photo and motion error paths (`onError` also calls `motion.cancelCapture()`).

### Q4. Capture bitmap chain allocates up to four full-size bitmaps and never recycles intermediates — S / High
- **Where:** `manager/PhotoCapture.kt:61-68`, `manager/BitmapTransform.kt:17-38`.
- **Now:** `raw = image.toBitmap()`, `rotated = rotate(raw)` (new bitmap if rotation ≠ 0), `flipped = mirror(rotated)` (always new), `applyFilters(flipped)` (new if filters non-empty). All intermediates stay reachable until GC; `raw`/`rotated`/`flipped` are never recycled. At `UHD_4K` (3840×2880 ARGB) each bitmap is ~44 MB, so a rotated selfie with a filter can hold ~130–175 MB transiently on a 4:3 12 MP-style target. `enhanceAndDeliver` also leaves the pre-enhance bitmap alive when `enhanced !== bitmap`.
- **Better:** One-pass render: build a single `Matrix` (`postRotate` + mirror) and one `ColorMatrix` from `filters`, draw `raw` once into one output bitmap, then recycle `raw` when the output differs. Recycle the original bitmap after `AutoEnhancer` returns a new bitmap when nothing else owns it. Keep the `MotionDelivery`/`onImageCaptured` ownership rules explicit.
- **Gain:** Peak capture memory drops roughly 2–4x; less GC and lower OOM risk, especially at 4K and in Dual (two frames).
- **HMA-L29 risk:** Pixel parity must match today's output: verify rotation for all orientations, selfie mirror, and filter appearance; check `Bitmap.Config` of `image.toBitmap()` is preserved.

### Q5. Motion ring buffer is never cleared on rebind / motion-off — S / Medium-High
- **Where:** `manager/MotionSession.kt:73-85,257-260`, `motion/RollingFrameBuffer.kt:65-69`.
- **Now:** `RollingFrameBuffer.reset()` exists but is never called. `bindClock` rebuilds `mapper`/`engine` but keeps `buffer`, and `stopAll` only calls `cancelCapture()` + `stopAudio()`. Old frames/PCM (up to ~7.5 MB + ~2 MB) survive lens flips, leaving/re-entering Photo mode, and motion toggles; timestamps mapped through the new `SessionClockMapper` can let a stale pre-roll frame appear in the next capture. Memory also stays allocated while motion is off.
- **Better:** Call `buffer.reset()` under `synchronized(lock)` in `bindClock` (after `engine.cancel()`) and in `stopAll()`/when motion is disabled. Keep the existing `lastRawTsNs`/`lastNanoNs` reset in `bindClock`.
- **Gain:** Correct pre-roll after flip/rebind, deterministic generation boundaries, memory freed when motion is off.
- **HMA-L29 risk:** Lock-order check: `RollingFrameBuffer` methods are `@Synchronized` while audio thread calls them without `MotionSession.lock`; reset only while audio capture is stopped or verify no deadlock; test motion after flip and after toggle off→on.

### Q6. Dead concurrent/tier code and over-cached Dual capability detection — S-M / Medium
- **Where:** `dual/engine/CapturedFrame.kt:12,55,70-95`, `dual/engine/DualCaptureEngine.kt:15-20,35-59`, `dual/DualPhotoManager.kt:17,53,135,381`, `dual/ui/DualPhotoScreen.kt:68,402,480`, `manager/CameraSelectors.kt:98-118`, `dual/DualCapability.kt:32-137`, `test/.../DualPhotoTest.kt:132-168`.
- **Now:** The concurrent tier was removed in the spec (`docs/dual_photo.md:13-15`) but code still carries `DualTier.CONCURRENT`, `DualCaptureOutcome.deltaMs`/`deltaTrusted`/`deltaApproximate`/`shouldWarnDelta` (prod-unused), `tier` on the engine/UI state, a sequential placeholder branch keyed on tier, unused `tier1ImageResolutionSelector`, a fixed pool of 2 threads for a single-camera engine (`DualPhotoManager.kt:135`), and stale "tier 1 / tier 2" comments. `DualCapabilityDetector` persists `"unsupported"` in SharedPreferences even though detection is only "is there a front and a back camera" from `cameraIdList`; a cached `Unsupported` from a transient state can outlive the condition.
- **Better:** Delete `CONCURRENT` and all delta members + their tests; drop `tier` from `DualCaptureEngine`, `DualUiState.Ready`, and `DualPhotoScreen`; make the executor single-thread. Collapse `DualCapability` to the tiny pure `decideSequential` check backed by one `cameraIdList` read (no prefs/cache/encode/decode) or keep the cache only if a probe is reintroduced. Remove `tier1*` selector.
- **Gain:** ~200 lines removed, no SharedPreferences I/O, no stale branch/comments, one obvious Dual path; unit tests focus on behaviour that exists.
- **HMA-L29 risk:** None functionally (device uses sequential only); confirm `Unsupported` correctly recovers when CAMERA permission is later granted, and update `DualPhotoTest`.

### Q7. Mode selector auto-scroll contradicts docs and is unnecessary for 3 modes — S / Medium
- **Where:** `ui/components/CameraControls.kt:44-90` (auto-scroll at `:66-68`), `docs/dual_photo.md:26`, `docs/mode_selector_and_zoom.md:42`.
- **Now:** `LaunchedEffect(selected, modes) { state.animateScrollToItem(index) }` re-centres the selected mode, but `docs/dual_photo.md:26` says auto-scroll was deliberately removed so the bar never moves, while `docs/mode_selector_and_zoom.md:42` (FR-001) still requires centring. Three 64 dp items already fit the ~348 dp bar, so the animation visibly slides the row for no gain.
- **Better:** Pick one contract and make code/docs match. Given 3 modes and the doc note, remove the auto-scroll (and `BoxWithConstraints` centring padding) or keep a horizontally scrollable `Row` only for extreme font scale; if FR-001 is authoritative, update the other doc. A plain centred `Row` is simpler than `LazyRow` + `LaunchedEffect`.
- **Gain:** No bar movement when switching Photo/Video/Dual; fewer layout nodes; no doc/code conflict.
- **HMA-L29 risk:** Check largest font size / 360 dp width does not clip "Photo / Video / Dual"; verify accessibility labels unchanged.

### Q8. Dual preview forces TextureView (`COMPATIBLE`) with no filter benefit — S / Medium
- **Where:** `dual/ui/DualPhotoScreen.kt:371` (used by `PreviewSurfaceView` around `:360-389`).
- **Now:** Dual's `PreviewView` sets `ImplementationMode.COMPATIBLE` (TextureView), which exists only to allow `RenderEffect` preview filters on API 31+. Dual never applies preview filters, so it pays TextureView's extra copy/latency/power for nothing.
- **Better:** Use `PreviewView.ImplementationMode.PERFORMANCE` (SurfaceView) for Dual panels; consider doing the same for the single preview on API < 31 (see Q9), keeping COMPATIBLE only where a RenderEffect is actually applied.
- **Gain:** Lower preview latency/power and fewer TextureView quirks (black frames, sync issues) on Huawei.
- **HMA-L29 risk:** Verify preview still fills/crops identically, mirror via `graphicsLayer` still flips the view, and no black preview appears on either Panel after bind/swap.

### Q9. Preview filter recomputed every update; filters are invisible on API 29 — S / Medium
- **Where:** `ui/components/CameraPreview.kt:69-78,168-178`.
- **Now:** `AndroidView.update` calls `applyPreviewFilter` on every attributes change (capture pulse, zoom, recording tick), allocating a new `ColorMatrix` + `RenderEffect` each time. On API < 31 the function returns immediately at `:169`, yet `COMPATIBLE` is still forced, and stills get filters in `PhotoCapture` while preview never shows them — a WYSIWYG mismatch on the target device.
- **Better:** Remember/cache the `RenderEffect` keyed on `state.cameraFilters` and skip `setRenderEffect` when unchanged. Define the API 29 behavior explicitly: either disable preview-filter expectation in UI/docs, or hide filter controls on devices that cannot preview them (or accept the mismatch and remove COMPATIBLE on API < 31 for Performance mode).
- **Gain:** Removes per-update allocations and repeated effect binding; eliminates misleading "filter selected but preview unchanged" behavior.
- **HMA-L29 risk:** Filters only ever appear in captured photos on API 29 today; confirm whether product wants preview filters (would need a GL/Canvas path — not worth it for one device) before changing UI.

### Q10. Demo retains full-resolution capture bitmap as thumbnail — S / Medium
- **Where:** `app/src/main/java/com/mijick/camera/sample/MainActivity.kt:45,71,75-93,111,155-230`.
- **Now:** After save, `lastThumbnail.value = bitmap.asImageBitmap()` keeps the full capture bitmap (e.g. ~6 MB at HD_1080, ~44 MB at UHD_4K) referenced until the next capture; `saveImage` never recycles it. The bitmap is also still owned by the library contract, so the demo can't blindly recycle during capture, but once saved and replaced it is garbage for an unbounded time.
- **Better:** Downscale to 256–512 px on the IO thread before publishing the thumbnail (`Bitmap.createScaledBitmap`), or drop `lastThumbnail` and rely on the gallery cover (`rememberGalleryBitmap`, already used by `DefaultCameraScreen.kt:66`). Optionally recycle the capture bitmap after save on the IO thread when the host is the final owner.
- **Gain:** Stops holding 6–44 MB across recompositions and collisions with gallery thumbnail budgets; less memory pressure on Kirin 980.
- **HMA-L29 risk:** None visual at thumbnail size; verify both single and motion paths save the JPEG before any recycle, and that returning from gallery shows the updated cover.

### Q11. Gallery viewer hold-to-play restarts on recomposition; video autoplay race — S / Medium
- **Where:** `ui/screens/gallery/GalleryViewerScreen.kt:318, 427-445`, call site `:139-140`.
- **Now:** (a) `pointerInput(media.id, onHoldStart, onHoldEnd)` includes lambdas recreated by callers every recomposition (e.g. chrome/prepared/active changes), restarting the gesture coroutine mid-hold; cancellation runs the `finally { onHoldEnd() }`, dropping playback. (b) `DisposableEffect(media.id)` registers `setOnPreparedListener` that captures the initial `active`; if the page becomes active before `prepared` (common when swiping after prep), `LaunchedEffect(active)` at `:446-455` returns early (`!prepared`), and when prepare completes the listener still sees stale `active=false` → video stays paused.
- **Better:** Use `rememberUpdatedState` for the hold callbacks and key `pointerInput(media.id)` only; read the updated `active` inside the prepared listener (or drive start/pause from `LaunchedEffect(active, prepared)`).
- **Gain:** Reliable hold-to-play for motion pairs and autoplay for videos after pager swipes; fewer coroutine restarts.
- **HMA-L29 risk:** Verify swipe-to-video autoplay, pause on swipe away, and hold-to-play audio with the platform `VideoView`; check no double-start side effect.

### Q12. Video thumbnails decode full frames before scaling — S / Medium
- **Where:** `manager/GalleryThumbnails.kt:85-107` (`getFrameAtTime` at `:90`).
- **Now:** `getFrameAtTime(0)` returns a full-resolution frame (e.g. 4K ≈ 33 MB) and then `createScaledBitmap` allocates another bitmap; the original is only recycled after scaling. Fast scrolling a video-heavy gallery churns large allocations.
- **Better:** On API 27+ (target is 29) use `MediaMetadataRetriever.getScaledFrameAtTime(0, OPTION_CLOSEST_SYNC, w, h)` computed from the requested `targetPx`/metadata aspect, with the current path as fallback for failures.
- **Gain:** Transient memory drops by roughly the scale² factor; smoother gallery scroll and less GC.
- **HMA-L29 risk:** Verify Huawei returns a correct non-stretched frame and honours landscape portrait rotation; keep fallback when the scaled call returns null/throws.

### Q13. Per-call formatter allocation in viewer (and grouping) — S / Low
- **Where:** `ui/screens/gallery/GalleryViewerScreen.kt:686-691`, `core/GalleryModels.kt:105-127`.
- **Now:** `formatViewerDate` constructs a new `SimpleDateFormat` on every call; `GalleryGrouping` constructs two per group. The gallery doc already prescribes cached month formatters (`docs/gallery.md:292-293,456`).
- **Better:** Keep one cached formatter per pattern (viewer: remembered/val; grouping: create once per group call as lines 125-126 already do, or hoist to a locale keyed cache). Ensure main-thread-only use or synchronize.
- **Gain:** Small allocation win on viewer open/scroll; matches documented pattern.
- **HMA-L29 risk:** None; locale changes need a cache key check.

---

## High-value improvements

### H1. Camera bind lifecycle has no cancellation/generation guard — M / High
- **Where:** `manager/CameraManager.kt:156-186,197-202,221-280`, `ui/MCamera.kt:117-135`, `manager/GalleryManager.kt:80-95`.
- **Now:** `setup()` suspends on `awaitProvider`; `cancel()` clears `provider` but does not cancel an in-flight setup. `resumeSession()` (called by `GalleryManager.close()`) launches `setup` in `viewModelScope`. Entering Dual calls `manager.cancel()` while that setup may resume and bind on the same `ProcessCameraProvider` that `DualPhotoManager.setup` is about to use → Dual can fail to bind (`Unsupported`) or the single session steals the provider. Also `setOutputType(DUAL)` with motion enabled triggers a wasted rebind right before `cancel()`.
- **Better:** Track `setupJob` in `CameraManager`; cancel it in `cancel()` and before a new setup; after `awaitProvider` check `isActive` and a bind generation before assigning/binding. In `setOutputType`, skip `rebind()` when target is `DUAL`; make MCamera's mode hand-off one sequential suspend transition (cancel/await → release → setup).
- **Gain:** Deterministic Photo↔Dual transitions and gallery close→Dual; no provider contention, fewer black frames/failed Dual entries.
- **HMA-L29 risk:** High relevance because Dual rebinds the single camera sequentially; test rapid Photo/Video/Dual taps and gallery-open/close→Dual, plus rotation during a bind.

### H2. Dual rebinds are fire-and-forget; swap/toggle/capture can interleave — M / High
- **Where:** `dual/DualPhotoManager.kt:188-199,321-337,352-357,412-540`.
- **Now:** `swapCameras()` launches a new `moveMainPanel` coroutine per tap with no job tracking; `setCaptureMode` launches one when dropping a half-finished sequence; capture paths also call `moveMainPanel` inside `captureJob`. Rapid taps overlap `bindMain` rebinds and capture can begin while a rebind is still in flight (`awaitingSecond` is already false after `recyclePending`), so `mainIsFront`/surface bindings and the composed main/PiP order can race.
- **Better:** Serialise all panel rebinds with a single `panelJob`/`Mutex` (`panelJob?.cancel(); panelJob = launch { moveMainPanel(target) }`) and expose a busy/`isFlipping`-like state that makes `capture()` and repeat swaps no-ops while a rebind runs. Cancel/await on `release()`.
- **Gain:** No black-frame stutter, no wrong slot order in saved dual images, no bind exceptions under fast input.
- **HMA-L29 risk:** Sequential rebind latency is noticeable; verify taps during transition are ignored (not queued) and that cancel during rebind unbinds cleanly.

### H3. `tryEmit` can silently drop captures and leak the bitmap — M / High
- **Where:** `dual/DualPhotoManager.kt:94,100,537`, `manager/PhotoCapture.kt:122,162`, `manager/CameraManager.kt:79`, `ui/MCamera.kt:140-160`.
- **Now:** `_captures` has `replay = 0, extraBufferCapacity = 1`; `motionDeliveries` uses capacity 8; all emission uses `tryEmit` and ignores the Boolean. Collectors live in composition (`LaunchedEffect`), so a Dual shot completing during rotation/Activity recreation, or a motion sidecar finishing up to 1.5 s later after the user left, is dropped with no log. On drop, `combined` is never delivered and never recycled (ownership was transferred to the receiver at `DualPhotoManager.kt:537`).
- **Better:** Use a delivery channel owned by the manager (`Channel<Bitmap>(capacity = 1)` or `SharedFlow(replay = 1, onBufferOverflow = DROP_OLDEST)` with explicit consumption/reset), or flush pending results when a lifecycle-aware collector attaches (`repeatOnLifecycle`); check `tryEmit`/`trySend` results, log, and recycle undelivered bitmaps. Apply the same pattern to motion photo/video deliveries.
- **Gain:** No lost photos/sidecars on rotation/background; no leaked bitmap on drop; host can rely on one-delivery-per-shot.
- **HMA-L29 risk:** Replay can double-save if consumption is not marked; define bitmap ownership/recycle explicitly and test capture-then-rotate and home→return for motion pairs.

### H4. Dead, no-op controls/config for HMA-L29 — M / Medium-High
- **Where:** `manager/Camera2Controls.kt:35-37,75-115` (HDR API guard at `:113`), `core/CameraManagerAttributes.kt:22-24`, `manager/CameraManager.kt:667-693`, `ui/MCameraConfig.kt:74-77`, `camera_profile_hma_l29.md` ("Surprises" 1, 6, 7).
- **Now:** HDR (`setHdr`) is a no-op below API 33; manual exposure/sensitivity writes `SENSOR_*` keys although no camera advertises `MANUAL_SENSOR` (silently rejected); 60 fps has no photo-AE range; yet HDR, exposure and frameRate are first-class config/state/request surfaces with tests (`CameraLogicTest.kt:124-126`, `ExposureRequestTest.kt`). Setting HDR ON or custom exposure can appear to succeed with no effect.
- **Better:** Introduce a small device profile for HMA-L29 and remove/gate unsupported surfaces: drop `hdrMode` + `setHdr`, drop or explicitly label manual exposure (keep AE compensation, which is standard `CONTROL_AE_EXPOSURE_COMPENSATION`), constrain frame rate to advertised ranges only. Keep zoom/flash/filters/motion/dual. Update tests and docs accordingly.
- **Gain:** Removes no-op UI and ~100 lines of Multi-device machinery + config fields; users no longer hit silent quality no-ops.
- **HMA-L29 risk:** Confirm with a test shot that manual exposure truly does not stick before deleting it (profile gap #2); do not remove AE compensation; verify any settings-sheet entries removed leave a clean layout.

### H5. God files: extract pure lens/state logic and retire stale spec comments — M / Medium
- **Where:** `manager/CameraManager.kt` (805 lines; lens enumeration `:543-604`, controls `:638-698`), `dual/DualPhotoManager.kt` (611 lines), `dual/ui/DualPhotoScreen.kt` (639 lines), `dual/engine/CapturedFrame.kt:1-40`, `dual/engine/DualCaptureEngine.kt:13-25`, `docs/dual_photo.md` (§4–§7, §9–§11 obsolete per its own status note at `:9-11`).
- **Now:** `CameraManager` mixes CameraX lifecycle, Camera2 characteristics parsing, zoom/lens selection math, capture, video, motion glue and state. `collectLenses`/`chooseLens`/`refreshZoomPresets` combine Android lookups with collapse rules that are only testable through `CameraLogicTest`. Comments/interfaces still describe two Dual tiers. `docs/dual_photo.md` keeps obsolete designs that already caused code drift.
- **Better:** Extract pure `LensCatalog.build(entries)` (id, focal, isDefault, supportsPhoto) + `chooseLens` + `relativeFactor` collapse into a device-free object; keep `CameraManager` as thin Camera2 adapter. Similarly keep Dual decision logic in a pure object and leave `DualPhotoManager` as state machine + thin CameraX binding. Delete obsolete doc sections (or mark clearly) and update stale comments. Don't add a DI framework.
- **Gain:** Lens rules get fast JVM tests without Robolectric/device; smaller files; less doc/code contradiction.
- **HMA-L29 risk:** Preserve `supportsPhotoCapture` (≥1920×1080 JPEG) and cam-4→1x collapse behaviour; unit-test the extracted catalog with the profile's five cameras.

### H6. Whole-screen recomposition on recording ticks and capture pulses — M / Medium
- **Where:** `ui/screens/DefaultCameraScreen.kt:72-86,97-104`, `manager/VideoRecorder.kt:96-105`, `ui/components/CameraControls.kt:76-82`, `dual/ui/DualPhotoScreen.kt:420-421`.
- **Now:** `remember(state) { state.toChromeModel() }` is keyed on the entire `CameraManagerAttributes`. `recordingTimeSeconds` changes every second during video, so the full chrome model and top/bottom bars recompose each second; every capture pulse/zoom frame also rebuilds the model. In `DualPhotoScreen`'s `SelfiePip`, `originX/originY` read `drag.value` during composition (`:420-421`), so every drag event recomposes the panel instead of only offsetting.
- **Better:** Derive the chrome model from only the fields the bars read (e.g. `derivedStateOf` or explicit parameters), render the recording timer in a leaf composable that reads only seconds, keep `capturePulse` out of bar inputs. In `SelfiePip`, read `drag.value` inside the `offset { }` lambda.
- **Gain:** Steadier preview frame timing and fewer allocations while recording, zooming and dragging the PiP.
- **HMA-L29 risk:** Verify timer display, mode/zoom/flash indicators still update promptly; check drag offset remains clamped identically.

### H7. Demo persistence swallows save failures and keeps UI state in callbacks — M / Medium
- **Where:** `app/.../MainActivity.kt:45,75-130,155-230`, `ui/MCamera.kt:231-249`.
- **Now:** `onImageCaptured` runs `saveScope.launch { val saved = saveImage(bitmap); ... controller.refreshGallery(); controller.reopenCameraScreen() }`. `saveImage`/`saveVideo` return Boolean and only `Log.e` on failure, so a failed MediaStore insert/compress silently loses the photo from the user's point of view. `reopenCameraScreen()` runs regardless of result; callbacks mutate `lastThumbnail` state and drive navigation.
- **Better:** In the sample, surface failure (snackbar/error state with retry) via a small host state holder or saved-media callback; keep save result and navigation logic separate from thumbnail state. The library contract (host owns persistence) can stay.
- **Gain:** Reference app demonstrates correct failure UX; users see a save failure instead of thinking the photo vanished.
- **HMA-L29 risk:** Verify failure path (fill storage / revoke write) shows feedback and does not crash; confirm success path timing unchanged.

---

## Nice-to-have / Skip for now

- **N1. Gallery selection recomposes all visible tiles (S / Low):** `DefaultGalleryScreen.kt:383-412,450` passes the whole `selection: Set<String>` and evaluates `media.id in selection` per tile, so toggling one item recomposes every visible tile in multi-select. Use per-tile selected state or a stable predicate reading `rememberUpdatedState(selection)`; worthwhile only if multi-select feels heavy on device.
- **N2. Motion analysis per-frame bitmap + JPEG re-compress (M-L / Low unless measured):** `MotionSession.kt:133-165` calls `image.toBitmap()` (~2.8 MB at 960×720) and JPEG-compresses every accepted frame on a single thread. This is deliberate per `docs/motion_snapshot.md` and the buffer is bounded. Evaluating `ImageAnalysis` JPEG output to avoid bitmap+re-encode, or lowering analysis resolution, is a design change — measure GC/thermal on HMA-L29 first.
- **N3. Motion hold-to-play audio focus (S / Low):** `GalleryViewerScreen.kt:575-628` plays motion sidecars via `MediaPlayer` without `AudioFocusEffect` (only `VideoViewerPage` requests focus at `:653-682`), so holding a motion photo mixes with music. Wrap the overlay with the same focus effect while visible.
- **N4. Dual output is capped at 2048 px long edge (decision, not bug):** `DualPhotoManager.kt:567-585` downsamples both frames to `COMPOSE_MAX_LONG_EDGE = 2048`, so Dual output is ~3–4 MP while single photos can be 4:3 1080/UHD. Documented in `docs/dual_photo.md` §8.1. Decide whether to raise it (memory-verify on HMA-L29) or tell users; don't raise blindly.
- **N5. Thumbnail cache never evicts deleted/source-changed items (S / Low):** `GalleryThumbnails.kt` LRU caches by `id@size`; removed items stay until LRU pressure. Bounded and self-healing — skip unless memory profiling shows a problem.
- **N6. Docs drift (S / Low):** `camera_profile_hma_l29.md` says per-shot `TotalCaptureResult` is unreachable, but `CameraManager.kt:101-111,411-421` now captures `CaptureResult` and snapshots it in `shotMeta()`; `docs/dual_photo.md` still carries obsolete concurrent/partial-flow sections. Update as part of H5/H4 to prevent future wrong assumptions.
- **Skip for now (explicitly not recommended):** adding Hilt/Koin/Clean Architecture layers, replacing CameraX with raw Camera2, adding Coil/ExoPlayer, unifying `FileDirectoryMediaSource` and `MediaStoreMediaSource` (the host needs both), or rewriting `CameraScreen`/Dual UI in Views. The current extension-function + ViewModel + pure-helper pattern fits this single-device app; every suggestion above is a local change that earns its keep on HMA-L29.
