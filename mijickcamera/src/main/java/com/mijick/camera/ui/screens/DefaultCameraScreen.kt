package com.mijick.camera.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mijick.camera.R
import com.mijick.camera.core.CameraFlashMode
import com.mijick.camera.core.CameraLightMode
import com.mijick.camera.core.CameraManagerAttributes
import com.mijick.camera.core.CameraOutputType
import com.mijick.camera.core.CameraPosition
import com.mijick.camera.core.DeviceOrientation
import com.mijick.camera.core.RecordingTime
import com.mijick.camera.core.next
import com.mijick.camera.manager.CameraManager
import com.mijick.camera.theme.LocalMijickColors
import com.mijick.camera.ui.components.CameraPreview
import com.mijick.camera.ui.components.MijickBottomButton
import com.mijick.camera.ui.components.MijickCaptureButton
import com.mijick.camera.ui.components.MijickGalleryButton
import com.mijick.camera.ui.components.MijickModeSelector
import com.mijick.camera.ui.components.MijickTopButton
import com.mijick.camera.ui.components.MijickZoomControl
import com.mijick.camera.ui.screens.gallery.rememberGalleryBitmap

/** iOS `DefaultCameraScreen.Config`: per-button visibility flags. */
data class DefaultScreenButtonsConfig(
    val captureButtonAllowed: Boolean = true,
    val cameraOutputSwitchAllowed: Boolean = true,
    val cameraPositionButtonAllowed: Boolean = true,
    val flashButtonAllowed: Boolean = true,
    val lightButtonAllowed: Boolean = true,
    val flipButtonAllowed: Boolean = true,
    val gridButtonAllowed: Boolean = true,
    val galleryButtonAllowed: Boolean = true,
    val onGalleryClick: (() -> Unit)? = null,
    val galleryThumbnail: ImageBitmap? = null,
)

/**
 * Port of `DefaultCameraScreen.swift` + `TopBar` / `BottomBar` / `CameraOutputSwitch` / `CaptureButton`.
 * The error card renders inside the preview area so the camera bars stay visible and usable.
 */
