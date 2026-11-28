package com.mijick.camera.core

enum class ExposureMode {
    AUTO_EXPOSE,
    CONTINUOUS_AUTO_EXPOSE,
    CUSTOM,
}

/**
 * Exposure settings mirrored from iOS `CameraExposure`.
 * [durationSeconds] of 0 keeps the device default exposure time.
 */
data class CameraExposure(
    val durationSeconds: Double = 0.0,
    val targetBias: Float = 0f,
    val iso: Float = 0f,
    val mode: ExposureMode = ExposureMode.AUTO_EXPOSE,
)
