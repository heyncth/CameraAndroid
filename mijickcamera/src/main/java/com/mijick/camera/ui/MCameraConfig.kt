package com.mijick.camera.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.Composable
import com.mijick.camera.core.CameraExposure
import com.mijick.camera.core.CameraFilter
import com.mijick.camera.core.CameraFlashMode
import com.mijick.camera.core.CameraLightMode
import com.mijick.camera.core.CameraManagerAttributes
import com.mijick.camera.core.CameraOutputType
import com.mijick.camera.core.CameraPosition
import com.mijick.camera.core.CameraResolution
import com.mijick.camera.core.GalleryMediaSource
import com.mijick.camera.core.MCameraError
import com.mijick.camera.core.MCameraMedia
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
     * Motion Snapshot still photo (docs/motion_snapshot.md §6): fires immediately after the
     * shutter instead of [onImageCaptured], so the photo is saved without waiting for the MP4.
     * The String is the shared `capture_<millis>` basename.
     */
    val onMotionPhotoCaptured: (Bitmap, String, MCameraController) -> Unit = { _, _, _ -> },
    /**
     * Motion Snapshot sidecar MP4: fires later, when the background encode finishes.
     * The String is the same basename as [onMotionPhotoCaptured].
     */
    val onMotionVideoCaptured: (Uri, String, MCameraController) -> Unit = { _, _, _ -> },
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
    val cameraFilters: List<CameraFilter> = emptyList(),
    val mirrorOutput: Boolean = false,
    val gridVisible: Boolean = true,

    /** Starts with the Motion Snapshot sidecar capture on (Photo mode only). */
    val motionSnapshotEnabled: Boolean = false,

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
        cameraFilters = cameraFilters,
        mirrorOutput = mirrorOutput,
        isGridVisible = gridVisible,
        isMotionEnabled = motionSnapshotEnabled,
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
