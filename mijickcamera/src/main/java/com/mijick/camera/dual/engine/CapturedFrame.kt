package com.mijick.camera.dual.engine

import androidx.camera.core.CameraSelector
import java.io.File
import kotlin.math.abs

/**
 * Capture tier actually used for a shot.
 *
 * Public because [com.mijick.camera.dual.DualUiState.Ready] reports it to the camera chrome.
 */
enum class DualTier { CONCURRENT, SEQUENTIAL }

/**
 * Timebase of `ImageInfo.timestamp`.
 *
 * Camera timestamps may only be compared **across two different camera devices** when both report
 * REALTIME; UNKNOWN timestamps are monotonic but not comparable between devices.
 */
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
    /**
     * Wall-clock reading taken when the capture callback arrived. Only used as an approximate
     * fallback for the delta when [timestampSource] is UNKNOWN; it includes encode/copy latency and
     * is therefore an upper bound, never an exact exposure delta.
     */
    val callbackElapsedRealtimeNs: Long = timestampNs,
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
    val tier: DualTier,
    val failures: List<CaptureFailure> = emptyList(),
) {
    val isPartial: Boolean get() = (back == null) != (front == null)

    val isTotalFailure: Boolean get() = back == null && front == null

    val frames: List<CapturedFrame> get() = listOfNotNull(back, front)

    /** Both cameras reported REALTIME, so their sensor timestamps share one timebase. */
    val deltaTrusted: Boolean
        get() = back != null && front != null &&
            back.timestampSource == TimestampSource.REALTIME &&
            front.timestampSource == TimestampSource.REALTIME

    /** A delta is available but is not a trustworthy exposure delta. */
    val deltaApproximate: Boolean
        get() = back != null && front != null && !deltaTrusted

    /**
     * `abs(T_front − T_back)` in milliseconds. Falls back to callback wall-clock readings when the
     * sensor timestamps are not comparable, which is why [deltaApproximate] must be checked.
     */
    val deltaMs: Long?
        get() {
            val back = back ?: return null
            val front = front ?: return null
            val deltaNs = if (deltaTrusted) {
                abs(back.timestampNs - front.timestampNs)
            } else {
                abs(back.callbackElapsedRealtimeNs - front.callbackElapsedRealtimeNs)
            }
            return deltaNs / 1_000_000L
        }

    /**
     * Delta warning policy: only the sequential tier can drift badly enough to matter, and the value
     * is only shown when both cameras shared a timebase. Concurrent shots suppress it entirely.
     */
    fun shouldWarnDelta(thresholdMs: Long): Boolean =
        tier == DualTier.SEQUENTIAL && deltaTrusted && (deltaMs ?: 0L) > thresholdMs
}

/** Shared failure projection: the outcome is the source of truth, this only names what was missing. */
internal fun failuresFor(back: CapturedFrame?, front: CapturedFrame?): List<CaptureFailure> =
    buildList {
        if (back == null) add(CaptureFailure(CameraSelector.LENS_FACING_BACK))
        if (front == null) add(CaptureFailure(CameraSelector.LENS_FACING_FRONT))
    }
