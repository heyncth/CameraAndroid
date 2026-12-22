package com.mijick.camera.motion

/**
 * Capture state machine (`docs/motion_snapshot.md` §5).
 *
 * ```
 * IDLE → AWAITING_JPEG → COLLECTING_POST → Ready(MotionPending)
 * ```
 *
 * Not thread-safe: the Phase 3 glue serializes all calls on one executor. Wall time is
 * injected so tests can drive the timeouts; frame time comes from the buffer (session clock).
 */
class MotionCaptureEngine(
    private val buffer: RollingFrameBuffer,
    private val mapper: SessionClockMapper,
) {

    enum class State { IDLE, AWAITING_JPEG, COLLECTING_POST }

    sealed interface Result {
        data object Pending : Result
        data class Ready(val pending: MotionPending) : Result
        data object Aborted : Result
    }

    var state: State = State.IDLE
        private set

    /** Bumped on every begin and every abort; stale generations never deliver (P3/§5). */
    var generation: Int = 0
        private set

    private var shutterWallNs = 0L
    private var postWallStartNs = 0L
    private var anchorNs = 0L
    private var preFrames: List<MotionFrame> = emptyList()
    private var preAudio: List<TimedPcm> = emptyList()

    /** Shutter pressed. Returns the generation to pass onward, or null when busy (single-flight). */
    fun beginCapture(nowWallNs: Long): Int? {
        if (state != State.IDLE) return null
        generation++
        state = State.AWAITING_JPEG
        shutterWallNs = nowWallNs
        return generation
    }

    /**
     * JPEG exposure timestamp arrived (raw sensor domain). Freezes the pre-roll slices
     * against the anchor and opens the post-roll window. Returns false when the generation
     * is stale — the caller must then deliver the photo as a plain capture.
     */
    fun onJpegArrived(generation: Int, rawAnchorNs: Long, nowWallNs: Long): Boolean {
        if (state != State.AWAITING_JPEG || generation != this.generation) return false
        anchorNs = mapper.cameraToSession(rawAnchorNs)
        preFrames = buffer.sliceFrames(anchorNs - RollingFrameBuffer.PRE_ROLL_NS, anchorNs)
        preAudio = buffer.sliceAudio(
            anchorNs - RollingFrameBuffer.PRE_ROLL_NS,
            anchorNs,
            mapper = mapper,
        )
        postWallStartNs = nowWallNs
        state = State.COLLECTING_POST
        return true
    }

    /**
     * Drives the post-roll: [Pending] until the sensor condition or the wall timeout,
     * then [Ready] with the frozen data, or [Aborted] for a stale/cancelled generation.
     */
    fun poll(generation: Int, nowWallNs: Long): Result {
        if (generation != this.generation) return Result.Aborted
        return when (state) {
            State.IDLE -> Result.Aborted

            State.AWAITING_JPEG -> {
                if (nowWallNs - shutterWallNs > RollingFrameBuffer.AWAIT_JPEG_TIMEOUT_NS) {
                    abort()
                    Result.Aborted
                } else {
                    Result.Pending
                }
            }

            State.COLLECTING_POST -> {
                val sensorDone =
                    buffer.newestFrameTs() >= anchorNs + RollingFrameBuffer.POST_ROLL_NS
                val wallDone =
                    nowWallNs - postWallStartNs > RollingFrameBuffer.WALL_TIMEOUT_NS
                if (!sensorDone && !wallDone) {
                    Result.Pending
                } else {
                    Result.Ready(finalize(generation))
                }
            }
        }
    }

    /** Cancel from any source (mode switch, rebind, capture error). Bumps the generation. */
    fun cancel() {
        if (state == State.IDLE) return
        abort()
    }

    /**
     * Lifecycle teardown (rebind/gallery/mode): freeze the post-roll with whatever frames are
     * buffered and hand the pending encode off instead of aborting. Returns null unless a JPEG
     * anchor already opened the post-roll window — AWAITING_JPEG keeps the plain-photo path.
     * No generation bump: state goes IDLE so a concurrent poll returns Aborted without
     * delivering; single delivery is guaranteed by the caller holding MotionSession.lock.
     */
    fun finishNow(generation: Int): MotionPending? {
        if (state != State.COLLECTING_POST || generation != this.generation) return null
        return finalize(generation)
    }

    private fun abort() {
        state = State.IDLE
        generation++
        preFrames = emptyList()
        preAudio = emptyList()
    }

    private fun finalize(generation: Int): MotionPending {
        val postFrames = buffer.sliceFrames(anchorNs + 1, Long.MAX_VALUE)
        val postAudio = buffer.sliceAudio(anchorNs + 1, Long.MAX_VALUE, mapper = mapper)
        val anchor = buffer.latestAudioAnchor()
        val confidence = when {
            anchor == null -> AudioConfidence.NONE
            preAudio.isEmpty() && postAudio.isEmpty() -> AudioConfidence.NONE
            else -> anchor.confidence
        }
        val pending = MotionPending(
            generation = generation,
            anchorNs = anchorNs,
            preFrames = preFrames,
            postFrames = postFrames,
            preAudio = preAudio,
            postAudio = postAudio,
            preSpanNs = preFrames.firstOrNull()?.let { anchorNs - it.timestampNs } ?: 0L,
            postSpanNs = postFrames.lastOrNull()?.let { it.timestampNs - anchorNs } ?: 0L,
            avSkewNs = if (preAudio.isNotEmpty() && preFrames.isNotEmpty()) {
                preAudio.first().startSessionNs - preFrames.first().timestampNs
            } else {
                0L
            },
            audioConfidence = confidence,
            gapCount = buffer.gapCount(),
        )
        state = State.IDLE
        preFrames = emptyList()
        preAudio = emptyList()
        return pending
    }
}
