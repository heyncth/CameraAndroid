package com.mijick.camera.dual.ui

import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mijick.camera.R
import com.mijick.camera.dual.DualGeometry
import com.mijick.camera.dual.DualPhotoManager
import com.mijick.camera.dual.DualUiState
import com.mijick.camera.dual.PanelRect
import com.mijick.camera.dual.PipCorner
import com.mijick.camera.dual.engine.DualTier
import com.mijick.camera.theme.LocalMijickColors
import com.mijick.camera.ui.components.MijickCaptureButton
import com.mijick.camera.ui.components.MijickCloseButton
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Full dual-photo experience (`docs/dual_photo.md` §3): full-bleed back preview, a draggable selfie
 * PiP that snaps to corners, and one shutter that captures both frames plus the combined image.
 *
 * There is no layout chooser any more: the only arrangement is the PiP, so the preview and the
 * composed file can never disagree about the framing.
 */
@Composable
fun DualPhotoScreen(
    manager: DualPhotoManager,
    closeAction: () -> Unit,
    onRetryPermission: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by manager.state.collectAsStateWithLifecycle()
    val colors = LocalMijickColors.current
    val scope = rememberCoroutineScope()

    var saving by remember { mutableStateOf(false) }
    var saveMessage by remember { mutableStateOf<String?>(null) }
    val savedTemplate = stringResource(R.string.mijick_dual_saved)
    val saveFailed = stringResource(R.string.mijick_dual_save_failed)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.backgroundPrimary),
    ) {
        when (val current = state) {
            DualUiState.Preparing -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = colors.backgroundInverted)
            }

            is DualUiState.Unsupported -> BlockedState(
                title = stringResource(R.string.mijick_dual_unsupported_title),
                body = stringResource(R.string.mijick_dual_unsupported_body),
                onRetry = {
                    saveMessage = null
                    manager.retry()
                },
                onBack = closeAction,
            )

            DualUiState.PermissionDenied -> BlockedState(
                title = stringResource(R.string.mijick_camera_error_enable_camera_access),
                body = stringResource(R.string.mijick_camera_error_camera_description),
                onRetry = {
                    saveMessage = null
                    onRetryPermission()
                },
                onBack = closeAction,
            )

            is DualUiState.Ready -> CameraState(
                manager = manager,
                state = current,
                closeAction = closeAction,
            )

            is DualUiState.Capturing -> {
                manager.readySnapshot()?.let { ready ->
                    CameraState(manager = manager, state = ready, closeAction = closeAction)
                }
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color(0x66000000)),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = colors.backgroundInverted)
                        Text(
                            text = stringResource(
                                R.string.mijick_dual_capturing,
                                current.step,
                                current.total,
                            ),
                            color = colors.backgroundInverted,
                            fontSize = 14.sp,
                            modifier = Modifier.padding(top = 16.dp),
                        )
                    }
                }
            }

            is DualUiState.Review -> DualReviewScreen(
                result = current.result,
                saving = saving,
                message = saveMessage,
                onRetake = {
                    saveMessage = null
                    manager.discard()
                },
                onClose = closeAction,
                onSaveAll = {
                    if (!saving) {
                        saving = true
                        scope.launch {
                            val result = manager.saveAll(current.result)
                            saving = false
                            saveMessage = result.fold(
                                onSuccess = { String.format(savedTemplate, it.size) },
                                onFailure = { saveFailed },
                            )
                        }
                    }
                },
            )
        }
    }
}

// ---------------------------------------------------------------- camera state

@Composable
private fun CameraState(
    manager: DualPhotoManager,
    state: DualUiState.Ready,
    closeAction: () -> Unit,
) {
    val colors = LocalMijickColors.current
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
        ) {
            MijickCloseButton(
                icon = painterResource(R.drawable.mijick_icon_cancel),
                contentDescription = stringResource(R.string.mijick_dual_close),
                tint = colors.backgroundInverted,
                onClick = closeAction,
            )
            Text(
                text = stringResource(R.string.mijick_dual_title),
                color = colors.backgroundInverted,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }

        // The preview needs the whole area so the PiP can be dragged into any corner.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 8.dp),
        ) {
            CameraPreviewPanel(
                manager = manager,
                tier = state.tier,
                corner = state.pipCorner,
                onCornerChange = manager::setPipCorner,
                modifier = Modifier.fillMaxSize(),
            )
        }

        if (state.captureFailed) {
            Text(
                text = stringResource(R.string.mijick_dual_capture_failed),
                color = colors.backgroundYellow,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 4.dp),
            )
        }

        // Only the sequential tier swaps cameras between the two frames.
        if (state.tier == DualTier.SEQUENTIAL) {
            Text(
                text = stringResource(R.string.mijick_dual_sequential_hint),
                color = colors.textTertiary,
                fontSize = 11.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 4.dp),
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            MijickCaptureButton(
                isRecording = false,
                accentColor = colors.backgroundInverted,
                ringColor = colors.backgroundInverted,
                onClick = { manager.capture() },
            )
        }
    }
}

// -------------------------------------------------------------------- preview

@Composable
private fun CameraPreviewPanel(
    manager: DualPhotoManager,
    tier: DualTier,
    corner: PipCorner,
    onCornerChange: (PipCorner) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(LocalMijickColors.current.backgroundSecondary),
    ) {
        val bounds = PanelRect(0, 0, constraints.maxWidth, constraints.maxHeight)
        PreviewSurfaceView(
            attach = manager::attachMainPreviewView,
            detach = manager::detachPreviewView,
            modifier = Modifier.fillMaxSize(),
        )
        SelfiePip(
            manager = manager,
            tier = tier,
            bounds = bounds,
            corner = corner,
            onCornerChange = onCornerChange,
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
) {
    val created = remember { mutableStateOf<PreviewView?>(null) }
    AndroidView(
        factory = { context ->
            PreviewView(context).apply {
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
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
 * The live selfie is mirrored, like every selfie preview; the captured original stays unmirrored.
 */
@Composable
private fun SelfiePip(
    manager: DualPhotoManager,
    tier: DualTier,
    bounds: PanelRect,
    corner: PipCorner,
    onCornerChange: (PipCorner) -> Unit,
) {
    val colors = LocalMijickColors.current
    val density = LocalDensity.current
    val currentOnCornerChange by rememberUpdatedState(onCornerChange)
    val rect = remember(bounds.width, bounds.height, corner) {
        DualGeometry.pipRect(bounds, corner)
    }
    val drag = remember(bounds.width, bounds.height) { mutableStateOf(Offset.Zero) }

    val shape = RoundedCornerShape(12.dp)
    val originX = rect.left + drag.value.x.roundToInt()
    val originY = rect.top + drag.value.y.roundToInt()

    Box(
        modifier = Modifier
            .offset { IntOffset(originX, originY) }
            .size(
                width = with(density) { rect.width.toDp() },
                height = with(density) { rect.height.toDp() },
            )
            .clip(shape)
            .background(colors.backgroundSecondary)
            .border(1.dp, Color(0x66FFFFFF), shape)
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
        if (tier == DualTier.CONCURRENT) {
            PreviewSurfaceView(
                attach = manager::attachSecondaryPreviewView,
                detach = manager::detachPreviewView,
                modifier = Modifier.fillMaxSize(),
                mirror = true,
            )
        } else {
            SelfiePlaceholder()
        }
    }
}

/** Sequential tier: the front camera is only opened for its single frame, so the panel is static. */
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

// ---------------------------------------------------------------- blocked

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
