# UI/UX & polish audit — Apple-Camera direction (read-only)

Scope: Photo / Video / Dual camera, Settings sheet, Gallery grid, Gallery viewer.
Target: Huawei Mate 20 `HMA-L29`, 1080×2244, API 29, density unverified (layout math below assumes ~2.75–3.0).
Rules: no code touched, no new libraries, no API 31+ `RenderEffect` blur (alpha scrims only).

Impact = visual/UX gain. Effort = files touched + regression risk. `S` < 1 h, `M` < half day, `L` refactor.

---

## 0. Cross-screen baseline (do these first)

### T1 — Design tokens (one file, then use everywhere) · Impact H / Effort S

Everything below is currently scattered as magic numbers: `12/20.dp` gutters, `4/12/16/20/24/50` radii, `9–20.sp` type, two names for the same colour.

Proposed `theme/MijickTokens.kt` (values chosen to match the existing extracted iOS palette — no colour re-derivation):

| Token | Value | Used by |
|---|---|---|
| `space.xs/s/md/lg/xl` | 4 / 8 / 12 / 16 / 24 dp | chrome gutters, row padding, sheet padding |
| `space.chromeEdge` | 16 dp top bar, 28 dp bottom bar | `CameraChrome.kt:135,274` |
| `radius.badge` | 4 dp | duration/motion badges (`DefaultGalleryScreen.kt:499,512`) |
| `radius.media` | 10 dp | gallery tile corner, gallery thumb (`Buttons.kt:211`), PiP (`DualPhotoScreen.kt:421`) |
| `radius.card` | 16 dp | error card, dual preview panel |
| `radius.sheet` | 20 dp top only | `SettingsSheet.kt:53` |
| `radius.pill` | `50%` (keep, but replace bare `RoundedCornerShape(50)` magic with `CircleShape`/`PillShape`) | 7 call sites |
| `icon.top` | 18 dp glyph in a **48 dp** hit box | `Buttons.kt:77,99` |
| `icon.bottom` | 24 dp glyph in 52 dp | `Buttons.kt:123,145` |
| `icon.glyph` | 22 dp | gallery placeholder (`Buttons.kt:242`) |
| `type.caption` | 11/15 Regular | badges, section labels |
| `type.meta` | 12/16 Regular | zoom labels, scrubber times |
| `type.control` | 14/18 **Medium** | mode row (`CameraControls.kt:111`) |
| `type.body` | 15/20 Regular | settings rows (`SettingsSheet.kt:133`) |
| `type.section` | 17/22 SemiBold | month header (`DefaultGalleryScreen.kt:428`) |
| `type.title` | 20/24 SemiBold | screen titles, recording timer |
| `surface` / `elevated` | `#050505` / `#202020` | unchanged (`MijickColors.kt:10,13`) |
| `scrim.strong` / `scrim.soft` | black @70% / @40% | top bars, progress overlay |
| `ink` / `ink2` / `ink3` | `#F1EFEF` / `#C6C6C8` / `#A8A8AB` | unchanged |
| `accent.on` | `#F3CA40` yellow | active/on state only |
| `destructive` | `#BC363A` | delete only |
| `hairline` | white @12% | list dividers, PiP border (`DualPhotoScreen.kt:439` hardcodes `0x66FFFFFF` = 40%) |

Motion tokens: press = `spring(dampingRatio .7, stiffness 900)` → scale 0.96; colour/label change = `tween 180 ms`; chrome show/hide = `tween 200 ms` fade + 8 dp slide.

### T2 — Kill the blue-purple Material default (biggest single visual win) · Impact H / Effort S

- **Now:** `MijickCameraTheme.kt:18` sets `primary = TextBrand #8A90DF`. Every default M3 button inherits it, so gallery actions render **blue-purple in a yellow/black app**:
  `DefaultGalleryScreen.kt:336-342` (Select/Cancel), `:569-592` (Share), `:653-660` (filled "Allow access" button — purple block), `:257-259` (Delete dialog "Cancel"), `DefaultErrorCard.kt:94` ("Open settings"), `:100-105` ("Close").
