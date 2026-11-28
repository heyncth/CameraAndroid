package com.mijick.camera.manager

import android.content.Context
import android.view.OrientationEventListener
import android.view.Surface
import com.mijick.camera.core.DeviceOrientation

/**
 * Port of `CameraManager+MotionManager.swift` on top of `OrientationEventListener`.
 * Converts the display rotation into the icon/orientation state and reports it to the manager.
 */
internal class DeviceOrientationTracker(
    private val context: Context,
    private val onOrientationChanged: (DeviceOrientation) -> Unit,
) : OrientationEventListener(context) {

    private var lastReported: DeviceOrientation? = null

    override fun onOrientationChanged(orientation: Int) {
        if (orientation == ORIENTATION_UNKNOWN) return
        val displayRotation = readDisplayRotation()
        val mapped = when (displayRotation) {
            Surface.ROTATION_90 -> DeviceOrientation.LANDSCAPE_LEFT
            Surface.ROTATION_180 -> DeviceOrientation.PORTRAIT_UPSIDE_DOWN
            Surface.ROTATION_270 -> DeviceOrientation.LANDSCAPE_RIGHT
            else -> DeviceOrientation.PORTRAIT
        }
        if (mapped == lastReported) return
        lastReported = mapped
        onOrientationChanged(mapped)
    }

    private fun readDisplayRotation(): Int = runCatching {
        val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.rotation
    }.getOrDefault(Surface.ROTATION_0)

    fun startTracking() {
        if (canDetectOrientation()) enable()
    }

    fun stopTracking() {
        disable()
    }
}
