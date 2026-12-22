package com.mijick.camera.dual.ui

import android.graphics.Bitmap
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mijick.camera.R
import com.mijick.camera.core.CameraFlashMode
import com.mijick.camera.core.CameraOutputType
import com.mijick.camera.core.DeviceOrientation
import com.mijick.camera.core.next
import com.mijick.camera.dual.DualCaptureMode
import com.mijick.camera.dual.DualGeometry
import com.mijick.camera.dual.DualPhotoManager
import com.mijick.camera.dual.DualUiState
import com.mijick.camera.dual.PanelRect
import com.mijick.camera.dual.PipCorner
import com.mijick.camera.manager.CameraManager
import com.mijick.camera.theme.LocalMijickColors
import com.mijick.camera.ui.components.CameraBarVisibility
import com.mijick.camera.ui.components.CameraBottomBar
import com.mijick.camera.ui.components.CameraChromeModel
import com.mijick.camera.ui.components.CameraSettingsSheet
import com.mijick.camera.ui.components.CameraTopBar
import com.mijick.camera.ui.components.CaptureBlinkOverlay
import com.mijick.camera.ui.components.CaptureProgressOverlay
import com.mijick.camera.ui.components.GridOverlay
import com.mijick.camera.ui.screens.gallery.rememberGalleryBitmap
import kotlin.math.roundToInt

/**
 * Dual Photo as the camera's third output mode (`docs/dual_photo.md` §3).
 *
 * The screen reuses [CameraTopBar] / [CameraBottomBar], so Photo, Video and Dual share one chrome.
 * Dual only swaps the viewfinder for a full-bleed preview with a draggable selfie PiP, and adds the
 * AUTO/MANUAL pill to the top bar.
 *
 * One shutter press produces one combined [android.graphics.Bitmap] on
 * [DualPhotoManager.captures]; there is no review step, [com.mijick.camera.ui.MCamera] forwards it
 * through `MCameraConfig.onImageCaptured` exactly like a single photo.
 */
@Composable
fun DualPhotoScreen(
    manager: DualPhotoManager,
    cameraManager: CameraManager,
    closeAction: () -> Unit,
    onRetryPermission: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by manager.state.collectAsStateWithLifecycle()
    val cameraState by cameraManager.attributes.collectAsStateWithLifecycle()
    val colors = LocalMijickColors.current
    val iconAngle = if (cameraManager.isOrientationLocked) {
        cameraState.deviceOrientation.angleDegrees
    } else {
        0f
    }
    // One blink for every new capture sequence, shared with the single-camera screen.
    var blinkPulse by remember { mutableStateOf(0L) }
    var wasCapturing by remember { mutableStateOf(false) }
    val capturing = state is DualUiState.Capturing
    LaunchedEffect(capturing) {
        if (capturing && !wasCapturing) blinkPulse++
        wasCapturing = capturing
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.backgroundPrimary),
    ) {
        when (val current = state) {
            DualUiState.Preparing -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = colors.backgroundInverted)
            }

            DualUiState.Unsupported -> BlockedState(
                title = stringResource(R.string.mijick_dual_unsupported_title),
                body = stringResource(R.string.mijick_dual_unsupported_body),
                onRetry = { manager.retry() },
                onBack = closeAction,
            )

            DualUiState.PermissionDenied -> BlockedState(
                title = stringResource(R.string.mijick_camera_error_enable_camera_access),
                body = stringResource(R.string.mijick_camera_error_camera_description),
                onRetry = onRetryPermission,
                onBack = closeAction,
            )

            is DualUiState.Ready -> DualCamera(
                manager = manager,
                cameraManager = cameraManager,
                state = current,
                deviceOrientation = cameraState.deviceOrientation,
                iconAngle = iconAngle,
                progress = null,
                blinkTrigger = blinkPulse,
            )

            is DualUiState.Capturing -> {
                // Keep the live preview on screen while the shutter runs: the chrome and the framing
                // must not flicker between the two frames of a manual sequence.
                val snapshot = manager.readySnapshot()
                if (snapshot == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = colors.backgroundInverted)
                    }
                } else {
                    DualCamera(
                        manager = manager,
                        cameraManager = cameraManager,
                        state = snapshot,
                        deviceOrientation = cameraState.deviceOrientation,
                        iconAngle = iconAngle,
                        progress = current.step to current.total,
                        blinkTrigger = blinkPulse,
                    )
                }
            }
        }
    }
}

