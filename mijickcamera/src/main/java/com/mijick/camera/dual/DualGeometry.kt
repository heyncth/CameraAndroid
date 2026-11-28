package com.mijick.camera.dual

import kotlin.math.min

/**
 * Anchor corner of the selfie PiP.
 *
 * The same corner drives the live preview overlay and the composed image, which is what keeps the
 * preview WYSIWYG. Top-left is the default, matching the iOS dual-capture starting position.
 */
enum class PipCorner {
    TOP_LEFT,
    TOP_RIGHT,
    BOTTOM_LEFT,
    BOTTOM_RIGHT,
    ;

    val isTop: Boolean get() = this == TOP_LEFT || this == TOP_RIGHT
    val isLeft: Boolean get() = this == TOP_LEFT || this == BOTTOM_LEFT
}

/** Plain integer rectangle; avoids `android.graphics` so the geometry stays unit testable. */
data class PanelRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val centerX: Float get() = left + width / 2f
    val centerY: Float get() = top + height / 2f
}

/**
 * Pure geometry for the combined image and the on-screen PiP, so framing can be unit tested without
 * inflating a view.
 */
object DualGeometry {

    /** PiP width as a fraction of the frame width. */
    const val PIP_WIDTH_FRACTION = 0.28f

    /** Corner inset as a fraction of the frame's shorter side. */
    const val PIP_MARGIN_FRACTION = 0.03f

    /** Portrait 3:4 selfie panel, expressed as width / height. */
    const val PIP_ASPECT = 3f / 4f

    /**
     * PiP rectangle for [corner], inside [bounds].
     *
     * Sizes are relative to [bounds], so the preview overlay and the composed image agree as long as
     * both pass their own frame size.
     */
    fun pipRect(
        bounds: PanelRect,
        corner: PipCorner = PipCorner.TOP_LEFT,
        aspect: Float = PIP_ASPECT,
    ): PanelRect {
        val margin = (min(bounds.width, bounds.height) * PIP_MARGIN_FRACTION).toInt()
        val width = (bounds.width * PIP_WIDTH_FRACTION).toInt().coerceAtLeast(1)
        val height = (width / aspect).toInt().coerceAtLeast(1)

        val rawLeft = if (corner.isLeft) bounds.left + margin else bounds.right - margin - width
        val rawTop = if (corner.isTop) bounds.top + margin else bounds.bottom - margin - height

        // A tiny panel cannot fit the inset; keep the rectangle inside `bounds` rather than clipping.
        val left = rawLeft.coerceIn(bounds.left, maxOf(bounds.left, bounds.right - width))
        val top = rawTop.coerceIn(bounds.top, maxOf(bounds.top, bounds.bottom - height))
        return PanelRect(left, top, left + width, top + height)
    }

    /**
     * Corner whose PiP centre is closest to ([x], [y]).
     *
     * Used when a drag ends: the panel snaps to the nearest anchor instead of resting in the middle,
     * so the composed image never has to reproduce an arbitrary position.
     */
    fun nearestCorner(
        bounds: PanelRect,
        x: Float,
        y: Float,
        aspect: Float = PIP_ASPECT,
    ): PipCorner = PipCorner.entries.minBy { corner ->
        val rect = pipRect(bounds, corner, aspect)
        val dx = rect.centerX - x
        val dy = rect.centerY - y
        dx * dx + dy * dy
    }

    /**
     * Centre-crop source rectangle for [sourceWidth]×[sourceHeight] to fill a [targetAspect]
     * (width / height) box. Never stretches, never upscales the crop beyond the source.
     */
    fun centerCrop(sourceWidth: Int, sourceHeight: Int, targetAspect: Float): PanelRect {
        if (sourceWidth <= 0 || sourceHeight <= 0) return PanelRect(0, 0, 1, 1)
        val sourceAspect = sourceWidth.toFloat() / sourceHeight
        return if (sourceAspect > targetAspect) {
            val width = (sourceHeight * targetAspect).toInt().coerceAtLeast(1)
            val left = (sourceWidth - width) / 2
            PanelRect(left, 0, left + width, sourceHeight)
        } else {
            val height = (sourceWidth / targetAspect).toInt().coerceAtLeast(1)
            val top = (sourceHeight - height) / 2
            PanelRect(0, top, sourceWidth, top + height)
        }
    }
}
