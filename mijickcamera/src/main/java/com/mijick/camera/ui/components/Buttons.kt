package com.mijick.camera.ui.components

import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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

/** Port of `DefaultCameraScreen+ButtonScaleStyle.swift`: press scale 0.96. */
@Composable
internal fun rememberPressScale(interactionSource: MutableInteractionSource): Float {
    val pressed by interactionSource.collectIsPressedAsState()
    return if (pressed) 0.96f else 1f
}

/**
 * Port of `DefaultCameraScreen+TopButton.swift` (32 dp circle, 16 dp icon).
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
            .size(32.dp)
            .semantics {
                this.contentDescription = contentDescription
                stateDescription?.let { this.stateDescription = it }
            },
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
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
                    .size(16.dp)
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
            .size(52.dp)
            .semantics {
                this.contentDescription = contentDescription
                stateDescription?.let { this.stateDescription = it }
            },
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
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
                    .size(26.dp)
                    .graphicsLayer { rotationZ = rotationDegrees },
            )
        }
    }
}

/** Bottom-left gallery entry: 44 dp rounded thumbnail (or gallery glyph) in a 52 dp touch target. */
@Composable
internal fun MijickGalleryButton(
    thumbnail: ImageBitmap?,
    contentDescription: String,
    onClick: () -> Unit,
) {
    val colors = LocalMijickColors.current
    val interaction = remember { MutableInteractionSource() }
    val scale = rememberPressScale(interaction)
    IconButton(onClick = onClick, interactionSource = interaction, modifier = Modifier.size(52.dp)) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .clip(RoundedCornerShape(12.dp))
                .background(colors.backgroundSecondary),
            contentAlignment = Alignment.Center,
        ) {
            if (thumbnail != null) {
                Image(
                    bitmap = thumbnail,
                    contentDescription = contentDescription,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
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
    }
}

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
    val scale = rememberPressScale(interaction)
    val captureLabel = stringResource(R.string.mijick_camera_capture)

    IconButton(
        onClick = onClick,
        interactionSource = interaction,
        modifier = Modifier
            .size(72.dp)
            .semantics { contentDescription = captureLabel },
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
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
                    .padding(innerPadding)
                    .clip(RoundedCornerShape(cornerRadius))
                    .background(accentColor),
            )
        }
    }
}
