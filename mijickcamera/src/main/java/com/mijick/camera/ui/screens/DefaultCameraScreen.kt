package com.mijick.camera.ui.screens

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mijick.camera.core.CameraOutputType
import com.mijick.camera.core.DeviceOrientation
import com.mijick.camera.core.next
import com.mijick.camera.manager.CameraManager
import com.mijick.camera.theme.LocalMijickColors
import com.mijick.camera.theme.MijickMotion
import com.mijick.camera.ui.components.CameraBarVisibility
import com.mijick.camera.ui.components.CameraBottomBar
import com.mijick.camera.ui.components.CameraTopBar
import com.mijick.camera.ui.components.CaptureBlinkOverlay
import com.mijick.camera.ui.components.CaptureProgressOverlay
import com.mijick.camera.ui.components.CameraPreview
import com.mijick.camera.ui.components.CameraSettingsSheet
import com.mijick.camera.ui.components.toChromeModel
import com.mijick.camera.ui.screens.gallery.rememberGalleryBitmap
import kotlinx.coroutines.delay

/** iOS `DefaultCameraScreen.Config`: per-button visibility flags. */
data class DefaultScreenButtonsConfig(
    val captureButtonAllowed: Boolean = true,
    val cameraOutputSwitchAllowed: Boolean = true,
    val cameraPositionButtonAllowed: Boolean = true,
    val flashButtonAllowed: Boolean = true,
    val lightButtonAllowed: Boolean = true,
    val flipButtonAllowed: Boolean = true,
    val gridButtonAllowed: Boolean = true,
    val motionButtonAllowed: Boolean = true,
    val galleryButtonAllowed: Boolean = true,
    val onGalleryClick: (() -> Unit)? = null,
    val galleryThumbnail: ImageBitmap? = null,
)

/**
 * Port of `DefaultCameraScreen.swift` + `TopBar` / `BottomBar` / `CameraOutputSwitch` / `CaptureButton`.
 * The error card renders inside the preview area so the camera bars stay visible and usable.
 *
 * The bars themselves come from [com.mijick.camera.ui.components.CameraChrome], shared with the dual
 * screen, so switching between Photo, Video and Dual never changes the chrome.
 */
@Composable
fun DefaultCameraScreen(
    manager: CameraManager,
    closeMCameraAction: () -> Unit,
    config: DefaultScreenButtonsConfig = DefaultScreenButtonsConfig(),
    modifier: Modifier = Modifier,
) {
    val stateFlowState = manager.attributes.collectAsStateWithLifecycle()
    val state by stateFlowState
    val galleryState by manager.gallery.state.collectAsStateWithLifecycle()
    val colors = LocalMijickColors.current
    val iconAngle = if (manager.isOrientationLocked) state.deviceOrientation.angleDegrees else 0f
    val galleryLoader = manager.gallery.thumbnailLoader()
    val coverThumbnail = rememberGalleryBitmap(galleryState.cover, galleryLoader, 256)
    val galleryAvailable = galleryState.isConfigured || config.onGalleryClick != null

    // Derived from the State object, not the delegated value: only a change in the fields the
    // bars read (not recording ticks or capturePulse) produces a new chrome model.
    val chrome by remember(stateFlowState) {
        derivedStateOf { stateFlowState.value.toChromeModel() }
    }
    val recordingSeconds = remember(stateFlowState) {
        derivedStateOf { stateFlowState.value.recordingTimeSeconds }
    }
    val visibility = remember(config) {
        CameraBarVisibility(
            capture = config.captureButtonAllowed,
            modes = config.cameraOutputSwitchAllowed,
            gallery = config.galleryButtonAllowed,
            flip = config.cameraPositionButtonAllowed,
            flash = config.flashButtonAllowed,
            light = config.lightButtonAllowed,
            grid = config.gridButtonAllowed,
            mirror = config.flipButtonAllowed,
            motion = config.motionButtonAllowed,
        )
    }

    val isPortrait = state.deviceOrientation == DeviceOrientation.PORTRAIT ||
        state.deviceOrientation == DeviceOrientation.PORTRAIT_UPSIDE_DOWN
    // Photo/Dual keep the 4:3 sensor frame; Video uses 16:9 so the viewfinder matches the
    // recorded MP4. TopCenter + the animated aspect makes the frame grow downward only.
    val targetViewfinderAspect = when {
        state.outputType == CameraOutputType.VIDEO && isPortrait -> 9f / 16f
        state.outputType == CameraOutputType.VIDEO -> 16f / 9f
        isPortrait -> 3f / 4f
        else -> 4f / 3f
    }
    val viewfinderAspect by animateFloatAsState(
        targetValue = targetViewfinderAspect,
        animationSpec = tween(MijickMotion.stateTweenMs),
        label = "viewfinderAspect",
    )
    val chromeVisible = state.isSessionRunning || state.error != null
    var showSettings by rememberSaveable { mutableStateOf(false) }

    // The blink is instant feedback; the spinner only appears when the capture is still running
    // after a short delay, so fast photos never flash a spinner.
    var showCaptureProgress by remember { mutableStateOf(false) }
    LaunchedEffect(state.isCapturing) {
        if (state.isCapturing) {
            delay(CAPTURE_SPINNER_DELAY_MS)
            showCaptureProgress = true
        } else {
            showCaptureProgress = false
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.backgroundPrimary),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            if (chromeVisible) {
                CameraTopBar(
                    model = chrome,
                    recordingSeconds = recordingSeconds,
                    iconAngle = iconAngle,
                    visibility = visibility,
                    onLight = { manager.setLightMode() },
                    onFlash = { manager.setFlashMode(state.flashMode.next()) },
                    onMotion = { manager.setMotionEnabled(!state.isMotionEnabled) },
                    onSettings = { showSettings = true },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                val previewModifier = Modifier
                    .align(Alignment.TopCenter)
                    .aspectRatio(
                        ratio = viewfinderAspect,
                        matchHeightConstraintsFirst = !isPortrait,
                    )
                CameraPreview(
                    manager = manager,
                    state = state,
                    modifier = previewModifier,
                )
                CaptureBlinkOverlay(
                    trigger = state.capturePulse,
                    modifier = previewModifier,
                )
                CaptureProgressOverlay(
                    visible = showCaptureProgress,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        if (chromeVisible) {
            CameraBottomBar(
                model = chrome,
                iconAngle = iconAngle,
                visibility = visibility,
                // Selecting DUAL unfocuses this screen: MCamera hands the session to DualPhotoManager.
                onSelectMode = { manager.setOutputType(it) },
                onCapture = { manager.captureOutput() },
                onFlip = { manager.setCameraPosition() },
                onZoom = { manager.setZoomFactor(it) },
                galleryAvailable = galleryAvailable,
                galleryThumbnail = config.galleryThumbnail ?: coverThumbnail,
                onGalleryClick = config.onGalleryClick ?: { manager.gallery.open() },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth(),
            )
        }

        if (showSettings && chromeVisible) {
            CameraSettingsSheet(
                model = chrome,
                visibility = visibility,
                onDismiss = { showSettings = false },
                onGridChange = { manager.setGridVisibility(it) },
                onMirrorChange = { manager.setMirrorOutput(it) },
            )
        }
    }
}

/** How long a capture must still run before the spinner overlay appears. */
private const val CAPTURE_SPINNER_DELAY_MS = 250L
