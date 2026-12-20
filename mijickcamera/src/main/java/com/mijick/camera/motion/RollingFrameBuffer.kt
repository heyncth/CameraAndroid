package com.mijick.camera.motion

/**
 * Rolling pre/post-roll storage (`docs/motion_snapshot.md` §4).
 *
 * Pure logic — no Android types. The Phase 3 glue feeds JPEG bytes (already compressed on
 * the analyzer thread) and PCM chunks from AudioRecord, and reads slices back for the
 * engine. All methods are synchronized: analyzer thread writes, capture thread reads.
 */
class RollingFrameBuffer(
    private val frames: MotionFrameRing = MotionFrameRing(),
    private val pcm: PcmRing = PcmRing(),
) {

    @Volatile
    private var audioAnchor: AudioAnchor? = null

    @Synchronized
    fun insertFrame(frame: MotionFrame) = frames.insert(frame)

    /** Pure predicate: would [timestampNs] pass the sampling gate? Lets the analyzer skip cost early. */
    @Synchronized
    fun wouldAccept(timestampNs: Long): Boolean = frames.wouldAccept(timestampNs)

    @Synchronized
    fun insertPcm(chunk: PcmChunk) = pcm.insert(chunk)

    @Synchronized
    fun updateAudioAnchor(anchor: AudioAnchor?) {
        val previous = audioAnchor
        if (anchor != null && !anchor.isValid) return
        if (anchor != null && !AudioAnchors.sameSession(previous, anchor)) {
            // Frame counter reset (stop/start): old chunks no longer map — drop them.
            pcm.clear()
        }
        audioAnchor = anchor
    }

    fun latestAudioAnchor(): AudioAnchor? = audioAnchor

    @Synchronized
    fun newestFrameTs(): Long = frames.newestTsNs

    @Synchronized
    fun gapCount(): Int = frames.gapCount

    /** Frames with `startInclusive <= timestampNs <= endInclusive`, oldest first. */
    @Synchronized
    fun sliceFrames(startInclusive: Long, endInclusive: Long): List<MotionFrame> =
        frames.slice(startInclusive, endInclusive)

    /** Chunks whose mapped start falls in `[startInclusive, endInclusive]`; empty without an anchor. */
    @Synchronized
    fun sliceAudio(
        startInclusive: Long,
        endInclusive: Long,
        anchor: AudioAnchor? = audioAnchor,
        mapper: SessionClockMapper,
    ): List<TimedPcm> {
        val resolved = anchor ?: return emptyList()
        return pcm.slice(startInclusive, endInclusive, resolved, mapper)
    }

    @Synchronized
    fun reset() {
        frames.clear()
        pcm.clear()
        audioAnchor = null
    }

    companion object {
        const val PRE_ROLL_NS = 1_500_000_000L
        const val POST_ROLL_NS = 1_500_000_000L

        /** Ring window: post-roll + slack for JPEG latency so the pre slice survives `takePicture`. */
        const val WINDOW_NS = 3_500_000_000L

        /** 30 fps accept cap (33.3 ms): VFR (14, 30) AE can deliver up to 30 fps. */
        const val MIN_INTERVAL_NS = 33_333_334L

        /** An accepted-frame jump beyond this is an analyzer stall, not sampling. */
        const val GAP_THRESHOLD_NS = 100_000_000L

        /** 3.5 s window × up to 30 fps × ~75 KB at q70 ≈ 7.9 MB; 7.5 MB cap trims oldest. */
        const val FRAME_MAX_BYTES = 7_500_000L
        const val PCM_MAX_BYTES = 2_000_000L

        /** JPEG must arrive within this wall time after the shutter or the capture aborts. */
        const val AWAIT_JPEG_TIMEOUT_NS = 3_000_000_000L

        /** Post-roll hard stop even when analysis stalls (P3). */
        const val WALL_TIMEOUT_NS = 4_000_000_000L

        const val DEFAULT_SAMPLE_RATE = 48_000
    }
}

