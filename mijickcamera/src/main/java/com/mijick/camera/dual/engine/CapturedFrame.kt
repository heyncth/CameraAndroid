package com.mijick.camera.dual.engine

import androidx.camera.core.CameraSelector
import java.io.File

/** Timebase of `ImageInfo.timestamp` (REALTIME or UNKNOWN). */
internal enum class TimestampSource { REALTIME, UNKNOWN }

/**
 * One camera's contribution: the untouched JPEG CameraX produced, plus the metadata the pipeline
 * needs before anything is decoded.
 *
 * The file is the original camera output. Originals are never re-encoded from a bitmap.
 */
internal data class CapturedFrame(
    val file: File,
    val width: Int,
    val height: Int,
    val rotationDegrees: Int,
    val timestampNs: Long,
    val timestampSource: TimestampSource,
    val lensFacing: Int,
)

internal enum class CaptureFailureReason { NO_FRAME }

internal data class CaptureFailure(
    val lensFacing: Int,
    val reason: CaptureFailureReason = CaptureFailureReason.NO_FRAME,
)

/** Result of one shutter press, before any decoding or composition. */
internal data class DualCaptureOutcome(
    val back: CapturedFrame?,
    val front: CapturedFrame?,
    val failures: List<CaptureFailure> = emptyList(),
) {
    val isPartial: Boolean get() = (back == null) != (front == null)

    val isTotalFailure: Boolean get() = back == null && front == null

    val frames: List<CapturedFrame> get() = listOfNotNull(back, front)
}

/** Shared failure projection: the outcome is the source of truth, this only names what was missing. */
internal fun failuresFor(back: CapturedFrame?, front: CapturedFrame?): List<CaptureFailure> =
    buildList {
        if (back == null) add(CaptureFailure(CameraSelector.LENS_FACING_BACK))
        if (front == null) add(CaptureFailure(CameraSelector.LENS_FACING_FRONT))
    }
