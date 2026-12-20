package com.mijick.camera.dual.engine

import androidx.camera.core.ImageCapture
import androidx.camera.core.Preview
import com.mijick.camera.core.CameraFlashMode
import com.mijick.camera.core.CameraPosition

/** Surface providers handed to the engine when the Compose view tree attaches or detaches. */
internal data class PreviewTargets(
    val main: Preview.SurfaceProvider?,
    val secondary: Preview.SurfaceProvider?,
)

/**
 * Dual capture behind one contract. The manager owns state and UI; the engine owns camera binding
 * and the shutter sequence.
 */
internal interface DualCaptureEngine {

    /** Flash unit on the back camera; the only one a still capture can use. */
    val hasFlash: Boolean

    /** Binds the engine's use cases. `false` means the caller must show the unsupported state. */
    suspend fun bind(): Boolean

    /** (Re)attaches preview surfaces. `null` clears that panel; no rebind is performed. */
    fun attachPreviews(main: Preview.SurfaceProvider?, secondary: Preview.SurfaceProvider?)

    /** Applies to the back capture; the front camera has no flash. Ignored before [bind]. */
    fun setFlashMode(mode: CameraFlashMode)

    /** Runs one shutter press. [onStep] reports 1-based progress (one step per camera). */
    suspend fun capture(onStep: (Int) -> Unit = {}): DualCaptureOutcome

    /**
     * Captures one camera only, for the manual two-tap sequence. The caller must have already
     * shown [position] on the main surface through [bindMain], so no rebind happens here.
     */
    suspend fun captureLens(position: CameraPosition): CapturedFrame?

    /**
     * Rebinds so the main surface shows [position] live (the manual sequence swaps the main panel
     * between the two taps, and the flip button swaps it at rest). `false` means the panel stays
     * on the previous lens.
     */
    suspend fun bindMain(position: CameraPosition): Boolean

    fun updateTargetRotation(surfaceRotation: Int)

    fun unbind()
}

/** Single flash-mode mapping shared by every capture path. */
internal fun CameraFlashMode.toImageCaptureFlashMode(): Int = when (this) {
    CameraFlashMode.OFF -> ImageCapture.FLASH_MODE_OFF
    CameraFlashMode.ON -> ImageCapture.FLASH_MODE_ON
    CameraFlashMode.AUTO -> ImageCapture.FLASH_MODE_AUTO
}