// ------------------------------------------------------------------- camera

@Composable
private fun DualCamera(
    manager: DualPhotoManager,
    cameraManager: CameraManager,
    state: DualUiState.Ready,
    deviceOrientation: DeviceOrientation,
    iconAngle: Float,
    progress: Pair<Int, Int>?,
    blinkTrigger: Any?,
) {
    // A capture in flight owns the shutter; every other control is hidden until it completes.
    val idle = progress == null
    val panelBusy by manager.panelBusy.collectAsStateWithLifecycle()
    val galleryState by cameraManager.gallery.state.collectAsStateWithLifecycle()
    val galleryLoader = cameraManager.gallery.thumbnailLoader()
    val coverThumbnail = rememberGalleryBitmap(galleryState.cover, galleryLoader, 256)
    val isPortrait = deviceOrientation == DeviceOrientation.PORTRAIT ||
        deviceOrientation == DeviceOrientation.PORTRAIT_UPSIDE_DOWN
    val viewfinderAspect = if (isPortrait) 3f / 4f else 4f / 3f

    val chrome = CameraChromeModel(
        outputType = CameraOutputType.DUAL,
        deviceOrientation = deviceOrientation,
        isSessionRunning = idle,
        isGridVisible = state.gridVisible,
        flashMode = state.flashMode,
        isFlashAvailable = state.hasFlash,
        isMirrored = state.mirrorSelfie,
        canMirror = true,
        isCapturing = !idle || panelBusy,
        // No torch and no zoom on the dual session: the back capture is not the bound camera the
        // single-camera controls act on.
        hasLight = false,
        zoomPresets = emptyList(),
        zoomFactor = 1f,
    )
    val leading: (@Composable () -> Unit)? = if (idle) {
        { DualCaptureModePill(mode = state.captureMode, onSelect = manager::setCaptureMode) }
    } else {
        null
    }
    val visibility = CameraBarVisibility(
        capture = true,
        zoom = false,
        modes = true,
        // The gallery overlays this screen; opening it leaves the dual engine bound underneath
        // (resumeSession skips the single-camera rebind while DUAL is active).
        gallery = idle && !state.awaitingSecond,
        // Sequential flip rebinds the one live camera; hidden only while a manual sequence runs.
        flip = idle && !state.awaitingSecond,
        flash = true,
        light = false,
        grid = true,
        mirror = true,
    )

    var showSettings by rememberSaveable { mutableStateOf(false) }
    // Dual has no video recording, so the shared top bar's timer stays at zero.
    val recordingSeconds = remember { mutableIntStateOf(0) }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            CameraTopBar(
                model = chrome,
                recordingSeconds = recordingSeconds,
                iconAngle = iconAngle,
                visibility = visibility,
                onLight = {},
                onFlash = { manager.setFlashMode(state.flashMode.next()) },
                onSettings = { showSettings = true },
                modifier = Modifier.fillMaxWidth(),
                leading = leading,
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .aspectRatio(
                            ratio = viewfinderAspect,
                            matchHeightConstraintsFirst = !isPortrait,
                        ),
                ) {
                    PreviewPanel(manager = manager, state = state)
                    CaptureBlinkOverlay(trigger = blinkTrigger, modifier = Modifier.fillMaxSize())
                    CaptureProgressOverlay(visible = progress != null, modifier = Modifier.fillMaxSize())
                    StatusHint(state = state, modifier = Modifier.align(Alignment.BottomCenter))
                }
            }
        }

        CameraBottomBar(
            model = chrome,
            iconAngle = iconAngle,
            visibility = visibility,
            // Photo and Video leave Dual; MCamera re-binds the single session for them.
            onSelectMode = { mode ->
                if (mode != CameraOutputType.DUAL) cameraManager.setOutputType(mode)
            },
            onCapture = { manager.capture() },
            onFlip = { manager.swapCameras() },
            onZoom = {},
            galleryAvailable = galleryState.isConfigured,
            galleryThumbnail = coverThumbnail,
            onGalleryClick = { cameraManager.gallery.open() },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(),
        )

        if (showSettings && idle) {
            CameraSettingsSheet(
                model = chrome,
                visibility = visibility,
                onDismiss = { showSettings = false },
                onGridChange = { manager.setGridVisible(it) },
                onMirrorChange = { manager.setMirrorSelfie(it) },
            )
        }
    }
}