- **Do:** `primary = MijickColors.BackgroundInverted` (neutral white text buttons; permission CTA becomes white-on-black like iOS) and `secondary = BackgroundYellow` for active states. Pass explicit `TextButtonDefaults.textButtonColors(contentColor = …)` in the gallery so intent stays explicit. Keep `error = #BC363A` for destructive only.
- **Verify:** API 29 — M3 filled `Button` contrast (white bg / `#050505` text) and the delete dialog on EMUI.

### T3 — Replace hardcoded system-bar padding with insets · Impact H / Effort S

- **Now:** `CameraChrome.kt:127-130` hardcodes 40 dp (portrait) / 20 dp status padding; `:274` hardcodes 44 dp bottom. The gallery already does it right: `DefaultGalleryScreen.kt:165` (`statusBarsPadding()`), `:566` (`navigationBarsPadding()`). The demo calls `enableEdgeToEdge()` (`MainActivity.kt:54`), so content *does* draw behind the bars — but the real inset is device-specific, not 40/44.
- **Do:** camera top bar → `.statusBarsPadding()` + fixed 8 dp; bottom bar → `.navigationBarsPadding()` + fixed 24 dp. Same helper for `DefaultCapturedMediaScreen.kt:74` (12 dp bottom padding puts retake/accept under the nav bar).
- **Verify:** 3-button nav vs gesture nav on EMUI 10 — shutter and gallery thumb must clear the bar in both.

### T4 — Touch targets below the project's own spec · Impact H / Effort S

- **Now:** `Buttons.kt:77` top buttons are **32 dp**, mode items 64×36 (`CameraControls.kt:71`), zoom pills 30–34 dp (`:194`), Dual pill cells **22 dp** (`DualPhotoScreen.kt:589`). `docs/gallery.md` §6 acceptance requires 48 dp targets; Apple HIG requires 44 dp.
- **Do:** keep the visual circle at 32 dp, grow the `IconButton` hit box to 48 dp (`Modifier.size(48.dp)` with the 32 dp box centred). Mode row: keep 36 dp visual, add 4 dp vertical hit padding. Dual pill: cells → 28 dp tall inside a 34 dp pill.
- **Verify:** TalkBack order unchanged; enlarged hit boxes must not overlap neighbours (settings vs leading pill spacing is 12 dp — `CameraChrome.kt:147`).

### T5 — Haptics: zero feedback anywhere · Impact M / Effort S

- **Now:** no `performHapticFeedback` / `Vibrator` in the tree (grep: none). Every tap is silent, so shutter, mode change and zoom feel inert compared to the system camera.
- **Do:** one helper (`ui/components/Haptics.kt`) using `LocalView.current.performHapticFeedback(...)` — no `VIBRATE` permission, works on API 29:
  shutter → `LONG_PRESS`; mode switch / zoom preset / select / switch toggle → `CLOCK_TICK`; sheet open → `CONTEXT_CLICK`.
  **Avoid** `HapticFeedbackConstants.CONFIRM` / `SEGMENT_TICK` (API 30+).
- **Verify:** EMUI 10 respects `performHapticFeedback` for these constants; if a device is silent, fall back to `Vibrator.vibrate(10 ms)` behind a capability check.

---

## 1. Camera / Dual

### C1 — Photo mode shows two controls for one LED · Impact H / Effort S

- **Now:** `CameraChrome.kt:78` sets `hasLight = isFlashAvailable`, so in Photo mode the top bar renders **Torch** (`:166-179`) *and* **Flash** (`:205-231`) at the same time — both drive the same LED (`CameraManager.setLightMode` vs `setFlashMode`). Four top-bar buttons in Photo: settings, light, motion, flash.
- **Do:** show Torch only in Video mode (`outputType == VIDEO`), keep Flash for Photo/Dual. Photo top bar becomes settings · flash · motion — matches Apple's chrome density and removes the "why are there two torch buttons?" confusion. Motion stays on chrome (Apple keeps Live Photo there).
- **Verify:** torch still reachable while recording (it is currently hidden by `:144` — see C2); `hasLight` still true for hosts that disable flash.

### C2 — Recording strips the whole top bar and loses the torch · Impact H / Effort S

