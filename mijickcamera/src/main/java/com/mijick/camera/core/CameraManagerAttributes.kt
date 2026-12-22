package com.mijick.camera.core

import com.mijick.camera.core.DeviceOrientation.PORTRAIT

data class CameraManagerAttributes(
    val capturedMedia: MCameraMedia? = null,
    val error: MCameraError? = null,

    val outputType: CameraOutputType = CameraOutputType.PHOTO,
    val cameraPosition: CameraPosition = CameraPosition.BACK,
    val isAudioSourceAvailable: Boolean = true,
    val zoomFactor: Float = 1f,
    /** Lens-picker presets for the current position, built from the device's real lenses. */
    val zoomPresets: List<Float> = emptyList(),
    /** `CameraCharacteristics` id of the bound physical lens; `null` means the default lens. */
    val zoomLensId: String? = null,
    val flashMode: CameraFlashMode = CameraFlashMode.OFF,
    val lightMode: CameraLightMode = CameraLightMode.OFF,
    /** Flash/torch unit of the currently bound lens; part of state so the top bar stays accurate. */
    val isFlashAvailable: Boolean = false,
    val resolution: CameraResolution = CameraResolution.HD_1080,
    val frameRate: Int = 30,
    val cameraExposure: CameraExposure = CameraExposure(),
    val cameraFilters: List<CameraFilter> = emptyList(),
    val mirrorOutput: Boolean = false,
    val isGridVisible: Boolean = true,
    /** Motion Snapshot capture (docs/motion_snapshot.md); Photo mode only. */
    val isMotionEnabled: Boolean = false,
    /** Basenames of sidecars still encoding; drives the gallery-thumb spinner (docs §7). */
    val pendingMotionBaseNames: Set<String> = emptySet(),

    val deviceOrientation: DeviceOrientation = PORTRAIT,
    val orientationLocked: Boolean = false,
    val userBlockedScreenRotation: Boolean = false,

    val isSessionRunning: Boolean = false,
    val isRecording: Boolean = false,
    val recordingTimeSeconds: Int = 0,
    val isFlipping: Boolean = false,
    /** True from a shutter press until the still photo is handed off. */
    val isCapturing: Boolean = false,
    /** Bumped on every accepted shutter press; drives the capture blink animation. */
    val capturePulse: Long = 0L,
)
