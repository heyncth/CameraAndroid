package com.mijick.camera.enhance

/** Physical lens class of a shot, derived from the zoom factor at shutter time. */
enum class ActiveLens {
    /** Ultra-wide physical camera (zoom below the 0.75 collapse tolerance). */
    UW_05X,

    /** Main camera, native 1x or a small digital crop below 2x. */
    MAIN_1X,

    /** Digital crop on the main camera (2x and above; cam 4 is collapsed to 1x). */
    DIGITAL_ZOOM,
}

/**
 * Capture metadata for one key photo. Snapshot at shutter time in `takePicture()` so the values
 * match the moment the photo was taken, not a later preview frame.
 */
data class ShotMeta(
    /** `SENSOR_SENSITIVITY`; [FALLBACK_ISO] (mid 200-800 band) when no result was captured yet. */
    val iso: Int,
    /** `SENSOR_EXPOSURE_TIME` in ns; null when unknown. Carried for logging/tuning. */
    val exposureNs: Long?,
    val lens: ActiveLens,
    /** Front selfie camera: softer detail, lighter denoise/sharpen, slightly stronger cast fix. */
    val isFront: Boolean = false,
) {
    companion object {
        /** Metadata-miss fallback: the mid ISO band (approved for V1). */
        const val FALLBACK_ISO = 400

        /** Snapshot with no CaptureResult yet: fallback ISO + lens from the zoom factor. */
        fun missing(zoomFactor: Float, isFront: Boolean = false): ShotMeta =
            ShotMeta(FALLBACK_ISO, null, classifyLens(zoomFactor), isFront)

        /**
         * Zoom factor → lens class. Thresholds mirror `ZoomPresets`: factors below the 0.75
         * collapse tolerance are the ultra-wide switch, 2x and up are digital crop on main.
         */
        fun classifyLens(zoomFactor: Float): ActiveLens = when {
            zoomFactor < 0.75f -> ActiveLens.UW_05X
            zoomFactor >= 2f -> ActiveLens.DIGITAL_ZOOM
            else -> ActiveLens.MAIN_1X
        }
    }
}