- **Now:** `CameraChrome.kt:137-144` swaps *all* top-bar content for a lone timer while `isRecording`. Torch, flash and settings vanish; no red REC indicator; flip stays visible (`:350-359`) but torch does not. Timer is plain 20 sp Medium with proportional digits (`:245-251`).
- **Do:** keep the trailing row during recording (torch + flash are exactly what you need mid-clip), lead with a 8 dp red dot (`MijickColors.BackgroundRed`) + timer in `type.title` with `fontFeatureSettings = "tnum"` (tabular digits stop the width jitter). Settings can stay hidden.
- **Verify:** torch toggle during an active `VideoCapture` on CameraX/API 29; timer must not push the dot (tabular digits).

### C3 — Asymmetric top-bar gutters + magic layout offsets · Impact H / Effort S

- **Now:** `CameraChrome.kt:135` pads `start = 12.dp, end = 20.dp` → settings icon sits 12 dp from the left edge, flash sits 20 dp from the right: a visible 8 dp misalignment. Bottom bar uses 32/32 (`:274`). Zoom+mode stack is pinned with `offset(y = (-104).dp)` (`:284`) and a fixed 44 dp slot (`:287-291`).
- **Do:** symmetric chrome gutters from the token (16 dp top / 28 dp bottom). Replace the `-104` offset with a `Column` anchored above the shutter row (measure once, no magic number) while keeping the reserved zoom slot so the mode row never jumps (that part is correct and documented).
- **Verify:** at 2.75–3.0 density the zoom capsule lands ~20–46 dp **over the bottom edge of the 4:3 preview**. That is Apple-like, but the capsule is only `backgroundPrimary50` (`:186`) — over a bright scene it will wash out. Either raise it to ~65% black or move the whole stack below the preview; check on device.

### C4 — Torch/flash state colour is inconsistent · Impact M / Effort S

- **Now:** Torch and Motion tint yellow when on (`CameraChrome.kt:170-174`, `:195-199`), Flash never does — `:226` is always `backgroundInverted`, state is carried only by the glyph swap.
- **Do:** `iconTint = if (flashMode == ON) colors.backgroundInverted else …` → yellow for **ON**, white for AUTO/OFF (matches iOS). One rule, one place.
- **Verify:** `mijick_icon_flash_auto/off` are white PNGs — yellow tint via `ColorFilter.tint` must not double-multiply (tint replaces alpha, fine, but check the PNG is a pure-white mask).

### C5 — Press feedback is instant, cells have none · Impact M / Effort S

- **Now:** `Buttons.kt:51-54` returns a raw `0.96f` with no animation → the 0.96 scale snaps on press and snaps back. Mode and zoom cells pass `indication = null` (`CameraControls.kt:104`, `:201`) so they give **no press feedback at all**.
- **Do:** animate the scale with `animateFloatAsState(spring(dampingRatio .7f, stiffness 900f))`; for the no-indication cells add the same press scale (or a 12% white wash) instead of a ripple — keeps the camera's flat look but makes taps feel alive.
- **Verify:** `graphicsLayer` scale on a `clip`ped circle does not clip the glyph (it does not — scale is applied before draw, but confirm on device).

### C6 — Zoom control: size jitter and slider overflow · Impact M / Effort M

- **Now:** active pill is 34 dp, inactive 30 dp (`CameraControls.kt:194`) → the row reflows on every selection; active label is 12 sp SemiBold vs 11 sp (`:216-217`). The long-press slider (`:149-179`, ~84 dp tall with its label) is drawn **inside a fixed 44 dp box** (`CameraChrome.kt:287-291`), so it overflows ~20 dp up and down and crowds the mode row.
- **Do:** constant 34 dp pills; selected state = `accent.on` label + a 14% white fill (keeps the "white vs gray" legibility required by `docs/mode_selector_and_zoom.md` FR-002 while adopting the yellow accent); animate the pill diameter with `animateDpAsState` instead of switching discrete sizes. Give the zoom slot an animated height (44 → 88 dp) so the slider has a home and the mode row slides down smoothly instead of being overlapped.
- **Verify:** `docs/mode_selector_and_zoom.md` FR-002 / §1.2 say "selected white, inactive gray" — a yellow accent is a **spec change**, update the doc in the same commit. Also verify the mode row does not clip at font scale 1.3 (existing `EXTREME_FONT_SCALE` path, `:61,123`).

