package com.mijick.camera.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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

/**
 * Horizontal, scrollable mode row that keeps the active mode under the middle of the viewfinder.
 * Selected mode is white, the rest are gray; tapping a mode scrolls it back to the centre.
 */
@Composable
internal fun MijickModeSelector(
    modes: List<CameraOutputType>,
    selected: CameraOutputType,
    onSelect: (CameraOutputType) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalMijickColors.current
    val state = rememberLazyListState()
    // 64dp keeps all three modes inside the 348dp bottom-bar viewport; 84dp clipped DUAL.
    val itemWidth = 64.dp

    // Only scroll on an actual change, so the user can still swipe the row freely.
    LaunchedEffect(selected, modes) {
        val index = modes.indexOf(selected)
        if (index >= 0) state.animateScrollToItem(index)
    }

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val sidePadding = ((maxWidth - itemWidth) / 2).coerceAtLeast(0.dp)
        LazyRow(
            state = state,
            contentPadding = PaddingValues(horizontal = sidePadding),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .height(36.dp),
        ) {
            items(modes.size) { index ->
                val mode = modes[index]
                val active = mode == selected
                val tint by animateColorAsState(
                    targetValue = if (active) colors.backgroundInverted else colors.textTertiary,
                    animationSpec = tween(180),
                    label = "modeTint",
                )
                val scale by animateFloatAsState(
                    targetValue = if (active) 1f else 0.92f,
                    animationSpec = tween(180),
                    label = "modeScale",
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
                        .height(36.dp)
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
                        fontSize = (14f * scale).sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}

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
                    .background(colors.backgroundPrimary50)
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
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(colors.backgroundPrimary50)
                .padding(horizontal = 6.dp, vertical = 5.dp),
        ) {
            presets.forEach { preset ->
                val active = nearest == preset
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(if (active) 34.dp else 30.dp)
                        .clip(CircleShape)
                        .background(
                            if (active) colors.backgroundInverted else colors.backgroundSecondary
                        )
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
                    Text(
                        text = ZoomPresets.label(preset),
                        color = if (active) colors.backgroundPrimary else colors.backgroundInverted,
                        fontSize = if (active) 12.sp else 11.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}
