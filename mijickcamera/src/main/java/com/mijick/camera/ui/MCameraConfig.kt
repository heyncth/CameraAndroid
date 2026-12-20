package com.mijick.camera.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.Composable
import com.mijick.camera.core.CameraExposure
import com.mijick.camera.core.CameraFilter
import com.mijick.camera.core.CameraFlashMode
import com.mijick.camera.core.CameraHDRMode
import com.mijick.camera.core.CameraLightMode
import com.mijick.camera.core.CameraManagerAttributes
import com.mijick.camera.core.CameraOutputType
import com.mijick.camera.core.CameraPosition
import com.mijick.camera.core.CameraResolution
import com.mijick.camera.core.GalleryMediaSource
import com.mijick.camera.core.MCameraError
import com.mijick.camera.core.MCameraMedia
import com.mijick.camera.enhance.EnhanceMode
import com.mijick.camera.manager.CameraManager
import com.mijick.camera.manager.GalleryManager
import com.mijick.camera.ui.screens.DefaultCameraScreen
import com.mijick.camera.ui.screens.DefaultCapturedMediaScreen
import com.mijick.camera.ui.screens.DefaultErrorCard
import com.mijick.camera.ui.screens.gallery.DefaultGalleryScreen

/** Enables the in-camera gallery. `null` on [MCameraConfig.gallery] hides the gallery entry. */
data class MCameraGalleryConfig(
    val source: GalleryMediaSource,
    val allowShare: Boolean = true,
    val allowDelete: Boolean = true,
    val requestPermissionOnOpen: Boolean = true,
)

/**
 * Android counterpart of the iOS fluent configuration API
 * (`Public+CameraSettings+MCamera.swift`): an immutable data class used with `copy()`.
 */
data class MCameraConfig(
    // Screens
    val cameraScreen: @Composable (manager: CameraManager, closeMCameraAction: () -> Unit) -> Unit =
        { manager, close -> DefaultCameraScreen(manager = manager, closeMCameraAction = close) },
    val capturedMediaScreen: (@Composable (
        media: MCameraMedia,
        retakeAction: () -> Unit,
        acceptMediaAction: () -> Unit,
    ) -> Unit)? = { media, retake, accept ->
        DefaultCapturedMediaScreen(media = media, retakeAction = retake, acceptMediaAction = accept)
    },
    val errorContent: @Composable (error: MCameraError, closeMCameraAction: () -> Unit) -> Unit =
        { error, close -> DefaultErrorCard(error = error, closeMCameraAction = close) },

    // Actions
    val onImageCaptured: (Bitmap, MCameraController) -> Unit = { _, _ -> },
    val onVideoCaptured: (Uri, MCameraController) -> Unit = { _, _ -> },
    /**
     * Motion Snapshot pair (docs/motion_snapshot.md §6): fires **instead of** [onImageCaptured]
     * when photo + sidecar MP4 were produced. The String is the shared `capture_<millis>`
     * basename; hosts that enable motion must implement this or photos are dropped.
     */
    val onMotionCaptured: (Bitmap, Uri, String, MCameraController) -> Unit = { _, _, _, _ -> },
    val closeMCameraAction: () -> Unit = {},

    // Initial values (iOS `setCameraOutputType` … `setGridVisibility`)
    val cameraOutputType: CameraOutputType = CameraOutputType.PHOTO,
    val cameraPosition: CameraPosition = CameraPosition.BACK,
    val isAudioSourceAvailable: Boolean = true,
    val zoomFactor: Float = 1f,
    val flashMode: CameraFlashMode = CameraFlashMode.OFF,
    val lightMode: CameraLightMode = CameraLightMode.OFF,
    val resolution: CameraResolution = CameraResolution.HD_1080,
    val frameRate: Int = 30,
    val cameraExposure: CameraExposure = CameraExposure(),
    val hdrMode: CameraHDRMode = CameraHDRMode.AUTO,
    val cameraFilters: List<CameraFilter> = emptyList(),
    val mirrorOutput: Boolean = false,
    val gridVisible: Boolean = true,

    /** Starts with the Motion Snapshot sidecar capture on (Photo mode only). */
    val motionSnapshotEnabled: Boolean = false,

    /** Key-photo auto-enhance profile (docs/auto_enhance.md); NATURAL is the baseline. */
    val enhanceMode: EnhanceMode = EnhanceMode.NATURAL,

    // iOS `lockCameraInPortraitOrientation`
    val lockInPortrait: Boolean = false,

    // In-camera gallery (`docs/gallery.md`); null keeps the gallery button hidden.
    val gallery: MCameraGalleryConfig? = null,
    val galleryScreen: @Composable (manager: GalleryManager) -> Unit = { manager ->
        DefaultGalleryScreen(manager = manager)
    },
) {
    internal fun initialAttributes(): CameraManagerAttributes = CameraManagerAttributes(
        outputType = cameraOutputType,
        cameraPosition = cameraPosition,
        isAudioSourceAvailable = isAudioSourceAvailable,
        zoomFactor = zoomFactor,
        flashMode = flashMode,
        lightMode = lightMode,
        resolution = resolution,
        frameRate = frameRate,
        cameraExposure = cameraExposure,
        hdrMode = hdrMode,
        cameraFilters = cameraFilters,
        mirrorOutput = mirrorOutput,
        isGridVisible = gridVisible,
        isMotionEnabled = motionSnapshotEnabled,
        enhanceMode = enhanceMode,
        orientationLocked = lockInPortrait,
    )
}

/** Lightweight handle passed to capture callbacks (iOS `MCamera.Controller`). */
class MCameraController internal constructor(
    private val manager: CameraManager,
    private val closeMCameraAction: () -> Unit,
) {
    /** Return from the captured-media screen to the live camera. */
    fun reopenCameraScreen() {
        manager.clearCapturedMedia()
    }

    fun openGallery() {
        manager.gallery.open()
    }

    fun refreshGallery() {
        manager.gallery.refresh()
    }

    fun close() {
        closeMCameraAction()
    }
}
