package com.mijick.camera.dual.engine

import androidx.camera.core.Preview

/** Surface providers handed to the engine when the Compose view tree attaches or detaches. */
internal data class PreviewTargets(
    val main: Preview.SurfaceProvider?,
    val secondary: Preview.SurfaceProvider?,
)

/**
 * Both capture tiers behind one contract. The manager owns state and UI; engines own camera binding
 * and the shutter sequence.
 */
internal interface DualCaptureEngine {

    val tier: DualTier

    /** Binds the engine's use cases. `false` means the caller must downgrade (or give up). */
    suspend fun bind(): Boolean

    /** (Re)attaches preview surfaces. `null` clears that panel; no rebind is performed. */
    fun attachPreviews(main: Preview.SurfaceProvider?, secondary: Preview.SurfaceProvider?)

    /**
     * Runs one shutter press. [onStep] reports 1-based progress for the sequential tier; concurrent
     * capture reports a single step because there is no visible gap.
     */
    suspend fun capture(onStep: (Int) -> Unit = {}): DualCaptureOutcome

    fun updateTargetRotation(surfaceRotation: Int)

    fun unbind()
}
