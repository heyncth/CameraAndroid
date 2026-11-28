package com.mijick.camera.dual

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import kotlin.math.min

/**
 * Builds the combined image from the two originals (`docs/dual_photo.md` §7).
 *
 * The main frame defines the output size; the secondary image is centre-cropped into a corner PiP,
 * using the same [DualGeometry] the live preview uses, so nothing is ever stretched and no original
 * is overwritten.
 */
object DualComposer {

    fun compose(
        main: Bitmap,
        secondary: Bitmap,
        corner: PipCorner = PipCorner.TOP_LEFT,
    ): Bitmap {
        val bounds = PanelRect(0, 0, main.width, main.height)
        val output = Bitmap.createBitmap(bounds.width, bounds.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        drawCropped(canvas, main, bounds, paint)
        // The selfie's own aspect defines the panel, and `corner` matches the preview overlay.
        val pip = DualGeometry.pipRect(
            bounds = bounds,
            corner = corner,
            aspect = secondary.width.toFloat() / secondary.height,
        )
        val radius = min(pip.width, pip.height) * 0.12f
        val clip = Path().apply {
            addRoundRect(
                pip.left.toFloat(),
                pip.top.toFloat(),
                pip.right.toFloat(),
                pip.bottom.toFloat(),
                radius,
                radius,
                Path.Direction.CW,
            )
        }
        canvas.save()
        canvas.clipPath(clip)
        drawCropped(canvas, secondary, pip, paint)
        canvas.restore()

        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = min(pip.width, pip.height) * 0.01f
            color = 0x66FFFFFF
        }
        canvas.drawRoundRect(
            RectF(pip.left.toFloat(), pip.top.toFloat(), pip.right.toFloat(), pip.bottom.toFloat()),
            radius,
            radius,
            border,
        )
        return output
    }

    private fun drawCropped(canvas: Canvas, bitmap: Bitmap, destination: PanelRect, paint: Paint) {
        val aspect = destination.width.toFloat() / destination.height.toFloat()
        val source = DualGeometry.centerCrop(bitmap.width, bitmap.height, aspect)
        canvas.drawBitmap(
            bitmap,
            Rect(source.left, source.top, source.right, source.bottom),
            Rect(destination.left, destination.top, destination.right, destination.bottom),
            paint,
        )
    }
}
