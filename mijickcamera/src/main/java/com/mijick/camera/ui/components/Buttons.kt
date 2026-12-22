package com.mijick.camera.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mijick.camera.R
import com.mijick.camera.theme.LocalMijickColors
import com.mijick.camera.theme.MijickIcon
import com.mijick.camera.theme.MijickMotion

/** Port of `DefaultCameraScreen+ButtonScaleStyle.swift`: press scale 0.96. */
@Composable
internal fun rememberPressScale(interactionSource: MutableInteractionSource): Float {
    val pressed by interactionSource.collectIsPressedAsState()
    return if (pressed) MijickMotion.pressScale else 1f
}

/**
 * Port of `DefaultCameraScreen+TopButton.swift` (32 dp circle, 16 dp icon) with a 48 dp touch
 * target: the visual stays small, the hit box meets the platform minimum.
 * [stateDescription] carries the current value of a toggle (e.g. "Flash on") so the label itself
 * stays the stable control name.
 */
@Composable
internal fun MijickTopButton(
    icon: Painter,
    contentDescription: String,
    iconTint: Color,
    backgroundColor: Color,
    rotationDegrees: Float,
    onClick: () -> Unit,
    stateDescription: String? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interaction)
    IconButton(
        onClick = onClick,
        interactionSource = interaction,
        modifier = Modifier
            .size(MijickIcon.topHit)
            .semantics {
                this.contentDescription = contentDescription
                stateDescription?.let { this.stateDescription = it }
            },
    ) {
        Box(
            modifier = Modifier
                .size(MijickIcon.top)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .clip(CircleShape)
                .background(backgroundColor),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = icon,
                contentDescription = null,
                colorFilter = ColorFilter.tint(iconTint),
                modifier = Modifier
                    .size(MijickIcon.topGlyph)
                    .graphicsLayer { rotationZ = rotationDegrees },
            )
        }
    }
}

/** Port of `DefaultScreen+BottomButton.swift` (52 dp circle, 26 dp icon). */
@Composable
internal fun MijickBottomButton(
    icon: Painter,
    contentDescription: String,
    iconTint: Color,
    backgroundColor: Color,
    rotationDegrees: Float,
    onClick: () -> Unit,
    stateDescription: String? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interaction)
    IconButton(
        onClick = onClick,
        interactionSource = interaction,
        modifier = Modifier
            .size(MijickIcon.bottom)
            .semantics {
                this.contentDescription = contentDescription
                stateDescription?.let { this.stateDescription = it }
            },
    ) {
        Box(
            modifier = Modifier
                .size(MijickIcon.bottom)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .clip(CircleShape)
                .background(backgroundColor),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = icon,
                contentDescription = null,
                colorFilter = ColorFilter.tint(iconTint),
                modifier = Modifier
                    .size(MijickIcon.bottomGlyph)
                    .graphicsLayer { rotationZ = rotationDegrees },
            )
        }
    }
}

/**
 * Bottom-left gallery entry: 44 dp rounded thumbnail (or gallery glyph) in a 52 dp touch target.
 * A new [thumbnail] grows in from a small scale over the old one (Apple Camera style): no bounce,
 * no flash. A photo that arrives while the growth is still early swaps in place instead of
 * starting again. Pressing dims the thumbnail.
 */
