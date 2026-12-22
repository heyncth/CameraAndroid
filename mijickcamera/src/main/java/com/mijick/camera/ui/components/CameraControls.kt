package com.mijick.camera.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mijick.camera.R
import com.mijick.camera.core.CameraOutputType
import com.mijick.camera.core.ZoomPresets
import com.mijick.camera.theme.LocalMijickColors
import com.mijick.camera.theme.MijickIcon
import com.mijick.camera.theme.MijickMotion

/**
 * Centred mode row. Three fixed-width items already fit the bar, so the row never scrolls or
 * jumps between Photo / Video / Dual; it only becomes horizontally scrollable at extreme font
 * scales, where the labels can no longer fit. Selected mode is white, the rest are gray.
 */
@Composable
internal fun MijickModeSelector(
    modes: List<CameraOutputType>,
    selected: CameraOutputType,
    onSelect: (CameraOutputType) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalMijickColors.current
    // 64dp keeps all three modes inside the 348dp bottom-bar viewport; 84dp clipped DUAL.
    val itemWidth = 64.dp
    val scrollable = LocalDensity.current.fontScale > EXTREME_FONT_SCALE
    val scrollState = rememberScrollState()

    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Row(
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .then(if (scrollable) Modifier.horizontalScroll(scrollState) else Modifier)
                .fillMaxWidth()
                // 44 dp tall (the text stays centred, so the visual row is unchanged): clears the
                // 44 dp minimum touch target the 36 dp row missed.
                .height(MijickIcon.rowHit),
        ) {
            modes.forEach { mode ->
                val active = mode == selected
                val tint by animateColorAsState(
                    targetValue = if (active) colors.backgroundInverted else colors.textTertiary,
                    animationSpec = tween(MijickMotion.stateTweenMs),
                    label = "modeTint",
                )
                val label = stringResource(
                    when (mode) {
                        CameraOutputType.PHOTO -> R.string.mijick_camera_output_photo
                        CameraOutputType.VIDEO -> R.string.mijick_camera_output_video
                        CameraOutputType.DUAL -> R.string.mijick_camera_output_dual
                    }
                )
                // The visible row is just "Photo" / "Video" / "Dual"; screen readers get the action.
                val action = stringResource(
                    when (mode) {
                        CameraOutputType.PHOTO -> R.string.mijick_camera_capture_photo
                        CameraOutputType.VIDEO -> R.string.mijick_camera_capture_video
                        CameraOutputType.DUAL -> R.string.mijick_camera_capture_dual
                    }
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .width(itemWidth)
                        .height(MijickIcon.rowHit)
                        .clip(RoundedCornerShape(50))
                        .semantics { contentDescription = action }
                        .combinedClickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { onSelect(mode) },
                        ),
                ) {
                    Text(
                        text = label,
                        color = tint,
                        fontSize = 14.sp,
                        // No weight change: SemiBold renders with different metrics on some
                        // devices and lifts the selected label above its siblings.
                        fontWeight = FontWeight.Normal,
                    )
                }
            }
        }
    }
}

/** Above this system font scale the three fixed-width labels no longer fit and the row scrolls. */
private const val EXTREME_FONT_SCALE = 1.3f

/**
 * Zoom preset row built from the device's real lenses (`1x` … `5x`, plus `0.5x` when an ultra-wide
 * exists). Tap selects a preset; long-press opens the fine-zoom slider for that preset.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MijickZoomControl(
    presets: List<Float>,
    factor: Float,
    enabled: Boolean,
    onSelect: (Float) -> Unit,
    onFineZoom: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (presets.isEmpty()) return
    val colors = LocalMijickColors.current
    val nearest = ZoomPresets.nearest(presets, factor)
    var showSlider by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (showSlider) {
            val min = ZoomPresets.minFactor(presets)
            val max = ZoomPresets.maxFactor(presets)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .width(220.dp)
                    .clip(RoundedCornerShape(50))
                    // 65 % black: at 50 % the label washes out over a bright viewfinder.
                    .background(colors.backgroundPrimary65)
                    .padding(horizontal = 12.dp),
            ) {
                Text(
                    text = ZoomPresets.label(factor),
                    color = colors.backgroundInverted,
                    fontSize = 12.sp,
                    modifier = Modifier.width(34.dp),
                )
                Slider(
                    value = factor.coerceIn(min, max),
                    onValueChange = onFineZoom,
                    valueRange = min..max,
                    enabled = enabled,
                    colors = SliderDefaults.colors(
                        thumbColor = colors.backgroundInverted,
                        activeTrackColor = colors.backgroundInverted,
                        inactiveTrackColor = colors.textTertiary,
                    ),
                    modifier = Modifier.weight(1f),
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                // 65 % black: at 50 % the label washes out over a bright viewfinder.
                .background(colors.backgroundPrimary65)
                // No vertical padding: the 44 dp nodes make the capsule 44 dp tall, exactly the
                // height of the reserved zoom slot.
                .padding(horizontal = 6.dp),
        ) {
            presets.forEach { preset ->
                val active = nearest == preset
                // Fixed 44 dp touch target with no row spacing: neighbouring targets tile, so the
                // capsule width never changes with which preset is selected.
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(MijickIcon.rowHit)
                        .combinedClickable(
                            enabled = enabled,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {
                                showSlider = false
                                onSelect(preset)
                            },
                            onLongClick = {
                                showSlider = true
                                onSelect(preset)
                            },
                        ),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(if (active) 34.dp else 30.dp)
                            .clip(CircleShape)
                            .background(
                                if (active) colors.backgroundInverted
                                else colors.backgroundSecondary
                            ),
                    ) {
                        Text(
                            text = ZoomPresets.label(preset),
                            color = if (active) colors.backgroundPrimary
                            else colors.backgroundInverted,
                            fontSize = if (active) 12.sp else 11.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }
        }
    }
}
