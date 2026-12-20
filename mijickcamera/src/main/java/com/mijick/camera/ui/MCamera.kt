package com.mijick.camera.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.mijick.camera.core.CameraOutputType
import com.mijick.camera.core.MCameraError
import com.mijick.camera.core.MCameraMedia
import com.mijick.camera.dual.DualPhotoManager
import com.mijick.camera.dual.ui.DualPhotoScreen
import com.mijick.camera.manager.CameraManager
import com.mijick.camera.manager.DeviceOrientationTracker
import com.mijick.camera.manager.MotionDelivery
import com.mijick.camera.theme.MijickCameraTheme

/**
 * Port of `MCamera.swift`: hosts the live camera, requests the real runtime permissions,
 * binds CameraX, and switches between the camera screen and the captured-media screen.
 */
@Composable
fun MCamera(
    config: MCameraConfig = MCameraConfig(),
    modifier: Modifier = Modifier,
) {
    MijickCameraTheme {
        MCameraContent(config = config, modifier = modifier)
    }
}

@Composable
private fun MCameraContent(
    config: MCameraConfig,
    modifier: Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val activity = context.findActivity()
    val manager: CameraManager = viewModel(
        factory = viewModelFactory { initializer { CameraManager() } },
    )
    val state by manager.attributes.collectAsStateWithLifecycle()
    val galleryState by manager.gallery.state.collectAsStateWithLifecycle()
    // Dual Photo is the third output mode, so it needs its own session but the same config surface.
    val dual: DualPhotoManager = viewModel(
        factory = viewModelFactory { initializer { DualPhotoManager() } },
    )
    // Host callbacks stay fresh without restarting effects when a new config instance arrives.
    val currentConfig by rememberUpdatedState(config)
    val controller = remember(manager) {
        MCameraController(manager) { currentConfig.closeMCameraAction() }
    }
    val isDual = state.outputType == CameraOutputType.DUAL

    LaunchedEffect(Unit) {
        val initialConfig = currentConfig
        manager.configure(initialConfig.initialAttributes())
        manager.configureGallery(
            source = initialConfig.gallery?.source,
            allowShare = initialConfig.gallery?.allowShare ?: true,
            allowDelete = initialConfig.gallery?.allowDelete ?: true,
            requestPermissionOnOpen = initialConfig.gallery?.requestPermissionOnOpen ?: true,
        )
    }

    val requiredPermissions = remember(currentConfig.isAudioSourceAvailable) {
        buildList {
            add(Manifest.permission.CAMERA)
            if (currentConfig.isAudioSourceAvailable) add(Manifest.permission.RECORD_AUDIO)
        }
    }
    var cameraGranted by remember {
        mutableStateOf(context.hasPermission(Manifest.permission.CAMERA))
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        val grantedCamera = result[Manifest.permission.CAMERA]
            ?: context.hasPermission(Manifest.permission.CAMERA)
        cameraGranted = grantedCamera
        // A denied microphone is only reported when the user switches to video (CameraManager);
        // over the photo screen it would look like the camera itself had failed.
        if (!grantedCamera) manager.updateError(MCameraError.CAMERA_PERMISSIONS_NOT_GRANTED)
        else manager.updateError(null)
    }

    // Real system dialog, launched when the camera screen appears (never a screen replacement).
    LaunchedEffect(requiredPermissions) {
        val missing = requiredPermissions.filterNot { context.hasPermission(it) }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    //
    // Mode hand-off. CameraX binds one session per provider here, so the two managers must never be
    // live at the same time: entering Dual releases the single camera, leaving it releases the dual
    // session. The mode row is the only way in and out, so this effect is the whole transition.
    LaunchedEffect(cameraGranted, isDual) {
        if (isDual) {
            // Entering Dual: wait for the single session to finish unbinding before the dual
            // engine binds the same provider.
            manager.cancelAndJoin()
            // Carry the top-bar preferences in, so toggling grid or flash in Photo/Video keeps
            // working. The dual mirror toggle is dual's own (default off) and is not carried.
            dual.applyPreferences(
                gridVisible = state.isGridVisible,
                flashMode = state.flashMode,
            )
            // A denied CAMERA permission is reported by the manager itself, as PermissionDenied.
            dual.setup(context, lifecycleOwner)
        } else {
            // Leaving Dual: wait for the dual session to release before the single camera binds.
            dual.releaseAndJoin()
            if (cameraGranted) manager.setup(context, lifecycleOwner)
        }
    }

    // One combined dual image per shutter sequence, delivered on the normal photo path: the demo's
    // gallery refresh, thumbnail and reopen logic then work for Dual without any special casing.
    // STARTED-scoped collection keeps a finished shot queued in the manager's channel across
    // rotation/backgrounding instead of dropping it (receiveAsFlow = single owner, no replay).
    LaunchedEffect(dual, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            dual.captures.collect { bitmap -> currentConfig.onImageCaptured(bitmap, controller) }
        }
    }

    // Motion Snapshot arrives in two steps: the still photo right after the shutter, then the
    // encoded MP4 sidecar when the background encode finishes.
    LaunchedEffect(manager, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            manager.motionDeliveries.collect { delivery ->
                when (delivery) {
                    is MotionDelivery.Photo ->
                        currentConfig.onMotionPhotoCaptured(delivery.bitmap, delivery.baseName, controller)
                    is MotionDelivery.Video ->
                        currentConfig.onMotionVideoCaptured(delivery.videoUri, delivery.baseName, controller)
                }
            }
        }
    }

    DisposableEffect(manager, dual) {
        val tracker = DeviceOrientationTracker(context) { orientation ->
            manager.setDeviceOrientation(orientation)
        }
        tracker.startTracking()
        onDispose {
            tracker.stopTracking()
            dual.release()
            manager.cancel()
        }
    }

    LaunchedEffect(currentConfig.lockInPortrait, state.capturedMedia) {
        val lock = currentConfig.lockInPortrait && state.capturedMedia == null
        activity?.requestedOrientation = if (lock) {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    DisposableEffect(activity) {
        onDispose { activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }

    // With no captured-media screen, notify immediately (iOS `onCapturedMediaChange`).
    LaunchedEffect(state.capturedMedia, currentConfig.capturedMediaScreen == null) {
        val media = state.capturedMedia
        if (media != null && currentConfig.capturedMediaScreen == null) {
            notifyCapturedMedia(media, currentConfig, controller, manager)
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        val media = state.capturedMedia
        val capturedMediaScreen = currentConfig.capturedMediaScreen
        if (currentConfig.gallery != null && galleryState.isVisible) {
            currentConfig.galleryScreen(manager.gallery)
        } else if (media != null && capturedMediaScreen != null) {
            capturedMediaScreen(
                media,
                { manager.clearCapturedMedia() },
                { notifyCapturedMedia(media, currentConfig, controller, manager) },
            )
        } else if (isDual) {
            DualPhotoScreen(
                manager = dual,
                cameraManager = manager,
                closeAction = currentConfig.closeMCameraAction,
                onRetryPermission = {
                    permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA))
                },
            )
        } else {
            currentConfig.cameraScreen(manager, currentConfig.closeMCameraAction)
        }

        // Dual renders its own unsupported / permission states, so the shared error card stays out.
        if (!galleryState.isVisible && !isDual) {
            state.error?.let { error ->
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 24.dp),
                ) {
                    currentConfig.errorContent(error, currentConfig.closeMCameraAction)
                }
            }
        }
    }
}

private fun notifyCapturedMedia(
    media: MCameraMedia,
    config: MCameraConfig,
    controller: MCameraController,
    manager: CameraManager,
) {
    val image = media.getImage()
    if (image != null) {
        val motionVideo = media.getMotionVideo()
        val baseName = media.getMotionBaseName()
        if (motionVideo != null && baseName != null) {
            config.onMotionPhotoCaptured(image, baseName, controller)
            config.onMotionVideoCaptured(motionVideo, baseName, controller)
        } else {
            config.onImageCaptured(image, controller)
        }
        return
    }
    val video = media.getVideo() ?: return
    config.onVideoCaptured(video, controller)
}

private fun Context.hasPermission(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
