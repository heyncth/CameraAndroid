package com.mijick.camera.core

enum class DeviceOrientation(val angleDegrees: Float) {
    PORTRAIT(0f),
    LANDSCAPE_LEFT(-90f),
    LANDSCAPE_RIGHT(90f),
    PORTRAIT_UPSIDE_DOWN(180f);

    companion object {
        /** Maps an orientation sensor degree value (0 = device natural position) to an orientation. */
        fun fromDegrees(degrees: Int): DeviceOrientation = when (degrees) {
            in 45..134 -> LANDSCAPE_LEFT
            in 135..224 -> PORTRAIT_UPSIDE_DOWN
            in 225..314 -> LANDSCAPE_RIGHT
            else -> PORTRAIT
        }
    }
}