@Composable
fun DefaultCameraScreen(
    manager: CameraManager,
    closeMCameraAction: () -> Unit,
    config: DefaultScreenButtonsConfig = DefaultScreenButtonsConfig(),
    modifier: Modifier = Modifier,
) {
    val state by manager.attributes.collectAsStateWithLifecycle()
    val galleryState by manager.gallery.state.collectAsStateWithLifecycle()
    val colors = LocalMijickColors.current
    val iconAngle = if (manager.isOrientationLocked) state.deviceOrientation.angleDegrees else 0f
    val galleryLoader = manager.gallery.thumbnailLoader()
    val coverThumbnail = rememberGalleryBitmap(galleryState.cover, galleryLoader, 256)
    val galleryAvailable = galleryState.isConfigured || config.onGalleryClick != null

    val isPortrait = state.deviceOrientation == DeviceOrientation.PORTRAIT ||
        state.deviceOrientation == DeviceOrientation.PORTRAIT_UPSIDE_DOWN
    // The sensor stream is 4:3. The viewfinder keeps that aspect instead of filling the whole
    // 21:9 display, which used to crop ~36% of the frame width and look like 1.56x zoom.
    val viewfinderAspect = if (isPortrait) 3f / 4f else 4f / 3f
    val chromeVisible = state.isSessionRunning || state.error != null

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.backgroundPrimary),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            if (chromeVisible) {
                TopBar(
                    state = state,
                    config = config,
                    iconAngle = iconAngle,
                    manager = manager,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                CameraPreview(
                    manager = manager,
                    state = state,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .aspectRatio(
                            ratio = viewfinderAspect,
                            matchHeightConstraintsFirst = !isPortrait,
                        ),
                )
            }
        }

        if (chromeVisible) {
            BottomBar(
                state = state,
                config = config,
                iconAngle = iconAngle,
                manager = manager,
                galleryAvailable = galleryAvailable,
                galleryThumbnail = config.galleryThumbnail ?: coverThumbnail,
                onGalleryClick = config.onGalleryClick ?: { manager.gallery.open() },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun TopBar(
    state: CameraManagerAttributes,
    config: DefaultScreenButtonsConfig,
    iconAngle: Float,
    manager: CameraManager,
    modifier: Modifier = Modifier,
) {
    val colors = LocalMijickColors.current
    val statusBarPadding = if (
        state.deviceOrientation == DeviceOrientation.PORTRAIT ||
        state.deviceOrientation == DeviceOrientation.PORTRAIT_UPSIDE_DOWN
    ) 40.dp else 20.dp

    Box(
        modifier = modifier
            .background(colors.backgroundPrimary80)
            .padding(top = statusBarPadding, bottom = 8.dp, start = 20.dp, end = 20.dp),
    ) {
        if (state.isRecording) {
            val time = RecordingTime.format(state.recordingTimeSeconds)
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

        if (!state.isRecording) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.align(Alignment.CenterEnd),
            ) {
                if (config.lightButtonAllowed && manager.hasLight && state.isSessionRunning) {
                    MijickTopButton(
                        icon = painterResource(R.drawable.mijick_icon_light),
                        contentDescription = stringResource(R.string.mijick_camera_light),
                        iconTint = if (state.lightMode == CameraLightMode.ON) {
                            colors.backgroundYellow
                        } else {
                            colors.backgroundInverted
                        },
                        backgroundColor = colors.backgroundSecondary,
                        rotationDegrees = iconAngle,
                        onClick = { manager.setLightMode() },
                    )
                }
                if (config.gridButtonAllowed) {
                    MijickTopButton(
                        icon = painterResource(
                            if (state.isGridVisible) R.drawable.mijick_icon_grid_on
                            else R.drawable.mijick_icon_grid_off
                        ),
                        contentDescription = stringResource(R.string.mijick_camera_grid),
                        stateDescription = stringResource(
                            if (state.isGridVisible) R.string.mijick_camera_grid_on
                            else R.string.mijick_camera_grid_off
                        ),
                        iconTint = colors.backgroundInverted,
                        backgroundColor = colors.backgroundSecondary,
                        rotationDegrees = iconAngle,
                        onClick = { manager.setGridVisibility(!state.isGridVisible) },
                    )
                }
                if (config.flipButtonAllowed && state.cameraPosition == CameraPosition.FRONT) {
                    MijickTopButton(
                        icon = painterResource(
                            if (state.mirrorOutput) R.drawable.mijick_icon_flip_on
                            else R.drawable.mijick_icon_flip_off
                        ),
                        contentDescription = stringResource(R.string.mijick_camera_mirror),
                        iconTint = colors.backgroundInverted,
                        backgroundColor = colors.backgroundSecondary,
                        rotationDegrees = iconAngle,
                        onClick = { manager.setMirrorOutput(!state.mirrorOutput) },
                    )
                }
                if (config.flashButtonAllowed && state.outputType == CameraOutputType.PHOTO && manager.hasFlash) {
                    MijickTopButton(
                        icon = painterResource(
                            when (state.flashMode) {
                                CameraFlashMode.OFF -> R.drawable.mijick_icon_flash_off
                                CameraFlashMode.ON -> R.drawable.mijick_icon_flash_on
                                CameraFlashMode.AUTO -> R.drawable.mijick_icon_flash_auto
                            }
                        ),
                        contentDescription = stringResource(R.string.mijick_camera_flash),
                        stateDescription = stringResource(
                            when (state.flashMode) {
                                CameraFlashMode.OFF -> R.string.mijick_camera_flash_off
                                CameraFlashMode.ON -> R.string.mijick_camera_flash_on
                                CameraFlashMode.AUTO -> R.string.mijick_camera_flash_auto
                            }
                        ),
                        iconTint = colors.backgroundInverted,
                        backgroundColor = colors.backgroundSecondary,
                        rotationDegrees = iconAngle,
                        onClick = { manager.setFlashMode(state.flashMode.next()) },
                    )
                }
            }
        }
    }
}

@Composable
private fun BottomBar(
    state: CameraManagerAttributes,
    config: DefaultScreenButtonsConfig,
    iconAngle: Float,
    manager: CameraManager,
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
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .offset(y = (-104).dp)
                .fillMaxWidth(),
        ) {
            if (state.isSessionRunning && state.zoomPresets.isNotEmpty()) {
                MijickZoomControl(
                    presets = state.zoomPresets,
                    factor = state.zoomFactor,
                    enabled = !state.isFlipping,
                    onSelect = { manager.setZoomFactor(it) },
                    onFineZoom = { manager.setZoomFactor(it) },
                )
            }
            if (config.cameraOutputSwitchAllowed && state.isSessionRunning && !state.isRecording) {
                MijickModeSelector(
                    modes = listOf(CameraOutputType.PHOTO, CameraOutputType.VIDEO),
                    selected = state.outputType,
                    onSelect = { manager.setOutputType(it) },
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
                if (galleryAvailable && state.isSessionRunning && !state.isRecording) {
                    MijickGalleryButton(
                        thumbnail = galleryThumbnail,
                        contentDescription = stringResource(R.string.mijick_camera_gallery),
                        onClick = onGalleryClick,
                    )
                }
            }

            Box(contentAlignment = Alignment.Center) {
                if (config.captureButtonAllowed) {
                    MijickCaptureButton(
                        isRecording = state.isRecording,
                        accentColor = if (state.outputType == CameraOutputType.PHOTO) {
                            colors.backgroundInverted
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                        ringColor = colors.backgroundInverted,
                        onClick = { manager.captureOutput() },
                    )
                }
            }

            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                if (config.cameraPositionButtonAllowed && state.isSessionRunning) {
                    MijickBottomButton(
                        icon = painterResource(R.drawable.mijick_icon_change_camera),
                        contentDescription = stringResource(R.string.mijick_camera_switch_camera),
                        iconTint = colors.backgroundInverted,
                        backgroundColor = colors.backgroundSecondary,
                        rotationDegrees = iconAngle,
                        onClick = { manager.setCameraPosition() },
                    )
                }
            }
        }
    }
}

