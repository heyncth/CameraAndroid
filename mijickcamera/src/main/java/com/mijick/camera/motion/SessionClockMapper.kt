package com.mijick.camera.motion

/**
 * Camera↔session clock conversion (`docs/motion_snapshot.md` §P1).
 *
 * The session clock is the timeline every Motion Snapshot timestamp lives on:
 * `REALTIME` cameras are shifted onto it by the offset measured at bind time,
 * `UNKNOWN` cameras pass through raw. The offset is re-measured on every bind —
 * a session restart may land in a different clock domain.
 */
class SessionClockMapper(private val realtimeSource: Boolean) {

    /** `elapsedRealtimeNanos() − nanoTime()` measured at bind; only meaningful for REALTIME. */
    private var offsetNs: Long = 0L

    fun bind(measuredOffsetNs: Long) {
        offsetNs = if (realtimeSource) measuredOffsetNs else 0L
    }

    /** Sensor timestamp → session clock. */
    fun cameraToSession(rawNs: Long): Long = if (realtimeSource) rawNs - offsetNs else rawNs

    /**
     * `System.nanoTime()` domain (AudioRecord TIMEBASE_MONOTONIC) → session clock.
     * The session clock *is* the nanoTime domain: REALTIME camera ts are shifted down by
     * the bind offset, UNKNOWN camera ts already sit on it.
     */
    fun nanoToSession(nanoNs: Long): Long = nanoNs
}

/**
 * Detects a camera clock that stops tracking real time (P1: `UNKNOWN` is only *roughly*
 * uptime-based). Feeds paired deltas — camera frames vs `nanoTime` over the same stretch —
 * and flags once the accumulated divergence passes [maxAccumulatedNs].
 */
class ClockDriftProbe(private val maxAccumulatedNs: Long = DEFAULT_MAX_DRIFT_NS) {

    private var accumulatedNs: Long = 0L
    private var unstable: Boolean = false

    val isUnstable: Boolean get() = unstable

    /** Returns true once the clock can no longer be trusted. */
    fun add(cameraDeltaNs: Long, nanoDeltaNs: Long): Boolean {
        if (unstable) return true
        accumulatedNs += abs(cameraDeltaNs - nanoDeltaNs)
        if (accumulatedNs > maxAccumulatedNs) unstable = true
        return unstable
    }

    companion object {
        const val DEFAULT_MAX_DRIFT_NS = 50_000_000L

        private fun abs(v: Long): Long = if (v < 0) -v else v
    }
}

/**
 * PTS rules for the Phase 2 encoder (P5). Kept here so the math is unit-tested before
 * any MediaCodec exists: duplicates clamp, real regressions abort.
 */
object MotionPts {

    /** Regression at or beyond this (µs) aborts the encode → plain photo fallback. */
    const val REGRESSION_ABORT_US = 10_000L

    const val DUPLICATE_SLACK_US = 1_000L

    sealed interface Result {
        data class Accept(val ptsUs: Long, val clamped: Boolean) : Result
        data object Abort : Result
    }

    /**
     * Next presentation time in µs for a frame arriving with [rawPtsUs].
     * Small duplicates regressions clamp; anything worse than [REGRESSION_ABORT_US]
     * behind [lastPtsUs] aborts so a broken timeline is never papered over.
     */
    fun next(lastPtsUs: Long?, rawPtsUs: Long): Result {
        if (lastPtsUs == null) {
            return Result.Accept(rawPtsUs.coerceAtLeast(0L), clamped = rawPtsUs < 0)
        }
        if (rawPtsUs > lastPtsUs) return Result.Accept(rawPtsUs, clamped = false)
        val behindUs = lastPtsUs - rawPtsUs
        return if (behindUs > REGRESSION_ABORT_US) {
            Result.Abort
        } else {
            Result.Accept(lastPtsUs + 1L, clamped = true)
        }
    }
}
