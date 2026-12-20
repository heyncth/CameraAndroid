package com.mijick.camera.manager

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.os.Build
import android.view.Surface
import android.util.Size
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import com.mijick.camera.core.CameraPosition
import com.mijick.camera.core.CameraResolution
import com.mijick.camera.core.DeviceOrientation

/** One physical lens: `cameraId`, its focal length and the ratio against the position's main lens. */
internal data class Lens(
    val id: String,
    val focalLength: Float,
    val relativeFactor: Float = 1f,
)

internal object CameraSelectors {
    fun forPosition(position: CameraPosition): CameraSelector = forPosition(position, lensId = null)

    /**
     * Resolves a position to a selector, optionally pinned to one physical lens. Zoom presets below
     * 1x are lens switches (ultra-wide), so those binds need the exact `cameraId` rather than
     * `DEFAULT_BACK_CAMERA`, which always returns the main lens.
     */
    fun forPosition(position: CameraPosition, lensId: String?): CameraSelector {
        val facing = when (position) {
            CameraPosition.BACK -> CameraSelector.LENS_FACING_BACK
            CameraPosition.FRONT -> CameraSelector.LENS_FACING_FRONT
        }
        val base = CameraSelector.Builder().requireLensFacing(facing).build()
        if (lensId == null) return base
        return CameraSelector.Builder()
            .requireLensFacing(facing)
            .addCameraFilter { infos ->
                infos.filter { info ->
                    runCatching { Camera2CameraInfo.from(info).cameraId == lensId }.getOrDefault(false)
                }
            }
            .build()
    }
}

internal object ResolutionSelectors {
    /**
     * Presets are expressed as 4:3 sizes so photos and preview share one field of view, matching
     * the platform camera app. Requesting a 16:9 target made this sensor return a 1:1 JPEG.
     */
    fun targetSize(resolution: CameraResolution): Size = when (resolution) {
        CameraResolution.CIF -> Size(352, 288)
        CameraResolution.HD_720 -> Size(960, 720)
        CameraResolution.HD_1080 -> Size(1440, 1080)
        CameraResolution.UHD_4K -> Size(3840, 2880)
    }

    /** Preview is pinned to the 4:3 stream the sensor already produces. */
    fun previewResolutionSelector(): ResolutionSelector =
        ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .build()

    /** Capture size, keeping the 4:3 aspect rather than letting the device pick a square stream. */
    fun imageResolutionSelector(resolution: CameraResolution): ResolutionSelector =
        ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(
                ResolutionStrategy(
                    targetSize(resolution),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                ),
            )
            .build()

    /**
     * Motion Snapshot analysis stream: 4:3 near-720p. Small enough for a 15 fps JPEG compress
     * on one thread, large enough that the sidecar video is not thumbnail quality.
     */
    fun analysisResolutionSelector(): ResolutionSelector =
        ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(
                ResolutionStrategy(
                    targetSize(CameraResolution.HD_720),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                ),
            )
            .build()

    /**
     * Tier 1 (concurrent): 1440p is the largest JPEG Android guarantees while a second camera also
     * streams a viewfinder, so asking for more would only produce a silent fallback.
     */
    fun tier1ImageResolutionSelector(): ResolutionSelector =
        ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .setResolutionStrategy(
                ResolutionStrategy(
                    Size(1920, 1440),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                ),
            )
            .build()

    /**
     * Tier 2 (sequential): no concurrent ceiling applies, so let CameraX pick the largest 4:3 JPEG.
     * Paired with `CAPTURE_MODE_MAXIMIZE_QUALITY`; the actual size is logged, never assumed.
     */
    fun tier2ImageResolutionSelector(): ResolutionSelector =
        ResolutionSelector.Builder()
            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
            .build()

    /**
     * `UseCase.setTargetRotation` only accepts `Surface.ROTATION_*` constants; passing degrees
     * (e.g. 90) threw `IllegalArgumentException: Unsupported surface rotation`.
     */
    fun surfaceRotation(orientation: DeviceOrientation): Int = when (orientation) {
        DeviceOrientation.PORTRAIT -> Surface.ROTATION_0
        DeviceOrientation.LANDSCAPE_LEFT -> Surface.ROTATION_90
        DeviceOrientation.LANDSCAPE_RIGHT -> Surface.ROTATION_270
        DeviceOrientation.PORTRAIT_UPSIDE_DOWN -> Surface.ROTATION_180
    }
}

