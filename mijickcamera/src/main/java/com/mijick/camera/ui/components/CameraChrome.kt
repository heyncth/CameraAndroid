package com.mijick.camera.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mijick.camera.R
import com.mijick.camera.core.CameraFlashMode
import com.mijick.camera.core.CameraLightMode
import com.mijick.camera.core.CameraManagerAttributes
import com.mijick.camera.core.CameraOutputType
import com.mijick.camera.core.CameraPosition
import com.mijick.camera.core.DeviceOrientation
import com.mijick.camera.core.RecordingTime
import com.mijick.camera.enhance.EnhanceMode
import com.mijick.camera.theme.LocalMijickColors

/**
 * Everything the camera bars read, independent of who owns the session.
 *
 * Both the single-camera screen and the dual-photo screen project their own state into this, so one
 * bar implementation serves both and the chrome cannot drift between modes.
 */
internal data class CameraChromeModel(
    val outputType: CameraOutputType = CameraOutputType.PHOTO,
    val deviceOrientation: DeviceOrientation = DeviceOrientation.PORTRAIT,
    val isSessionRunning: Boolean = false,
    val isRecording: Boolean = false,
    val recordingTimeSeconds: Int = 0,
    val isFlipping: Boolean = false,
    val isGridVisible: Boolean = true,
    val flashMode: CameraFlashMode = CameraFlashMode.OFF,
    val isFlashAvailable: Boolean = false,
    val lightMode: CameraLightMode = CameraLightMode.OFF,
    val hasLight: Boolean = false,
    /** Mirrored selfie output toggle; only shown when [canMirror]. */
    val isMirrored: Boolean = false,
    val canMirror: Boolean = false,
    /** Motion Snapshot sidecar capture on/off (Photo mode only). */
    val isMotionEnabled: Boolean = false,
    /** VIVID auto-enhance on/off; NATURAL is always on underneath (docs/auto_enhance.md). */
    val isVivid: Boolean = false,
    val zoomPresets: List<Float> = emptyList(),
    val zoomFactor: Float = 1f,
)

internal fun CameraManagerAttributes.toChromeModel(): CameraChromeModel = CameraChromeModel(
    outputType = outputType,
    deviceOrientation = deviceOrientation,
    isSessionRunning = isSessionRunning,
    isRecording = isRecording,
    recordingTimeSeconds = recordingTimeSeconds,
    isFlipping = isFlipping,
    isGridVisible = isGridVisible,
    flashMode = flashMode,
    isFlashAvailable = isFlashAvailable,
    lightMode = lightMode,
    hasLight = isFlashAvailable,
    isMirrored = mirrorOutput,
    canMirror = cameraPosition == CameraPosition.FRONT,
    isMotionEnabled = isMotionEnabled,
    isVivid = enhanceMode == EnhanceMode.VIVID,
    zoomPresets = zoomPresets,
    zoomFactor = zoomFactor,
)

/** Per-button visibility. Each screen turns its own configuration into one of these. */
internal data class CameraBarVisibility(
    val capture: Boolean = true,
    val zoom: Boolean = true,
    val modes: Boolean = true,
    val gallery: Boolean = true,
    val flip: Boolean = true,
    val flash: Boolean = true,
    val light: Boolean = true,
    val grid: Boolean = true,
    val mirror: Boolean = true,
    val motion: Boolean = true,
    val enhance: Boolean = true,
)

/** Modes offered by the row, in display order. */
internal val CameraModes: List<CameraOutputType> = listOf(
    CameraOutputType.PHOTO,
    CameraOutputType.VIDEO,
    CameraOutputType.DUAL,
)

/**
 * Port of `DefaultCameraScreen+TopBar.swift`: recording time centred, controls trailing.
 * [leading] hosts mode-specific controls (the dual AUTO/MANUAL pill) without the top bar knowing
 * about them.
 */