### C7 — No motion between modes; Dual viewfinder style differs · Impact M / Effort M

- **Now:** mode change is a colour tween only (`CameraControls.kt:75-79`); the underlying session rebind freezes the preview with no transition. Dual's preview is clipped to 16 dp with an 8 dp `#202020` matte around it (`DualPhotoScreen.kt:265`, `:317`) while Photo/Video preview is square, full-bleed, no frame.
- **Do:** (a) one shared `AnimatedVisibility`/fade on the preview for mode hand-off; (b) pick one viewfinder treatment — either both framed or both full-bleed. Recommendation: drop the 8 dp matte and the 16 dp radius in Dual so all three modes frame identically; keep the PiP at `radius.media`.
- **Verify:** removing `padding(8.dp)` from `PreviewPanel` must not change `DualGeometry.pipRect` math (it takes the panel bounds — bounds change, composed output must still match: check `DualGeometry` callers).

### C8 — Dual micro-typography and hardcoded colours · Impact L / Effort S

- **Now:** placeholder text 9 sp (`DualPhotoScreen.kt:506`), AUTO/MANUAL cells 10 sp / 22 dp tall (`:589,:598`), `StatusHint` hardcodes `Color(0x99000000)` (`:535`), PiP border hardcodes `Color(0x66FFFFFF)` (`:439`).
- **Do:** raise placeholder and pill labels to `type.caption` 11 sp, cells to 28 dp; move both hardcoded colours into the token table (`scrim.strong`, `hairline`).
- **Verify:** the 28 dp pill still fits next to the settings button at 12 dp spacing (`CameraChrome.kt:147`) on a 360 dp-wide screen.

### C9 — Two different "blocked/error" languages · Impact L / Effort M

- **Now:** Photo errors render a centred card with 20 dp radius, Bold 20 title, purple CTA (`DefaultErrorCard.kt:64,72,94`); Dual renders `BlockedState` with 32 dp padding and plain `TextButton`s (`DualPhotoScreen.kt:609-647`); gallery has a third (`DefaultGalleryScreen.kt:626-682`).
- **Do:** one `MijickBlockedState(title, body, primary, secondary)` used by all three, `type.title` SemiBold, token padding, one button style.
- **Verify:** TalkBack announces the same actions in the same order after the merge.

### C10 — Housekeeping (low, but free) · Impact L / Effort S

- Two names for one colour: `MaterialTheme.colorScheme.onBackground` vs `colors.backgroundInverted` (`CameraChrome.kt:247`, `DefaultGalleryScreen.kt:328`, `GalleryViewerScreen.kt:253`) — both `#F1EFEF`. Standardise on the Mijick token.
- Unused assets shipped in the AAR: `mijick_icon_grid_on/off`, `flip_on/off`, `photo`, `video` (grep shows no references) — grid/flash now live in Settings/sheet logic.
- Icon mix: 14 raster PNGs (xxxhdpi only) + 5 vectors — check optical weight side by side on device; the PNGs are 96 px sources rendered at 16–26 dp, so they will read slightly softer than the vector settings gear.
- `Buttons.kt:256` `MijickCloseButton` is dead code.
- No exit affordance / `BackHandler` on the camera screen (`DefaultCameraScreen.kt`) — host decision (`closeMCameraAction` exists but nothing calls it). Flagging only.

---

## 2. Settings sheet

### S1 — Sheet is oversized and ungrouped for two toggles · Impact M / Effort S

- **Now:** `SettingsSheet.kt:53` radius 24 dp (token says 20), title 18 sp SemiBold (`:72`) while every other screen title is 20 sp, rows are bare with no separators (`:79-91`), bottom padding 32 dp (`:67`), and on a 816 dp-tall screen two rows float in a large `#202020` slab.
- **Do:** radius → token; title → `type.title` 20/24 SemiBold (or `type.section` if you want it quieter); insert a `hairline` divider inset 16 dp between rows (iOS grouped-list look); tighten bottom padding to 24 dp. Keep `skipPartiallyExpanded = true` (`:44`) so it opens at content height.
- **Verify:** M3 `ModalBottomSheet` drag-to-dismiss + scrim tap both work on API 29 with `containerColor = #202020`; drag handle (`:54-62`) should be `hairline` colour, not `textTertiary`.

