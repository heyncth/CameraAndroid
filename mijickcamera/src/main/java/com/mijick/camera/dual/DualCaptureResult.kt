package com.mijick.camera.dual

import android.graphics.Bitmap
import com.mijick.camera.dual.engine.DualTier

/** One camera's contribution: the decoded bitmap plus the sensor timestamp used for the delta. */
data class DualImage(
    val bitmap: Bitmap,
    val timestampNs: Long,
)

/** Output of one shutter press (`docs/dual_photo.md` §4.5). */
data class DualCaptureResult(
    val back: DualImage?,
    val front: DualImage?,
    val combined: Bitmap?,
    /** Corner the selfie PiP was composed into; matches where it sat in the preview. */
    val pipCorner: PipCorner = PipCorner.TOP_LEFT,
    val tier: DualTier = DualTier.SEQUENTIAL,
    /** Exposure delta, exact when [deltaApproximate] is false. */
    val deltaMs: Long? = null,
    /** True when sensor timestamps were not comparable and a wall-clock fallback was used. */
    val deltaApproximate: Boolean = false,
    /** Policy already applied: sequential tier, trusted timestamps, threshold exceeded. */
    val showDeltaWarning: Boolean = false,
) {
    /** §6.5: one image only — review must show a banner, never a silent partial success. */
    val isPartial: Boolean get() = (back == null) != (front == null)

    val originals: List<DualImage>
        get() = listOfNotNull(back, front)

    /**
     * Frees the three full-size ARGB bitmaps at once. Nothing else may hold the result: the
     * review screen is terminal, so this only runs once it has been left for good.
     */
    fun recycle() {
        listOfNotNull(back, front)
            .forEach { it.bitmap.takeIf { bitmap -> !bitmap.isRecycled }?.recycle() }
        combined?.takeIf { !it.isRecycled }?.recycle()
    }
}