// ------------------------------------------------------------------ preview

@Composable
private fun PreviewPanel(
    manager: DualPhotoManager,
    state: DualUiState.Ready,
) {
    BoxWithConstraints(
        modifier = Modifier.fillMaxSize(),
    ) {
        val bounds = PanelRect(0, 0, constraints.maxWidth, constraints.maxHeight)
        // A PiP tap during the wait exchanges the held frame and the live preview.
        val swapped = state.awaitingSecond && state.pipSwapped
        val mainIsFrontSlot = if (swapped) !state.mainIsFront else state.mainIsFront
        val pipIsFrontSlot = !mainIsFrontSlot
        // PreviewView mirrors the front camera natively, like the single-camera preview. The
        // toggle mirrors the selfie output off (raw frames), so the live surface only flips when
        // the toggle is on. Frozen frames are raw capture bitmaps and mirror the other way.
        val mainLiveMirror = mainIsFrontSlot && state.mirrorSelfie
        val mainImageMirror = mainIsFrontSlot && !state.mirrorSelfie
        val pipLiveMirror = pipIsFrontSlot && state.mirrorSelfie
        val pipImageMirror = pipIsFrontSlot && !state.mirrorSelfie
        PreviewSurfaceView(
            attach = manager::attachMainPreviewView,
            detach = manager::detachPreviewView,
            mirror = mainLiveMirror,
            modifier = Modifier.fillMaxSize(),
        )
        if (swapped) {
            // The live camera moved into the PiP; the main panel shows the held first frame.
            state.pipPreview?.let { frame ->
                Image(
                    bitmap = frame.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .then(if (mainImageMirror) Modifier.graphicsLayer(scaleX = -1f) else Modifier),
                )
            }
        }
        // Same top-bar toggle as the camera screen, so the grid button is not a dead control here.
        GridOverlay(visible = state.gridVisible, color = LocalMijickColors.current.gridLine)
        SelfiePip(
            manager = manager,
            bounds = bounds,
            corner = state.pipCorner,
            onCornerChange = manager::setPipCorner,
            // After a swap the PiP holds the live camera; mirror follows the lens in that slot.
            liveMirror = pipLiveMirror,
            imageMirror = pipImageMirror,
            frozen = if (swapped) null else state.pipPreview,
            live = swapped,
            onSwap = if (state.awaitingSecond) manager::swapPipDuringWait else null,
        )
    }
}

/**
 * One [PreviewView] bound through the manager. Detaching is view-scoped, so a recomposition that
 * replaces a panel cannot clear the other one.
 */
@Composable
private fun PreviewSurfaceView(
    attach: (PreviewView?) -> Unit,
    detach: (PreviewView) -> Unit,
    modifier: Modifier = Modifier,
    mirror: Boolean = false,
    compatible: Boolean = false,
) {
    val created = remember { mutableStateOf<PreviewView?>(null) }
    AndroidView(
        factory = { context ->
            PreviewView(context).apply {
                implementationMode = if (compatible) {
                    PreviewView.ImplementationMode.COMPATIBLE
                } else {
                    PreviewView.ImplementationMode.PERFORMANCE
                }
                scaleType = PreviewView.ScaleType.FILL_CENTER
                created.value = this
                attach(this)
            }
        },
        modifier = if (mirror) modifier.graphicsLayer { scaleX = -1f } else modifier,
    )
    DisposableEffect(Unit) {
        onDispose {
            created.value?.let(detach)
            created.value = null
        }
    }
}

