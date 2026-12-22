package com.mijick.camera.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mijick.camera.R
import com.mijick.camera.core.CameraFlashMode
import com.mijick.camera.core.CameraLightMode
import com.mijick.camera.core.CameraManagerAttributes
import com.mijick.camera.core.CameraOutputType
import com.mijick.camera.core.CameraPosition
import com.mijick.camera.core.DeviceOrientation
import com.mijick.camera.core.RecordingTime
import com.mijick.camera.theme.LocalMijickColors
import com.mijick.camera.theme.MijickIcon
import com.mijick.camera.theme.MijickMotion
import com.mijick.camera.theme.MijickSpace
import com.mijick.camera.theme.MijickType

/**
 * Everything the camera bars read, independent of who owns the session.
 *
 * Both the single-camera screen and the dual-photo screen project their own state into this, so one
 * bar implementation serves both and the chrome cannot drift between modes. The recording timer is
 * intentionally absent: it lives in its own leaf composable reading only the seconds state, and
 * capture pulses stay out of the bar inputs.
 */
@Immutable
internal data class CameraChromeModel(
    val outputType: CameraOutputType = CameraOutputType.PHOTO,
    val deviceOrientation: DeviceOrientation = DeviceOrientation.PORTRAIT,
    val isSessionRunning: Boolean = false,
    val isRecording: Boolean = false,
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
    /** A capture is in flight; the shutter is disabled and the spinner overlay shows. */
    val isCapturing: Boolean = false,
    /** A Motion Snapshot sidecar is still encoding; the gallery thumb shows a spinner. */
    val isMotionPending: Boolean = false,
    val zoomPresets: List<Float> = emptyList(),
    val zoomFactor: Float = 1f,
)

internal fun CameraManagerAttributes.toChromeModel(): CameraChromeModel = CameraChromeModel(
    outputType = outputType,
    deviceOrientation = deviceOrientation,
    isSessionRunning = isSessionRunning,
    isRecording = isRecording,
    isFlipping = isFlipping,
    isGridVisible = isGridVisible,
    flashMode = flashMode,
    isFlashAvailable = isFlashAvailable,
    lightMode = lightMode,
    hasLight = isFlashAvailable,
    isMirrored = mirrorOutput,
    canMirror = cameraPosition == CameraPosition.FRONT,
    isMotionEnabled = isMotionEnabled,
    isCapturing = isCapturing,
    isMotionPending = pendingMotionBaseNames.isNotEmpty(),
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
)

/** Modes offered by the row, in display order. */
internal val CameraModes: List<CameraOutputType> = listOf(
    CameraOutputType.PHOTO,
    CameraOutputType.VIDEO,
    CameraOutputType.DUAL,
)

/** Height of the shutter row; the zoom/mode stack is anchored this far above the screen edge. */
private val BottomRowHeight = 72.dp

/** Gap between the mode row and the shutter row (was the `offset(y = -104)` magic number). */
private val ModeToShutterGap = 32.dp

/** Gap between the zoom capsule and the mode row. */
private val ZoomModeGap = 6.dp

/** Diameter of the recording dot next to the timer. */
private val RecordingDot = 8.dp

/**
 * Port of `DefaultCameraScreen+TopBar.swift`: recording time centred, controls trailing.
 * [leading] hosts mode-specific controls (the dual AUTO/MANUAL pill) without the top bar knowing
 * about them.
 */
