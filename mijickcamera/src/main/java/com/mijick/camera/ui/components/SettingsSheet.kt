package com.mijick.camera.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mijick.camera.R
import com.mijick.camera.theme.LocalMijickColors

/**
 * Minimal camera settings sheet: secondary, non-shot-critical options live here instead of the
 * top bar. Quick-shoot controls (torch, motion, flash) stay on the chrome.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CameraSettingsSheet(
    model: CameraChromeModel,
    visibility: CameraBarVisibility,
    onDismiss: () -> Unit,
    onGridChange: (Boolean) -> Unit,
    onMirrorChange: (Boolean) -> Unit,
) {
    val colors = LocalMijickColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val showGrid = visibility.grid
    val showMirror = visibility.mirror && model.canMirror

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.backgroundSecondary,
        contentColor = colors.backgroundInverted,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 10.dp)
                    .size(width = 36.dp, height = 4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(colors.textTertiary),
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 24.dp, end = 24.dp, bottom = 32.dp),
        ) {
            Text(
                text = stringResource(R.string.mijick_camera_settings),
                color = colors.backgroundInverted,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(bottom = 4.dp),
            )
            if (showGrid || showMirror) {
                SettingsSectionLabel(stringResource(R.string.mijick_camera_settings_viewfinder))
                if (showGrid) {
                    SettingSwitchRow(
                        title = stringResource(R.string.mijick_camera_grid),
                        checked = model.isGridVisible,
                        onCheckedChange = onGridChange,
                    )
                }
                if (showMirror) {
                    SettingSwitchRow(
                        title = stringResource(R.string.mijick_camera_mirror),
                        checked = model.isMirrored,
                        onCheckedChange = onMirrorChange,
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsSectionLabel(text: String) {
    val colors = LocalMijickColors.current
    Text(
        text = text.uppercase(),
        color = colors.textTertiary,
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 1.sp,
        modifier = Modifier.padding(top = 20.dp, bottom = 4.dp),
    )
}

@Composable
private fun SettingSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null,
) {
    val colors = LocalMijickColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(vertical = 12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = colors.backgroundInverted,
                fontSize = 15.sp,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    color = colors.textTertiary,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = colors.backgroundPrimary,
                checkedTrackColor = colors.backgroundYellow,
                uncheckedThumbColor = colors.textTertiary,
                uncheckedTrackColor = colors.backgroundPrimary50,
                uncheckedBorderColor = colors.textTertiary,
            ),
        )
    }
}