@Composable
internal fun CameraTopBar(
    model: CameraChromeModel,
    iconAngle: Float,
    visibility: CameraBarVisibility,
    onLight: () -> Unit,
    onGrid: () -> Unit,
    onMirror: () -> Unit,
    onFlash: () -> Unit,
    onMotion: () -> Unit = {},
    onEnhance: () -> Unit = {},
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
) {
    val colors = LocalMijickColors.current
    val statusBarPadding = if (
        model.deviceOrientation == DeviceOrientation.PORTRAIT ||
        model.deviceOrientation == DeviceOrientation.PORTRAIT_UPSIDE_DOWN
    ) 40.dp else 20.dp

    Box(
        modifier = modifier
            .background(colors.backgroundPrimary80)
            .padding(top = statusBarPadding, bottom = 8.dp, start = 12.dp, end = 20.dp),
    ) {
        if (model.isRecording) {
            val time = RecordingTime.format(model.recordingTimeSeconds)
            val timeLabel = stringResource(R.string.mijick_camera_recording_time, time)
            Text(
                text = time,
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 20.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .align(Alignment.Center)
                    .semantics { contentDescription = timeLabel },
            )
        }

        if (!model.isRecording) {
            leading?.let { content ->
                Box(
                    modifier = Modifier.align(Alignment.CenterStart),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    content()
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.align(Alignment.CenterEnd),
            ) {
                if (visibility.light && model.hasLight && model.isSessionRunning) {
                    MijickTopButton(
                        icon = painterResource(R.drawable.mijick_icon_light),
                        contentDescription = stringResource(R.string.mijick_camera_light),
                        iconTint = if (model.lightMode == CameraLightMode.ON) {
                            colors.backgroundYellow
                        } else {
                            colors.backgroundInverted
                        },
                        backgroundColor = colors.backgroundSecondary,
                        rotationDegrees = iconAngle,
                        onClick = onLight,
                    )
                }
                if (visibility.grid) {
                    MijickTopButton(
                        icon = painterResource(
                            if (model.isGridVisible) R.drawable.mijick_icon_grid_on
                            else R.drawable.mijick_icon_grid_off
                        ),
                        contentDescription = stringResource(R.string.mijick_camera_grid),
                        stateDescription = stringResource(
                            if (model.isGridVisible) R.string.mijick_camera_grid_on
                            else R.string.mijick_camera_grid_off
                        ),
                        iconTint = colors.backgroundInverted,
                        backgroundColor = colors.backgroundSecondary,
                        rotationDegrees = iconAngle,
                        onClick = onGrid,
                    )
                }
                if (visibility.mirror && model.canMirror) {
                    MijickTopButton(
                        icon = painterResource(
                            if (model.isMirrored) R.drawable.mijick_icon_flip_on
                            else R.drawable.mijick_icon_flip_off
                        ),
                        contentDescription = stringResource(R.string.mijick_camera_mirror),
                        iconTint = colors.backgroundInverted,
                        backgroundColor = colors.backgroundSecondary,
                        rotationDegrees = iconAngle,
                        onClick = onMirror,
                    )
                }
                if (
                    visibility.motion &&
                    model.outputType == CameraOutputType.PHOTO &&
                    model.isSessionRunning
                ) {
                    MijickTopButton(
                        icon = painterResource(
                            if (model.isMotionEnabled) R.drawable.mijick_icon_motion_on
                            else R.drawable.mijick_icon_motion_off
                        ),
                        contentDescription = stringResource(R.string.mijick_camera_motion),
                        stateDescription = stringResource(
                            if (model.isMotionEnabled) R.string.mijick_camera_motion_on
                            else R.string.mijick_camera_motion_off
                        ),
                        iconTint = if (model.isMotionEnabled) {
                            colors.backgroundYellow
                        } else {
                            colors.backgroundInverted
                        },
                        backgroundColor = colors.backgroundSecondary,
                        rotationDegrees = iconAngle,
                        onClick = onMotion,
                    )
                }
                if (
                    visibility.enhance &&
                    model.outputType == CameraOutputType.PHOTO &&
                    model.isSessionRunning
                ) {
                    MijickTopButton(
                        icon = painterResource(R.drawable.mijick_icon_vivid),
                        contentDescription = stringResource(R.string.mijick_camera_vivid),
                        stateDescription = stringResource(
                            if (model.isVivid) R.string.mijick_camera_vivid_on
                            else R.string.mijick_camera_vivid_off
                        ),
                        iconTint = if (model.isVivid) {
                            colors.backgroundYellow
                        } else {
                            colors.backgroundInverted
                        },
                        backgroundColor = colors.backgroundSecondary,
                        rotationDegrees = iconAngle,
                        onClick = onEnhance,
                    )
                }
                if (
                    visibility.flash &&
                    model.outputType != CameraOutputType.VIDEO &&
                    model.isFlashAvailable
                ) {
                    MijickTopButton(
                        icon = painterResource(
                            when (model.flashMode) {
                                CameraFlashMode.OFF -> R.drawable.mijick_icon_flash_off
                                CameraFlashMode.ON -> R.drawable.mijick_icon_flash_on
                                CameraFlashMode.AUTO -> R.drawable.mijick_icon_flash_auto
                            }
                        ),
                        contentDescription = stringResource(R.string.mijick_camera_flash),
                        stateDescription = stringResource(
                            when (model.flashMode) {
                                CameraFlashMode.OFF -> R.string.mijick_camera_flash_off
                                CameraFlashMode.ON -> R.string.mijick_camera_flash_on
                                CameraFlashMode.AUTO -> R.string.mijick_camera_flash_auto
                            }
                        ),
                        iconTint = colors.backgroundInverted,
                        backgroundColor = colors.backgroundSecondary,
                        rotationDegrees = iconAngle,
                        onClick = onFlash,
                    )
                }
            }
        }
    }
}

/**
 * Port of `DefaultCameraScreen+BottomBar.swift`: zoom presets and the mode row above the shutter,
 * gallery / shutter / camera switch in the main row.
 */
@Composable
internal fun CameraBottomBar(
    model: CameraChromeModel,
    iconAngle: Float,
    visibility: CameraBarVisibility,
    onSelectMode: (CameraOutputType) -> Unit,
    onCapture: () -> Unit,
    onFlip: () -> Unit,
    onZoom: (Float) -> Unit,
    galleryAvailable: Boolean,
    galleryThumbnail: ImageBitmap?,
    onGalleryClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalMijickColors.current
    Box(
        modifier = modifier.padding(bottom = 44.dp, start = 32.dp, end = 32.dp),
    ) {
        // Zoom presets sit above the mode row, both above the shutter like the platform camera.
        // The zoom row keeps its 44dp slot even when nothing renders there (Dual has no zoom):
        // without the reserved height the mode row jumps up whenever the zoom row disappears.
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .offset(y = (-104).dp)
                .fillMaxWidth(),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp),
            ) {
                if (
                    visibility.zoom &&
                    model.isSessionRunning &&
                    model.zoomPresets.isNotEmpty()
                ) {
                    MijickZoomControl(
                        presets = model.zoomPresets,
                        factor = model.zoomFactor,
                        enabled = !model.isFlipping,
                        onSelect = onZoom,
                        onFineZoom = onZoom,
                    )
                }
            }
            if (visibility.modes && model.isSessionRunning && !model.isRecording) {
                MijickModeSelector(
                    modes = CameraModes,
                    selected = model.outputType,
                    onSelect = onSelectMode,
                )
            }
        }

        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(72.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (visibility.gallery && galleryAvailable && model.isSessionRunning && !model.isRecording) {
                    MijickGalleryButton(
                        thumbnail = galleryThumbnail,
                        contentDescription = stringResource(R.string.mijick_camera_gallery),
                        onClick = onGalleryClick,
                    )
                }
            }

            Box(contentAlignment = Alignment.Center) {
                if (visibility.capture) {
                    MijickCaptureButton(
                        isRecording = model.isRecording,
                        accentColor = if (model.outputType == CameraOutputType.VIDEO) {
                            MaterialTheme.colorScheme.error
                        } else {
                            colors.backgroundInverted
                        },
                        ringColor = colors.backgroundInverted,
                        onClick = onCapture,
                    )
                }
            }

            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                if (visibility.flip && model.isSessionRunning) {
                    MijickBottomButton(
                        icon = painterResource(R.drawable.mijick_icon_change_camera),
                        contentDescription = stringResource(R.string.mijick_camera_switch_camera),
                        iconTint = colors.backgroundInverted,
                        backgroundColor = colors.backgroundSecondary,
                        rotationDegrees = iconAngle,
                        onClick = onFlip,
                    )
                }
            }
        }
    }
}
