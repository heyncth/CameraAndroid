package com.mijick.camera.ui.components

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect
import android.os.Build
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.mijick.camera.R
import com.mijick.camera.core.CameraManagerAttributes
import com.mijick.camera.manager.CameraManager
import com.mijick.camera.theme.LocalMijickColors
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * Port of `CameraView+Bridge.swift`, `CameraView+Grid.swift` and `CameraView+FocusIndicator.swift`.
 * On API 31+ the preview runs in COMPATIBLE (TextureView) mode so a RenderEffect color matrix can
 * be applied; below API 31 (including HMA-L29 / API 29) a RenderEffect is a no-op, so the preview
 * uses PERFORMANCE (SurfaceView) mode and filters apply to captured stills only.
 */
@Composable
internal fun CameraPreview(
    manager: CameraManager,
    state: CameraManagerAttributes,
    modifier: Modifier = Modifier,
    overlay: @Composable BoxScope.() -> Unit = {},
) {
    var focusPoint by remember { mutableStateOf<Offset?>(null) }
    var focusPulse by remember { mutableIntStateOf(0) }
    val focusScale = remember { Animatable(0f) }
    val colors = LocalMijickColors.current
    val density = LocalDensity.current
    // Rebuild the RenderEffect only when the filter list changes; zoom ticks, capture pulses and
    // recording ticks must not allocate a new ColorMatrix / RenderEffect.
    val previewEffect = remember(state.cameraFilters) {
        buildPreviewEffect(state.cameraFilters)
    }
    val effectState = remember { PreviewEffectState() }

    Box(modifier = modifier) {
        AndroidView(
            factory = { context ->
                effectState.applied = false
                effectState.effect = null
                PreviewView(context).apply {
                    implementationMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        PreviewView.ImplementationMode.COMPATIBLE
                    } else {
                        PreviewView.ImplementationMode.PERFORMANCE
                    }
                    scaleType = PreviewView.ScaleType.FILL_CENTER
                    manager.attachPreviewView(this)
                }
            },
            update = { view ->
                view.scaleX = if (state.mirrorOutput) -1f else 1f
                if (!effectState.applied || effectState.effect !== previewEffect) {
                    applyPreviewEffect(view, previewEffect)
                    effectState.applied = true
                    effectState.effect = previewEffect
                }
            },
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        focusPoint = offset
                        focusPulse += 1
                        manager.setCameraFocus(offset.x, offset.y)
                    }
                }
                .pointerInput(Unit) {
                    // Pinch applies live digital zoom only. Switching lenses or restarting the
                    // animated ramp on every pointer event rebinds the session mid-gesture, so
                    // that decision is deferred to release.
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        val startFactor = manager.attributes.value.zoomFactor
                        var zoom = 1f
                        do {
                            val event = awaitPointerEvent()
                            if (event.changes.count { it.pressed } >= 2) {
                                zoom *= event.calculateZoom()
                                manager.liveZoom(startFactor * zoom)
                                event.changes.forEach { if (it.pressed) it.consume() }
                            }
                        } while (event.changes.any { it.pressed })
                        if (zoom != 1f) manager.setCameraZoomFactor(startFactor * zoom)
                    }
                },
        )

        GridOverlay(visible = state.isGridVisible, color = colors.gridLine)

        focusPoint?.let { point ->
            val sizeDp = 96.dp
            val pulse = focusPulse
            LaunchedEffect(pulse) {
                focusScale.snapTo(0.6f)
                focusScale.animateTo(1f, tween(durationMillis = 180))
                delay(600)
                focusScale.animateTo(0f, tween(durationMillis = 220))
            }
            val half = with(density) { (sizeDp / 2).toPx() }
            Image(
                painter = painterResource(R.drawable.mijick_icon_crosshair),
                contentDescription = stringResource(R.string.mijick_camera_focus_indicator),
                modifier = Modifier
                    .offset {
                        IntOffset(
                            (point.x - half).roundToInt(),
                            (point.y - half).roundToInt(),
                        )
                    }
                    .size(sizeDp)
                    .graphicsLayer {
                        scaleX = focusScale.value
                        scaleY = focusScale.value
                        alpha = focusScale.value
                    },
                colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(colors.backgroundYellow),
            )
        }

        overlay()
    }

    DisposableEffect(manager) {
        onDispose { manager.attachPreviewView(null) }
    }
}

/** Rule-of-thirds grid, 4 lines at 20% white (`CameraView+Grid.swift`). Shared with the dual panel. */
@Composable
internal fun GridOverlay(visible: Boolean, color: androidx.compose.ui.graphics.Color) {
    if (!visible) return
    Canvas(modifier = Modifier.fillMaxSize()) {
        val stroke = 1.dp.toPx()
        val w = size.width
        val h = size.height
        drawLine(color, Offset(w / 3f, 0f), Offset(w / 3f, h), stroke)
        drawLine(color, Offset(2 * w / 3f, 0f), Offset(2 * w / 3f, h), stroke)
        drawLine(color, Offset(0f, h / 3f), Offset(w, h / 3f), stroke)
        drawLine(color, Offset(0f, 2 * h / 3f), Offset(w, 2 * h / 3f), stroke)
    }
}

/** Last RenderEffect applied to the current PreviewView; avoids redundant setRenderEffect calls. */
private class PreviewEffectState {
    var applied: Boolean = false
    // Kept as Any so the API 31 RenderEffect type is not resolved on older devices.
    var effect: Any? = null
}

/**
 * Preview filters: iOS runs CIFilter through Metal; Android uses a RenderEffect color matrix,
 * which requires API 31+ and a TextureView-backed preview. Below API 31 this returns null and
 * filters still apply to captured stills.
 */
private fun buildPreviewEffect(filters: List<com.mijick.camera.core.CameraFilter>): Any? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
    if (filters.isEmpty()) return null
    val matrix = ColorMatrix()
    filters.forEach { matrix.postConcat(it.colorMatrix()) }
    return RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(matrix))
}

private fun applyPreviewEffect(view: PreviewView, effect: Any?) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    view.setRenderEffect(effect as RenderEffect?)
}
