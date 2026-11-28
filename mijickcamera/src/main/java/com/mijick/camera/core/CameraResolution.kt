package com.mijick.camera.core

/**
 * Target capture presets mirroring the iOS `AVCaptureSession.Preset` values used by the source.
 * The pixel size actually requested lives in `ResolutionSelectors.targetSize`, which keeps the
 * 4:3 aspect the sensor needs; values here are labels only.
 */
enum class CameraResolution {
    CIF,
    HD_720,
    HD_1080,
    UHD_4K,
}