@Composable
internal fun MijickGalleryButton(
    thumbnail: ImageBitmap?,
    contentDescription: String,
    onClick: () -> Unit,
    pending: Boolean = false,
) {
    val colors = LocalMijickColors.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val dim by animateFloatAsState(
        targetValue = if (pressed) 0.5f else 1f,
        animationSpec = tween(
            durationMillis = if (pressed) 200 else 340,
            easing = CubicBezierEasing(0.33f, 0f, 0.67f, 1f),
        ),
        label = "galleryThumbnailDim",
    )
    // Top image grows over the previous one, which stays visible behind until the growth ends.
    var shown by remember { mutableStateOf<ImageBitmap?>(thumbnail) }
    var under by remember { mutableStateOf<ImageBitmap?>(null) }
    val grow = remember { Animatable(1f) }
    LaunchedEffect(thumbnail) {
        val next = thumbnail ?: return@LaunchedEffect
        if (next === shown) return@LaunchedEffect
        if (shown == null) {
            shown = next
            grow.snapTo(1f)
            return@LaunchedEffect
        }
        val growing = grow.value < GROW_IN_PLACE_LIMIT
        if (growing) {
            // Burst: swap the incoming photo into the running growth; do not jump back down.
            shown = next
        } else {
            under = shown
            shown = next
            grow.snapTo(GROW_FROM_SCALE)
        }
        val remaining = ((1f - grow.value) / (1f - GROW_FROM_SCALE)).coerceIn(0f, 1f)
        grow.animateTo(
            targetValue = 1f,
            animationSpec = tween(
                durationMillis = (GROW_DURATION_MS * remaining).toInt().coerceAtLeast(1),
                easing = CubicBezierEasing(0.3f, 0f, 0.1f, 1f),
            ),
        )
        under = null
    }
    IconButton(onClick = onClick, interactionSource = interaction, modifier = Modifier.size(52.dp)) {
        Box(modifier = Modifier.size(44.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = dim }
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.backgroundSecondary),
                contentAlignment = Alignment.Center,
            ) {
                val previous = under
                if (previous != null) {
                    Image(
                        bitmap = previous,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                val current = shown
                if (current != null) {
                    Image(
                        bitmap = current,
                        contentDescription = contentDescription,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = grow.value
                                scaleY = grow.value
                            },
                    )
                } else {
                    Image(
                        painter = painterResource(R.drawable.mijick_icon_gallery),
                        contentDescription = contentDescription,
                        colorFilter = ColorFilter.tint(colors.backgroundInverted),
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            // Thin corner ring while a Motion Snapshot sidecar is still encoding.
            if (pending) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(1.dp)
                        .size(14.dp)
                        .background(Color.Black.copy(alpha = 0.45f), CircleShape),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(10.dp),
                        strokeWidth = 1.5.dp,
                        color = Color.White,
                    )
                }
            }
        }
    }
}

/** New thumbnail starts this small, then grows to 1 over [GROW_DURATION_MS]. */
private const val GROW_FROM_SCALE = 0.06f
private const val GROW_DURATION_MS = 350
/** A photo that arrives before the growth passes this scale replaces the growing one in place. */
private const val GROW_IN_PLACE_LIMIT = 0.8f


/** Port of `DefaultScreen+CloseButton.swift` (bare 24 dp icon). */
@Composable
internal fun MijickCloseButton(
    icon: Painter,
    contentDescription: String,
    tint: Color,
    onClick: () -> Unit,
) {
    IconButton(onClick = onClick, modifier = Modifier.size(40.dp)) {
        Image(
            painter = icon,
            contentDescription = contentDescription,
            colorFilter = ColorFilter.tint(tint),
            modifier = Modifier.size(24.dp),
        )
    }
}

/** Port of `DefaultCameraScreen+CaptureButton.swift`: 72 dp shutter with animated inner shape. */
@Composable
internal fun MijickCaptureButton(
    isRecording: Boolean,
    accentColor: Color,
    ringColor: Color,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    val cornerRadius: Dp by animateDpAsState(
        targetValue = if (isRecording) 6.dp else 36.dp,
        animationSpec = tween(durationMillis = 220),
        label = "captureCorner",
    )
    val innerPadding: Dp by animateDpAsState(
        targetValue = if (isRecording) 20.dp else 4.dp,
        animationSpec = tween(durationMillis = 220),
        label = "capturePadding",
    )
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale = rememberPressScale(interaction)
    // System-camera feel: the inner disc dips while pressed, then springs back.
    val discScale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.86f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "captureDisc",
    )
    val captureLabel = stringResource(R.string.mijick_camera_capture)

    IconButton(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interaction,
        modifier = Modifier
            .size(72.dp)
            .semantics { contentDescription = captureLabel },
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .alpha(if (enabled) 1f else 0.5f)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .border(BorderStroke(2.5.dp, ringColor), CircleShape),
            )
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .graphicsLayer {
                        scaleX = discScale
                        scaleY = discScale
                    }
                    .padding(innerPadding)
                    .clip(RoundedCornerShape(cornerRadius))
                    .background(accentColor),
            )
        }
    }
}
