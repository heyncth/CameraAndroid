package com.mijick.camera.core

import android.graphics.ColorMatrix

/**
 * Android counterpart of the iOS `CIFilter` list: a color-matrix filter applied both to
 * captured bitmaps (always) and to the live preview on API 31+ via RenderEffect.
 */
class CameraFilter private constructor(val name: String, private val matrix: FloatArray) {

    fun colorMatrix(): ColorMatrix = ColorMatrix(matrix)

    companion object {
        fun colorMatrix(name: String, matrix: FloatArray): CameraFilter =
            CameraFilter(name, matrix.copyOf())

        fun sepia(): CameraFilter = colorMatrix(
            "CISepiaTone",
            floatArrayOf(
                0.393f, 0.769f, 0.189f, 0f, 0f,
                0.349f, 0.686f, 0.168f, 0f, 0f,
                0.272f, 0.534f, 0.131f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            ),
        )

        fun grayscale(): CameraFilter = colorMatrix(
            "CIPhotoEffectMono",
            floatArrayOf(
                0.2126f, 0.7152f, 0.0722f, 0f, 0f,
                0.2126f, 0.7152f, 0.0722f, 0f, 0f,
                0.2126f, 0.7152f, 0.0722f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            ),
        )

        fun invert(): CameraFilter = colorMatrix(
            "CIColorInvert",
            floatArrayOf(
                -1f, 0f, 0f, 0f, 255f,
                0f, -1f, 0f, 0f, 255f,
                0f, 0f, -1f, 0f, 255f,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
    }
}