### S2 — Switch renders an invisible checkmark · Impact L / Effort S

- **Now:** `SettingsSheet.kt:147-153` sets `checkedThumbColor = backgroundPrimary #050505`; M3 draws a default check icon tinted `checkedCheckmarkColor` (defaults to `onPrimary = #050505`) → black check on black thumb, i.e. nothing, but the node and recomposition still exist.
- **Do:** pass `checkedIcon = null` for the iOS look, add the `CLOCK_TICK` haptic from T5 on change.
- **Verify:** M3 version in BOM `2026.08.00` still exposes `checkedIcon` (it has since 1.1).

### S3 — Nothing else belongs here yet (deliberate) · Impact L / Effort S

Grid and Mirror are already the right contents (`SettingsSheet.kt:76-92`). Do **not** move Flash/Motion in — they are shot-critical and belong on chrome. If the sheet ever feels thin, the next candidates are host-provided, not library, options.

---

## 3. Gallery

### G1 — Scroll position resets when you return from the viewer · Impact H / Effort S

- **Now:** `DefaultGalleryScreen.kt:148-159` early-returns into `GalleryViewerScreen` before the grid `Column` composes, and the grid state is created *inside* the grid: `:383` `state = rememberLazyGridState()`. Open a photo 200 items down → back → grid is at the top.
- **Do:** hoist `rememberLazyGridState()` (and `selectMode` already is) to `DefaultGalleryScreen` above the early return, pass it into `GalleryGrid`.
- **Verify:** state survives the viewer round-trip **and** a density change (`columns` is also session state — `manager.setColumnCount`).

### G2 — Last row hides behind the system nav bar · Impact H / Effort S

