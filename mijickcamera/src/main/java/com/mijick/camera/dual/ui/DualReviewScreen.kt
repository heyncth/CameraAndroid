package com.mijick.camera.dual.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mijick.camera.R
import com.mijick.camera.dual.DualCaptureResult
import com.mijick.camera.theme.LocalMijickColors
import com.mijick.camera.ui.components.MijickCloseButton

/**
 * Review screen (`docs/dual_photo.md` §8): the untouched originals, the combined image, the delta
 * banner when the two frames drifted, and Retake / Save all.
 */
@Composable
internal fun DualReviewScreen(
    result: DualCaptureResult,
    saving: Boolean,
    message: String?,
    onRetake: () -> Unit,
    onClose: () -> Unit,
    onSaveAll: () -> Unit,
) {
    val colors = LocalMijickColors.current
    var showCombined by remember { mutableStateOf(result.combined != null) }
    val deltaWarning = stringResource(R.string.mijick_dual_delta_warning)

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
                onClick = onClose,
            )
            Text(
                text = stringResource(R.string.mijick_dual_title),
                color = colors.backgroundInverted,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }

        if (result.isPartial) {
            Banner(
                text = stringResource(R.string.mijick_dual_partial),
                color = colors.backgroundYellow,
            )
        }
        // Policy is decided in the manager: sequential tier, trusted timestamps, threshold exceeded.
        if (result.showDeltaWarning) result.deltaMs?.let { deltaMs ->
            Banner(
                text = String.format(deltaWarning, String.format("%.1f", deltaMs / 1000f)),
                color = colors.backgroundYellow,
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            ReviewTab(
                label = stringResource(R.string.mijick_dual_originals),
                active = !showCombined,
                modifier = Modifier.weight(1f),
                onClick = { showCombined = false },
            )
            ReviewTab(
                label = stringResource(R.string.mijick_dual_combined),
                active = showCombined,
                enabled = result.combined != null,
                modifier = Modifier.weight(1f),
                onClick = { showCombined = true },
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            val combined = result.combined
            if (showCombined && combined != null) {
                Image(
                    bitmap = remember(combined) { combined.asImageBitmap() },
                    contentDescription = stringResource(R.string.mijick_dual_combined),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(16.dp)),
                )
            } else {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    result.back?.let { image ->
                        OriginalPanel(
                            bitmap = remember(image) { image.bitmap.asImageBitmap() },
                            label = stringResource(R.string.mijick_dual_back),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    result.front?.let { image ->
                        OriginalPanel(
                            bitmap = remember(image) { image.bitmap.asImageBitmap() },
                            label = stringResource(R.string.mijick_dual_selfie),
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        message?.let { text ->
            Text(
                text = text,
                color = colors.backgroundInverted,
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 8.dp),
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 16.dp),
        ) {
            TextButton(onClick = onRetake, enabled = !saving) {
                Text(
                    text = stringResource(R.string.mijick_dual_retake),
                    color = if (saving) colors.textTertiary else colors.backgroundInverted,
                    fontSize = 15.sp,
                )
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (saving) colors.backgroundSecondary else colors.backgroundInverted)
                    .clickable(enabled = !saving) { onSaveAll() }
                    .padding(horizontal = 28.dp, vertical = 12.dp),
            ) {
                if (saving) {
                    CircularProgressIndicator(
                        color = colors.backgroundInverted,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(20.dp),
                    )
                } else {
                    Text(
                        text = stringResource(R.string.mijick_dual_save_all),
                        color = colors.backgroundPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun Banner(text: String, color: androidx.compose.ui.graphics.Color) {
    val colors = LocalMijickColors.current
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(colors.backgroundSecondary)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(text = text, color = color, fontSize = 12.sp)
    }
}

@Composable
private fun ReviewTab(
    label: String,
    active: Boolean,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = LocalMijickColors.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(if (active) colors.backgroundInverted else colors.backgroundSecondary)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 8.dp),
    ) {
        Text(
            text = label,
            color = when {
                active -> colors.backgroundPrimary
                enabled -> colors.backgroundInverted
                else -> colors.textTertiary
            },
            fontSize = 13.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

@Composable
private fun OriginalPanel(
    bitmap: androidx.compose.ui.graphics.ImageBitmap,
    label: String,
    modifier: Modifier = Modifier,
) {
    val colors = LocalMijickColors.current
    Column(modifier = modifier) {
        Image(
            bitmap = bitmap,
            contentDescription = label,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(3f / 4f)
                .clip(RoundedCornerShape(14.dp)),
        )
        Text(
            text = label,
            color = colors.textTertiary,
            fontSize = 12.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp),
        )
    }
}
