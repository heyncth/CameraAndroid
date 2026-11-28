package com.mijick.camera.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mijick.camera.R
import com.mijick.camera.core.MCameraError
import com.mijick.camera.theme.LocalMijickColors
import com.mijick.camera.theme.MijickCameraTheme

/**
 * Port of `DefaultCameraErrorScreen.swift` rendered as a non-blocking card inside the live camera
 * screen (permission invariant: the screen itself is never replaced by a permission gate).
 */
@Composable
fun DefaultErrorCard(
    error: MCameraError,
    closeMCameraAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalMijickColors.current
    val context = LocalContext.current
    val title = when (error) {
        MCameraError.MICROPHONE_PERMISSIONS_NOT_GRANTED -> stringResource(R.string.mijick_camera_error_enable_microphone_access)
        MCameraError.CAMERA_PERMISSIONS_NOT_GRANTED -> stringResource(R.string.mijick_camera_error_enable_camera_access)
        MCameraError.CANNOT_SETUP_CAMERA -> stringResource(R.string.mijick_camera_error_cannot_setup_camera)
        MCameraError.CAPTURE_FAILED -> stringResource(R.string.mijick_camera_error_capture_failed)
    }
    val description = when (error) {
        MCameraError.MICROPHONE_PERMISSIONS_NOT_GRANTED -> stringResource(R.string.mijick_camera_error_microphone_description)
        MCameraError.CAMERA_PERMISSIONS_NOT_GRANTED -> stringResource(R.string.mijick_camera_error_camera_description)
        MCameraError.CANNOT_SETUP_CAMERA -> stringResource(R.string.mijick_camera_error_cannot_setup_camera_description)
        MCameraError.CAPTURE_FAILED -> stringResource(R.string.mijick_camera_error_capture_failed_description)
    }
    // Only a denied permission is fixable in Settings; a failed capture is not.
    val showSettings = error == MCameraError.CAMERA_PERMISSIONS_NOT_GRANTED ||
        error == MCameraError.MICROPHONE_PERMISSIONS_NOT_GRANTED

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(colors.backgroundPrimary80)
            .padding(horizontal = 24.dp, vertical = 28.dp),
    ) {
        Text(
            text = title,
            color = MaterialTheme.colorScheme.onBackground,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        )
        Text(
            text = description,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 16.sp,
            lineHeight = 22.sp,
            textAlign = TextAlign.Center,
        )
        if (showSettings) {
            TextButton(
                onClick = {
                    val intent = Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(intent) }
                },
            ) {
                Text(
                    text = stringResource(R.string.mijick_camera_open_settings),
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        TextButton(onClick = closeMCameraAction) {
            Text(
                text = stringResource(R.string.mijick_camera_close),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 14.sp,
            )
        }
    }
}

@Preview(showBackground = true, widthDp = 360)
@Composable
private fun DefaultErrorCardPreview() {
    MijickCameraTheme {
        DefaultErrorCard(error = MCameraError.CAMERA_PERMISSIONS_NOT_GRANTED, closeMCameraAction = {})
    }
}