/**
 * Draggable selfie panel.
 *
 * The rectangle comes from [DualGeometry], the same call [com.mijick.camera.dual.DualComposer] makes
 * for the composed image, so the panel keeps its corner, aspect and relative size in the photo.
 * While dragging the panel follows the finger; on release it snaps to the nearest corner, because an
 * arbitrary position could not be reproduced in the output.
 *
 * Sequential keeps a placeholder in the panel at all times: only one camera is ever live, and it
 * lives on the main surface. While the second capture waits the panel instead shows the frozen
 * first frame (or, after a tap, the live camera), and a tap on the panel exchanges the two.
 */
@Composable
private fun SelfiePip(
    manager: DualPhotoManager,
    bounds: PanelRect,
    corner: PipCorner,
    onCornerChange: (PipCorner) -> Unit,
    liveMirror: Boolean,
    imageMirror: Boolean,
    frozen: Bitmap? = null,
    live: Boolean = false,
    onSwap: (() -> Unit)? = null,
) {
    val colors = LocalMijickColors.current
    val density = LocalDensity.current
    val currentOnCornerChange by rememberUpdatedState(onCornerChange)
    val currentOnSwap by rememberUpdatedState(onSwap)
    val rect = remember(bounds.width, bounds.height, corner) {
        DualGeometry.pipRect(bounds, corner)
    }
    val drag = remember(bounds.width, bounds.height) { mutableStateOf(Offset.Zero) }

    val shape = RoundedCornerShape(12.dp)

    Box(
        modifier = Modifier
            // Read drag.value inside the offset lambda so dragging only re-offsets the panel
            // instead of recomposing it on every pointer event.
            .offset {
                IntOffset(
                    x = rect.left + drag.value.x.roundToInt(),
                    y = rect.top + drag.value.y.roundToInt(),
                )
            }
            .size(
                width = with(density) { rect.width.toDp() },
                height = with(density) { rect.height.toDp() },
            )
            .clip(shape)
            .background(colors.backgroundSecondary)
            .border(1.dp, Color(0x66FFFFFF), shape)
            .then(
                if (onSwap != null) {
                    Modifier.pointerInput(onSwap) {
                        detectTapGestures { currentOnSwap?.invoke() }
                    }
                } else {
                    Modifier
                },
            )
            .pointerInput(bounds.width, bounds.height, rect) {
                detectDragGestures(
                    onDragEnd = {
                        val x = rect.left + drag.value.x + rect.width / 2f
                        val y = rect.top + drag.value.y + rect.height / 2f
                        drag.value = Offset.Zero
                        currentOnCornerChange(DualGeometry.nearestCorner(bounds, x, y))
                    },
                ) { change, amount ->
                    change.consume()
                    // Clamp during the drag, not at draw time, so the panel cannot be pushed
                    // off-screen and then take a long drag to come back.
                    val minX = -rect.left.toFloat()
                    val maxX = (bounds.width - rect.width - rect.left).toFloat().coerceAtLeast(minX)
                    val minY = -rect.top.toFloat()
                    val maxY = (bounds.height - rect.height - rect.top).toFloat().coerceAtLeast(minY)
                    drag.value = Offset(
                        x = (drag.value.x + amount.x).coerceIn(minX, maxX),
                        y = (drag.value.y + amount.y).coerceIn(minY, maxY),
                    )
                }
            },
    ) {
        PreviewSurfaceView(
            attach = manager::attachSecondaryPreviewView,
            detach = manager::detachPreviewView,
            mirror = liveMirror,
            // The PiP is rounded: a SurfaceView hole ignores the Compose clip and bleeds the
            // camera past the corners, so the small panel rides a TextureView instead. Clip
            // again on the view itself — some builds drop the parent clip on AndroidView.
            compatible = true,
            modifier = Modifier.fillMaxSize().clip(shape),
        )
        if (frozen != null) {
            Image(
                bitmap = frozen.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (imageMirror) Modifier.graphicsLayer(scaleX = -1f) else Modifier),
            )
        } else if (!live) {
            SelfiePlaceholder()
        }
    }
}

