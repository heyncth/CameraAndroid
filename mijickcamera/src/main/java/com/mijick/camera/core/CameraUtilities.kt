package com.mijick.camera.core

enum class CameraOutputType { PHOTO, VIDEO, DUAL }

enum class CameraPosition { BACK, FRONT }

enum class CameraFlashMode { OFF, ON, AUTO }

enum class CameraLightMode { OFF, ON }

enum class CameraHDRMode { OFF, ON, AUTO }

inline fun <reified T : Enum<T>> T.next(): T {
    val values = enumValues<T>()
    val index = values.indexOf(this)
    return values[(index + 1) % values.size]
}

/**
 * The retain path reuses the live [androidx.camera.video.Recording] across a rebind, so it needs an
 * active (always persistent) clip and already-built use cases to re-point at the new lens.
 */
fun canRetainRecording(
    hasActiveRecording: Boolean,
    useCasesReady: Boolean,
): Boolean = hasActiveRecording && useCasesReady
