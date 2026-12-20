package com.mijick.camera.dual

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager

/**
 * What this device can do with front + back cameras (`docs/dual_photo.md` §5.1).
 *
 * Sequential capture only: both cameras must be present, nothing else.
 */
sealed interface DualCapability {
    /** One shutter, two sequential captures. */
    data class SequentialOnly(val frontId: String?, val backId: String?) : DualCapability

    /** No front/back pair: the dual screen must not open. */
    data object Unsupported : DualCapability
}

/** Lens facing in a form the pure selectors can use without `android.hardware` types. */
internal enum class LensFacing { FRONT, BACK, OTHER }

/** One physical camera as reported by Camera2. */
internal data class CameraRef(val id: String, val facing: LensFacing)

/**
 * Pure capability check: both a front and a back camera exist in `cameraIdList`.
 * Nothing is cached; the check runs when Dual is entered and cannot outlive a transient state.
 */
internal object DualCapabilityDetector {

    /** Both cameras present is the only requirement for sequential capture. */
    fun decideSequential(
        hasFront: Boolean,
        hasBack: Boolean,
        frontId: String? = null,
        backId: String? = null,
    ): DualCapability = if (hasFront && hasBack) {
        DualCapability.SequentialOnly(frontId = frontId, backId = backId)
    } else {
        DualCapability.Unsupported
    }

    fun detect(context: Context): DualCapability {
        val cameras = physicalCameras(context)
        val front = cameras.firstOrNull { it.facing == LensFacing.FRONT }
        val back = cameras.firstOrNull { it.facing == LensFacing.BACK }
        return decideSequential(
            hasFront = front != null,
            hasBack = back != null,
            frontId = front?.id,
            backId = back?.id,
        )
    }

    private fun physicalCameras(context: Context): List<CameraRef> {
        val cameraManager = context.getSystemService(CameraManager::class.java) ?: return emptyList()
        val ids = runCatching { cameraManager.cameraIdList }.getOrDefault(emptyArray())
        return ids.mapNotNull { id ->
            val facing = runCatching {
                cameraManager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.LENS_FACING)
            }.getOrNull()
            val lensFacing = when (facing) {
                CameraCharacteristics.LENS_FACING_FRONT -> LensFacing.FRONT
                CameraCharacteristics.LENS_FACING_BACK -> LensFacing.BACK
                else -> LensFacing.OTHER
            }
            CameraRef(id, lensFacing)
        }
    }
}
