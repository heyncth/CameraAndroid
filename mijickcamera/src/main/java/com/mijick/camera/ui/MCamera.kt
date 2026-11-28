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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.mijick.camera.core.MCameraError
import com.mijick.camera.core.MCameraMedia
import com.mijick.camera.manager.CameraManager
import com.mijick.camera.manager.DeviceOrientationTracker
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
    val controller = remember(manager, config.closeMCameraAction) {
        MCameraController(manager, config.closeMCameraAction)
    }

    LaunchedEffect(config) {
        manager.configure(config.initialAttributes())
        manager.configureGallery(
            source = config.gallery?.source,
            allowShare = config.gallery?.allowShare ?: true,
            allowDelete = config.gallery?.allowDelete ?: true,
            requestPermissionOnOpen = config.gallery?.requestPermissionOnOpen ?: true,
        )
    }

    val requiredPermissions = remember(config.isAudioSourceAvailable) {
        buildList {
            add(Manifest.permission.CAMERA)
            if (config.isAudioSourceAvailable) add(Manifest.permission.RECORD_AUDIO)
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

    LaunchedEffect(cameraGranted) {
        if (cameraGranted) {
            manager.setup(context, lifecycleOwner)
        }
    }

    DisposableEffect(manager) {
        val tracker = DeviceOrientationTracker(context) { orientation ->
            manager.setDeviceOrientation(orientation)
        }
        tracker.startTracking()
        onDispose {
            tracker.stopTracking()
            manager.cancel()
        }
    }

    LaunchedEffect(config.lockInPortrait, state.capturedMedia) {
        val lock = config.lockInPortrait && state.capturedMedia == null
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
    LaunchedEffect(state.capturedMedia, config.capturedMediaScreen) {
        val media = state.capturedMedia
        if (media != null && config.capturedMediaScreen == null) {
            notifyCapturedMedia(media, config, controller, manager)
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        val media = state.capturedMedia
        val capturedMediaScreen = config.capturedMediaScreen
        if (config.gallery != null && galleryState.isVisible) {
            config.galleryScreen(manager.gallery)
        } else if (media != null && capturedMediaScreen != null) {
            capturedMediaScreen(
                media,
                { manager.clearCapturedMedia() },
                { notifyCapturedMedia(media, config, controller, manager) },
            )
        } else {
            config.cameraScreen(manager, config.closeMCameraAction)
        }

        if (!galleryState.isVisible) {
            state.error?.let { error ->
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 24.dp),
                ) {
                    config.errorContent(error, config.closeMCameraAction)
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
        config.onImageCaptured(image, controller)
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