@Composable
internal fun CameraTopBar(
    model: CameraChromeModel,
    recordingSeconds: State<Int>,
    iconAngle: Float,
    visibility: CameraBarVisibility,
    onLight: () -> Unit,
    onFlash: () -> Unit,
    onMotion: () -> Unit = {},
    onSettings: () -> Unit = {},
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
) {
    val colors = LocalMijickColors.current
    // The gutter is measured to the visual circle: the 48 dp hit box bleeds 8 dp past the 32 dp one.
    val edge = MijickSpace.chromeEdgeTop - (MijickIcon.topHit - MijickIcon.top) / 2

    Box(
        modifier = modifier
            .background(colors.backgroundPrimary80)
            .statusBarsPadding()
            .padding(bottom = MijickSpace.sm, start = edge, end = edge)
            // Fixed content height: starting or stopping a recording must not resize the bar.
            .height(MijickSpace.topBarContent),
    ) {
        if (model.isRecording) {
            RecordingTimer(
                seconds = recordingSeconds,
                modifier = Modifier.align(Alignment.Center),
            )
        } else {
            // Settings sits at the far left; the mode-specific leading content (Dual pill) follows it.
            // Row spacing is only the 4 dp that lands the settings-to-pill gap on 12 dp: the 48 dp
            // hit boxes already leave 16 dp between two adjacent 32 dp circles.
            Row(
                horizontalArrangement = Arrangement.spacedBy(MijickSpace.xs),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.align(Alignment.CenterStart),
            ) {
                MijickTopButton(
                    icon = painterResource(R.drawable.mijick_icon_settings),
                    contentDescription = stringResource(R.string.mijick_camera_settings),
                    iconTint = colors.backgroundInverted,
                    backgroundColor = colors.backgroundSecondary,
                    rotationDegrees = iconAngle,
                    onClick = onSettings,
                )
                leading?.invoke()
            }
        }

        // Stays on screen while recording: the torch is exactly what a clip needs.
        Row(
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            if (
                visibility.light &&
                model.hasLight &&
                model.isSessionRunning &&
                model.outputType == CameraOutputType.VIDEO
            ) {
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
                    iconTint = if (model.flashMode == CameraFlashMode.ON) {
                        colors.backgroundYellow
                    } else {
                        colors.backgroundInverted
                    },
                    backgroundColor = colors.backgroundSecondary,
                    rotationDegrees = iconAngle,
                    onClick = onFlash,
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
        }
    }
}

/**
 * Leaf timer: reads only the recording seconds so one tick never recomposes the top bar.
 * The red dot marks the clip as live; tabular digits keep its width from jittering per tick.
 */
@Composable
private fun RecordingTimer(
    seconds: State<Int>,
    modifier: Modifier = Modifier,
) {
    val colors = LocalMijickColors.current
    val time = RecordingTime.format(seconds.value)
    val timeLabel = stringResource(R.string.mijick_camera_recording_time, time)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.semantics { contentDescription = timeLabel },
    ) {
        Box(
            modifier = Modifier
                .size(RecordingDot)
                .clip(CircleShape)
                .background(colors.backgroundRed),
        )
        Spacer(modifier = Modifier.width(MijickSpace.sm))
        Text(
            text = time,
            style = LocalTextStyle.current.copy(
                color = colors.backgroundInverted,
                fontSize = MijickType.title,
                fontWeight = FontWeight.Medium,
                fontFeatureSettings = "tnum",
            ),
        )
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
    val scrimAlpha by animateFloatAsState(
        targetValue = if (model.outputType == CameraOutputType.VIDEO) 1f else 0f,
        animationSpec = tween(MijickMotion.stateTweenMs),
        label = "bottomScrim",
    )
    Box(modifier = modifier) {
        // Video's 9:16 viewfinder runs behind the controls; fade a dark gradient in so the
        // zoom capsule, mode row and shutter stay legible over the live preview.
        Box(
            Modifier
                .matchParentSize()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            Color.Transparent,
                            colors.backgroundPrimary.copy(alpha = 0.9f * scrimAlpha),
                        ),
                    ),
                ),
        )
        Box(
            modifier = Modifier
                .navigationBarsPadding()
                .padding(
                    bottom = MijickSpace.xl,
                    start = MijickSpace.chromeEdgeBottom,
                    end = MijickSpace.chromeEdgeBottom,
                ),
        ) {
        // Zoom presets sit above the mode row, both above the shutter like the platform camera.
        // Both rows keep their height even when nothing renders there (Dual has no zoom, recording
        // hides the modes): without the reserved heights the stack jumps whenever a row appears.
        // Anchored from the bottom, so the shutter row sits at a fixed distance below the stack.
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(ZoomModeGap),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = BottomRowHeight + ModeToShutterGap)
                .fillMaxWidth(),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(MijickIcon.rowHit),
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
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.height(MijickIcon.rowHit),
            ) {
                if (visibility.modes && model.isSessionRunning && !model.isRecording) {
                    MijickModeSelector(
                        modes = CameraModes,
                        selected = model.outputType,
                        onSelect = onSelectMode,
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(BottomRowHeight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (visibility.gallery && galleryAvailable && model.isSessionRunning && !model.isRecording) {
                    MijickGalleryButton(
                        thumbnail = galleryThumbnail,
                        pending = model.isMotionPending,
                        contentDescription = stringResource(R.string.mijick_camera_gallery),
                        onClick = onGalleryClick,
                    )
                }
            }

            Box(contentAlignment = Alignment.Center) {
                if (visibility.capture) {
                    MijickCaptureButton(
                        isRecording = model.isRecording,
                        enabled = !model.isCapturing,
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
}
