package com.mijick.camera.core

/** Pure clamp helpers ported from `CaptureDevice.swift`; unit tested without Android hardware. */
object CameraClamps {

    /** iOS caps the zoom factor at 5x regardless of the device maximum. */
    const val MAX_ZOOM = 5f

    /** iOS: `max(min(factor, min(maxZoom, 5)), minZoom)` */
    fun zoom(requested: Float, minZoom: Float, maxZoom: Float): Float =
        requested.coerceIn(minZoom, minOf(maxZoom, MAX_ZOOM))

    /** iOS: `max(min(iso, maxISO), minISO)` */
    fun iso(requested: Float, minIso: Float, maxIso: Float): Float =
        requested.coerceIn(minIso, maxIso)

    /** iOS: `max(min(duration, maxDuration), minDuration)` in seconds. */
    fun exposureDuration(requestedSeconds: Double, minSeconds: Double, maxSeconds: Double): Double =
        requestedSeconds.coerceIn(minSeconds, maxSeconds)

    /** iOS: `max(min(bias, maxBias), minBias)` */
    fun exposureTargetBias(requested: Float, minBias: Float, maxBias: Float): Float =
        requested.coerceIn(minBias, maxBias)

    /** iOS: `max(min(frameRate, maxFrameRate), minFrameRate)` */
    fun frameRate(requested: Int, minFrameRate: Int, maxFrameRate: Int): Int =
        requested.coerceIn(minFrameRate, maxFrameRate)

    /** Picks an fps range the device actually advertises, closest to the requested rate. */
    fun fpsRange(requested: Int, available: List<ClosedRange<Int>>): ClosedRange<Int>? {
        if (available.isEmpty()) return null
        // A fixed range the device advertises beats a wider one it also advertises.
        val exact = available.firstOrNull { it.start == requested && it.endInclusive == requested }
        if (exact != null) return exact
        available.firstOrNull { requested in it }?.let { return it }
        // Out of every advertised band: pick the nearest advertised boundary band.
        return available.minByOrNull { range ->
            when {
                requested < range.start -> range.start - requested
                requested > range.endInclusive -> requested - range.endInclusive
                else -> 0
            }
        }
    }
}

/**
 * The Camera2 request pieces a [CameraExposure] resolves to. Kept free of `CaptureRequest` so the
 * decision is unit testable without a camera or an Android runtime.
 */
internal data class ExposureRequest(
    /** `true` = force AE off, `false` = force AE on, `null` = leave the camera's AE mode alone. */
    val autoExposureEnabled: Boolean?,
    val exposureTimeNs: Long?,
    val sensitivity: Int?,
    val compensationIndex: Int?,
)

/**
 * Resolves [exposure] against the device ranges. A custom value only turns AE off when it actually
 * produced a manual setting, which mirrors what the camera would otherwise silently ignore.
 */
internal fun buildExposureRequest(
    exposure: CameraExposure,
    exposureRangeNs: LongRange?,
    sensitivityRange: IntRange?,
    compensationStep: Float,
    compensationRange: IntRange?,
): ExposureRequest {
    var autoExposureEnabled: Boolean? = null
    var exposureTimeNs: Long? = null
    var sensitivity: Int? = null

    if (exposure.mode == ExposureMode.CUSTOM) {
        if (exposureRangeNs != null && exposure.durationSeconds > 0) {
            val seconds = CameraClamps.exposureDuration(
                exposure.durationSeconds,
                exposureRangeNs.first / 1_000_000_000.0,
                exposureRangeNs.last / 1_000_000_000.0,
            )
            autoExposureEnabled = false
            exposureTimeNs = (seconds * 1_000_000_000).toLong()
        }
        if (sensitivityRange != null && exposure.iso > 0) {
            autoExposureEnabled = false
            sensitivity = CameraClamps.iso(
                exposure.iso,
                sensitivityRange.first.toFloat(),
                sensitivityRange.last.toFloat(),
            ).toInt()
        }
    } else {
        autoExposureEnabled = true
    }

    val compensationIndex = if (compensationStep > 0f && compensationRange != null) {
        Math.round(exposure.targetBias / compensationStep)
            .coerceIn(compensationRange.first, compensationRange.last)
    } else {
        null
    }

    return ExposureRequest(
        autoExposureEnabled = autoExposureEnabled,
        exposureTimeNs = exposureTimeNs,
        sensitivity = sensitivity,
        compensationIndex = compensationIndex,
    )
}