- **Now:** grid `contentPadding/bottom = 1.dp` (`:385-387`) with edge-to-edge enabled → the bottom row sits under EMUI's nav bar/gesture pill. In select mode the padding is a fixed `76.dp` (`:209`) but the bar is `64.dp + navigationBarsPadding()` (`:565-567`) → on 3-button nav (~48 dp) the bar needs ~112 dp, so the last row is still partly covered.
- **Do:** non-select → `navigationBarsPadding() + 4.dp`; select → `navigationBarsPadding() + 64.dp + 4.dp` (compute from the same inset, don't hardcode).
- **Verify:** 3-button nav, gesture nav, and with the keyboard/selection bar open.

### G3 — Viewer chrome pops in and out · Impact M / Effort S

- **Now:** `GalleryViewerScreen.kt:186-207` gates the whole top bar with `if (chromeVisible)` — no fade, no slide; the band is a flat `backgroundPrimary80` (`:239`) with a hard bottom edge over the photo.
- **Do:** `AnimatedVisibility(tween 200)` with alpha 0→1 and `-8.dp` slide; replace the flat band with a vertical gradient scrim (`Brush.verticalGradient(black 70% → transparent)`), API 29-safe, no blur. Same treatment for the video scrubber band (`:538`).
- **Verify:** gradient must not band/posterise on the Mate 20's IPS LCD over dark photos — if it does, fall back to a two-stop hard scrim.

### G4 — No swipe-down to dismiss the viewer · Impact M / Effort M

- **Now:** only the back arrow (`:244-250`) and system back (`:106`) close the viewer; iOS Photos dismisses with a downward drag. Also, grid → viewer is an instant swap (no transition), so it feels like a page jump rather than a zoom-in.
- **Do:** on the image page, when `scale == 1f`, track vertical drag: translate the page, fade chrome and background by drag distance, dismiss past ~120 dp with a `tween 180` settle. Keep the pager's horizontal gesture taking priority (consume only when `|dy| > |dx|`). A full zoom-from-thumbnail transition is out of scope — a 160 ms fade/scale-in on open is enough.
- **Verify:** must not fight `HorizontalPager` (`:121-124`) or the pinch handler (`:365-392`); hold-to-play (`:342-362`) must not start during a downward drag.

### G5 — Double-tap zoom jumps · Impact M / Effort S

- **Now:** `GalleryViewerScreen.kt:326-341` sets `scale` and `offset` instantly on double-tap; pinch path (`:374-380`) is also un-animated.
- **Do:** `animateFloatAsState` / `Animatable` on scale (tween 220, `FastOutSlowInEasing`) and spring the offset; clamp at the end of the animation.
- **Verify:** gesture handlers read the *target* for hit-testing, not the animating value, so a rapid double-tap does not fight the animation.

### G6 — Play/pause button never fades with the chrome · Impact M / Effort S

- **Now:** `GalleryViewerScreen.kt:495-522` renders the centre button whenever `prepared`, ignoring `chromeVisible` — a permanent circle over the frame.
- **Do:** show it when `chromeVisible || !playing` (so a paused video stays resumable, an Apple-like rule).
- **Verify:** after swipe-away/swipe-back autoplay (`LaunchedEffect(active, prepared)` at `:452`) the button state matches reality — see `codebase_audit.md` Q11 for the known stale-`active` race.

### G7 — Selection / action styling · Impact M / Effort S

- **Now:** select circle is 22 dp with a 1 dp white border (`:530-536`) and a 25% black scrim (`:522`); tile press uses the default M3 ripple (`:471`) while the camera's controls use none; Share/Cancel render purple (T2); delete dialog is stock M3 (`:238-262`).
- **Do:** select circle → 24 dp, border 2 dp, fill `accent.on` with a black glyph (or keep white — but match the settings switch, which already uses yellow = on); replace the tile ripple with a press alpha (0.85) so grid and camera feel like one app; restyle dialog buttons from T2.
- **Verify:** selection state must stay legible on bright thumbnails (the 25% scrim helps — keep it).

### G8 — Typography drift in the gallery · Impact L / Effort S

- **Now:** title 20 sp SemiBold (`:330`), empty state 20 sp SemiBold (`:614`), load-failed **18 sp** SemiBold (`:674`), month header 17 sp (`:428`), badges 11/10 sp (`:495,:507`), permission body 15 sp (`:648`).
- **Do:** collapse to the token scale (`title` 20, `section` 17, `body` 15, `caption` 11); drop the 10 sp badge to 11 sp.
- **Verify:** month header at `type.section` must not wrap on a 360 dp screen at font scale 1.3.

### G9 — Small paper cuts · Impact L / Effort S

- Video duration badge and motion badge use different padding (`:498` 4 dp vs `:511` 4 dp — same, but the viewer's motion badge is 16 dp inset / 6×2 padding at `GalleryViewerScreen.kt:150-157`) — align both to `radius.badge` + 4/12 padding.
- Viewer date is `15.sp` Regular left-aligned (`:251-258`); iOS centres a SemiBold title — keep left (RTL-safe) but bump to `type.control` Medium.
- Share `DropdownMenu` (`:271-291`) is stock M3 (4 dp radius, default surface) — set `shape = radius.card` and `containerColor = elevated` so it matches the sheet.
- `SelectionBar` height is a fixed 64 dp (`:567`) — fine, but it should ride `navigationBarsPadding` only (it does) and the grid must read the same inset (G2).
- No haptic on select/deselect or delete confirm — reuse T5.

---

## Suggested order

1. **T2 + T1** (accent + tokens) — one commit, fixes the worst visual inconsistency everywhere at once.
2. **G1, G2, T3, T4, C1, C2, C3** — user-visible bugs and reachability, all `S`.
3. **T5 + C5 + G7 haptics/press** — the "feels alive" pass.
4. **G3, G4, G5, C6, C7, S1** — motion and layout polish (`M`).
5. **C8, C9, C10, G8, G9** — consistency sweep.

## Explicitly not proposed

- Blur/`RenderEffect` scrims (API 31+ only) — alpha and gradients instead.
- New UI libraries (Coil, Media3, accompanist), custom fonts, light theme.
- Zoom-from-thumbnail shared-element transition, years view, drag-to-select (already out of scope in `docs/gallery.md` §1.4).
- Any change to capture/session logic, `ZoomPresets`, or the Dual geometry contract.

**No code changed.** Approve the order (or a subset) and I will implement, starting with T1/T2.