/** JPEG ring: window + byte + sampling bounds, gap counting, range slicing. */
class MotionFrameRing(
    private val windowNs: Long = RollingFrameBuffer.WINDOW_NS,
    private val minIntervalNs: Long = RollingFrameBuffer.MIN_INTERVAL_NS,
    private val gapThresholdNs: Long = RollingFrameBuffer.GAP_THRESHOLD_NS,
    private val maxBytes: Long = RollingFrameBuffer.FRAME_MAX_BYTES,
) {
    private val items = ArrayDeque<MotionFrame>()
    private var totalBytes = 0L
    private var lastAcceptedNs = Long.MIN_VALUE
    var gapCount = 0
        private set

    val newestTsNs: Long get() = items.lastOrNull()?.timestampNs ?: Long.MIN_VALUE

    fun wouldAccept(timestampNs: Long): Boolean =
        lastAcceptedNs == Long.MIN_VALUE || timestampNs - lastAcceptedNs >= minIntervalNs

    fun insert(frame: MotionFrame) {
        // Time moves even when the frame is rejected: prune against its timestamp.
        pruneWindow(frame.timestampNs)
        if (lastAcceptedNs != Long.MIN_VALUE && frame.timestampNs - lastAcceptedNs < minIntervalNs) {
            return
        }
        if (lastAcceptedNs != Long.MIN_VALUE && frame.timestampNs - lastAcceptedNs > gapThresholdNs) {
            gapCount++
        }
        lastAcceptedNs = frame.timestampNs
        items.addLast(frame)
        totalBytes += frame.jpegBytes.size.toLong()
        pruneBytes()
    }

    fun slice(startInclusive: Long, endInclusive: Long): List<MotionFrame> =
        items.filter { it.timestampNs in startInclusive..endInclusive }

    fun clear() {
        items.clear()
        totalBytes = 0
        lastAcceptedNs = Long.MIN_VALUE
        gapCount = 0
    }

    private fun pruneWindow(nowNs: Long) {
        val cutoff = nowNs - windowNs
        while (items.isNotEmpty() && items.first().timestampNs < cutoff) {
            totalBytes -= items.removeFirst().jpegBytes.size.toLong()
        }
    }

    private fun pruneBytes() {
        while (totalBytes > maxBytes && items.size > 1) {
            totalBytes -= items.removeFirst().jpegBytes.size.toLong()
        }
    }
}

/** PCM16 mono ring bounded by window and bytes; slices via an [AudioAnchor]. */
class PcmRing(
    private val sampleRate: Int = RollingFrameBuffer.DEFAULT_SAMPLE_RATE,
    private val windowNs: Long = RollingFrameBuffer.WINDOW_NS,
    private val maxBytes: Long = RollingFrameBuffer.PCM_MAX_BYTES,
) {
    private val items = ArrayDeque<PcmChunk>()
    private var totalBytes = 0L

    fun insert(chunk: PcmChunk) {
        items.addLast(chunk)
        totalBytes += chunk.data.size.toLong()
        prune()
    }

    /**
     * Maps chunk starts with the anchor (`T + (startFrame − F)/sr`, P2) into the session
     * clock, then keeps the chunks whose start lies in the requested range.
     */
    fun slice(
        startInclusive: Long,
        endInclusive: Long,
        anchor: AudioAnchor,
        mapper: SessionClockMapper,
    ): List<TimedPcm> {
        if (!anchor.isValid) return emptyList()
        return items.mapNotNull { chunk ->
            val sessionNs = mapper.nanoToSession(anchor.nanoTimeOf(chunk.startFrame))
            if (sessionNs in startInclusive..endInclusive) {
                TimedPcm(chunk.data, sessionNs)
            } else {
                null
            }
        }
    }

    fun clear() {
        items.clear()
        totalBytes = 0
    }

    private fun prune() {
        val newestEnd = items.lastOrNull()?.let { it.startFrame + framesOf(it) } ?: return
        val windowFrames = windowNs * sampleRate / 1_000_000_000L
        val cutoff = newestEnd - windowFrames
        while (items.size > 1) {
            val first = items.first()
            val end = first.startFrame + framesOf(first)
            val tooOld = end < cutoff
            val overBytes = totalBytes > maxBytes
            if (!tooOld && !overBytes) break
            totalBytes -= items.removeFirst().data.size.toLong()
        }
    }

    private fun framesOf(chunk: PcmChunk): Long = chunk.data.size.toLong() / 2 // PCM16 mono
}
