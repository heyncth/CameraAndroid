package com.mijick.camera.manager

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import com.mijick.camera.core.CameraFilter
import kotlin.math.roundToInt

/**
 * Post-capture bitmap transform: rotation (EXIF), mirror (front camera parity), filter chain.
 * Applies to JPEG on disk (photo path) and to in-memory bitmaps (video first frame preview).
 */
internal object BitmapTransform {

    fun rotate(source: Bitmap, degrees: Int): Bitmap {
        if (degrees == 0) return source
        val matrix = Matrix().apply { postRotate(degrees.toFloat()) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    fun mirror(source: Bitmap): Bitmap {
        val matrix = Matrix().apply { postScale(-1f, 1f) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    /**
     * Single-pass capture transform: rotation + optional mirror + filter chain drawn once into
     * one output bitmap. Returns [source] itself when nothing needs to change.
     */
    fun transform(
        source: Bitmap,
        degrees: Int,
        mirror: Boolean,
        filters: List<CameraFilter>,
    ): Bitmap {
        val rotate = degrees % 360 != 0
        if (!rotate && !mirror && filters.isEmpty()) return source
        val matrix = Matrix()
        if (rotate) matrix.postRotate(degrees.toFloat())
        if (mirror) matrix.postScale(-1f, 1f)
        val bounds = RectF(0f, 0f, source.width.toFloat(), source.height.toFloat())
        matrix.mapRect(bounds)
        matrix.postTranslate(-bounds.left, -bounds.top)
        val outWidth = bounds.width().roundToInt().coerceAtLeast(1)
        val outHeight = bounds.height().roundToInt().coerceAtLeast(1)
        val output = Bitmap.createBitmap(outWidth, outHeight, source.config ?: Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            isFilterBitmap = true
            colorFilter = colorFilterFor(filters)
        }
        Canvas(output).drawBitmap(source, matrix, paint)
        return output
    }

    fun applyFilters(source: Bitmap, filters: List<CameraFilter>): Bitmap {
        if (filters.isEmpty()) return source
        val output = Bitmap.createBitmap(source.width, source.height, source.config ?: Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { colorFilter = colorFilterFor(filters) }
        Canvas(output).drawBitmap(source, 0f, 0f, paint)
        return output
    }

    private fun colorFilterFor(filters: List<CameraFilter>): ColorMatrixColorFilter? {
        if (filters.isEmpty()) return null
        val chain = ColorMatrix()
        filters.forEach { chain.postConcat(it.colorMatrix()) }
        return ColorMatrixColorFilter(chain)
    }
}
