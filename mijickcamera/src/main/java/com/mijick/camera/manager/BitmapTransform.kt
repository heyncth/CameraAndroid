package com.mijick.camera.manager

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import com.mijick.camera.core.CameraFilter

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

    fun applyFilters(source: Bitmap, filters: List<CameraFilter>): Bitmap {
        if (filters.isEmpty()) return source
        val output = Bitmap.createBitmap(source.width, source.height, source.config ?: Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val chain = ColorMatrix()
        filters.forEach { chain.postConcat(it.colorMatrix()) }
        paint.colorFilter = ColorMatrixColorFilter(chain)
        canvas.drawBitmap(source, 0f, 0f, paint)
        return output
    }
}
