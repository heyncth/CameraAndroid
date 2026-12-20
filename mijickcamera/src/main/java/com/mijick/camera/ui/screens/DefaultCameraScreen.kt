package com.mijick.camera.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mijick.camera.core.DeviceOrientation
import com.mijick.camera.core.next
import com.mijick.camera.enhance.EnhanceMode
import com.mijick.camera.manager.CameraManager
import com.mijick.camera.theme.LocalMijickColors
import com.mijick.camera.ui.components.CameraBarVisibility
import com.mijick.camera.ui.components.CameraBottomBar
import com.mijick.camera.ui.components.CameraTopBar
import com.mijick.camera.ui.components.CameraPreview
import com.mijick.camera.ui.components.toChromeModel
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
    val motionButtonAllowed: Boolean = true,
    val enhanceButtonAllowed: Boolean = true,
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
    val state by manager.attributes.collectAsStateWithLifecycle()
    val galleryState by manager.gallery.state.collectAsStateWithLifecycle()
    val colors = LocalMijickColors.current
    val iconAngle = if (manager.isOrientationLocked) state.deviceOrientation.angleDegrees else 0f
    val galleryLoader = manager.gallery.thumbnailLoader()
    val coverThumbnail = rememberGalleryBitmap(galleryState.cover, galleryLoader, 256)
    val galleryAvailable = galleryState.isConfigured || config.onGalleryClick != null

    val chrome = remember(state) { state.toChromeModel() }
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
            enhance = config.enhanceButtonAllowed,
        )
    }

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
                CameraTopBar(
                    model = chrome,
                    iconAngle = iconAngle,
                    visibility = visibility,
                    onLight = { manager.setLightMode() },
                    onGrid = { manager.setGridVisibility(!state.isGridVisible) },
                    onMirror = { manager.setMirrorOutput(!state.mirrorOutput) },
                    onFlash = { manager.setFlashMode(state.flashMode.next()) },
                    onMotion = { manager.setMotionEnabled(!state.isMotionEnabled) },
                    onEnhance = {
                        manager.setEnhanceMode(
                            if (state.enhanceMode == EnhanceMode.VIVID) {
                                EnhanceMode.NATURAL
                            } else {
                                EnhanceMode.VIVID
                            },
                        )
                    },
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
    }
}