/** Only one camera is ever live and it owns the main surface, so the PiP is a static placeholder. */
@Composable
private fun SelfiePlaceholder() {
    val colors = LocalMijickColors.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 6.dp),
    ) {
        Text(
            text = stringResource(R.string.mijick_dual_selfie_unavailable),
            color = colors.textTertiary,
            fontSize = 9.sp,
            lineHeight = 11.sp,
            textAlign = TextAlign.Center,
        )
    }
}

// ------------------------------------------------------------------ overlays

/** Failure and manual-sequence hints, as one line so they never stack. */
@Composable
private fun StatusHint(
    state: DualUiState.Ready,
    modifier: Modifier = Modifier,
) {
    val colors = LocalMijickColors.current
    val message = when {
        state.captureFailed -> stringResource(R.string.mijick_dual_capture_failed) to colors.backgroundYellow
        state.awaitingSecond -> stringResource(R.string.mijick_dual_manual_hint) to colors.backgroundInverted
        else -> return
    }
    Text(
        text = message.first,
        color = message.second,
        fontSize = 12.sp,
        textAlign = TextAlign.Center,
        modifier = modifier
            .padding(bottom = 10.dp, start = 16.dp, end = 16.dp)
            .clip(RoundedCornerShape(50))
            .background(Color(0x99000000))
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

// ----------------------------------------------------------------------- pill

/** AUTO/MANUAL capture-mode switch; only Dual mode has a second capture rhythm to choose from. */
@Composable
private fun DualCaptureModePill(
    mode: DualCaptureMode,
    onSelect: (DualCaptureMode) -> Unit,
) {
    val colors = LocalMijickColors.current
    val label = stringResource(R.string.mijick_dual_mode_toggle)
    val current = stringResource(
        if (mode == DualCaptureMode.AUTO) R.string.mijick_dual_mode_auto_state
        else R.string.mijick_dual_mode_manual_state
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        // 34 dp pill around 28 dp cells: the cells were 22 dp, under any touch-target minimum.
        modifier = Modifier
            .height(34.dp)
            .clip(RoundedCornerShape(50))
            .background(colors.backgroundSecondary)
            .semantics {
                contentDescription = label
                stateDescription = current
            }
            .padding(horizontal = 3.dp),
    ) {
        ModeCell(
            label = stringResource(R.string.mijick_dual_mode_auto),
            active = mode == DualCaptureMode.AUTO,
            onClick = { onSelect(DualCaptureMode.AUTO) },
        )
        ModeCell(
            label = stringResource(R.string.mijick_dual_mode_manual),
            active = mode == DualCaptureMode.MANUAL,
            onClick = { onSelect(DualCaptureMode.MANUAL) },
        )
    }
}

@Composable
private fun ModeCell(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalMijickColors.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .height(28.dp)
            .clip(RoundedCornerShape(50))
            .background(if (active) colors.backgroundInverted else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp),
    ) {
        Text(
            text = label,
            color = if (active) colors.backgroundPrimary else colors.textTertiary,
            fontSize = 10.sp,
            letterSpacing = 0.5.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

// -------------------------------------------------------------------- blocked

/** Shared layout for the two states that cannot reach a live session: unsupported device, no CAMERA. */
@Composable
private fun BlockedState(
    title: String,
    body: String,
    onRetry: () -> Unit,
    onBack: () -> Unit,
) {
    val colors = LocalMijickColors.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = title,
            color = colors.backgroundInverted,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Text(
            text = body,
            color = colors.textTertiary,
            fontSize = 14.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 12.dp),
        )
        TextButton(onClick = onRetry, modifier = Modifier.padding(top = 16.dp)) {
            Text(
                text = stringResource(R.string.mijick_dual_try_again),
                color = colors.backgroundInverted,
            )
        }
        TextButton(onClick = onBack) {
            Text(text = stringResource(R.string.mijick_dual_back), color = colors.textTertiary)
        }
    }
}
