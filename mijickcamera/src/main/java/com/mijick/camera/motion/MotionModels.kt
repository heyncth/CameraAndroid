package com.mijick.camera.motion

/**
 * Motion Snapshot data models (`docs/motion_snapshot.md`).
 *
 * All timestamps are nanoseconds in the session clock produced by [SessionClockMapper]
 * unless a field name says `raw` (sensor domain) or `nano` (System.nanoTime domain).
 */

/** One JPEG-compressed analysis frame held in the pre/post-roll rings. */
class MotionFrame(
    val jpegBytes: ByteArray,
    val timestampNs: Long,
    /** Sensor rotation captured with the frame; applied at encode time, not on the analysis hot path. */
    val rotationDegrees: Int = 0,
    /** Front-camera mirror captured with the frame; applied at encode time. */
    val mirrored: Boolean = false,
)

/** Raw PCM read from AudioRecord; [startFrame] is the capture-stream frame index of its first sample. */
class PcmChunk(
    val data: ByteArray,
    val startFrame: Long,
)

/** How a capture's audio timestamps were established. */
enum class AudioConfidence {
    /** Mapped from a valid `AudioRecord.getTimestamp` anchor. */
    MAPPED,

    /** Anchor deadline passed; arrival-time mapping, lower trust. */
    ARRIVAL_FALLBACK,

    /** No usable audio timeline — encode video-only. */
    NONE,
}

/** Anchor on the audio capture timeline. */
class AudioAnchor(
    val framePosition: Long,
    val nanoTimeNs: Long,
    val sampleRate: Int,
    /** How this anchor was established — see P2 in `docs/motion_snapshot.md`. */
    val confidence: AudioConfidence = AudioConfidence.MAPPED,
) {
    val isValid: Boolean
        get() = framePosition > 0 && nanoTimeNs > 0 && sampleRate > 0

    /**
     * Capture time (nanoTime domain) of [startFrame], from the anchor point
     * `T + (startFrame − F) / sampleRate`. Both frame positions must belong to the same
     * recording session — `startRecording()` after `stop()` resets them.
     */
    fun nanoTimeOf(startFrame: Long): Long =
        nanoTimeNs + (startFrame - framePosition) * 1_000_000_000L / sampleRate
}

/** A PCM chunk placed on the session timeline. */
class TimedPcm(
    val data: ByteArray,
    val startSessionNs: Long,
)

/** Anchor construction and session continuity rules (P2). */
object AudioAnchors {

    /** `startRecording()` after `stop()` resets frame positions — a backward jump is a new session. */
    fun sameSession(previous: AudioAnchor?, next: AudioAnchor): Boolean =
        previous == null || next.framePosition >= previous.framePosition

    /**
     * Arrival-time fallback used only after the `getTimestamp` deadline passes (P2):
     * frames read so far are mapped to the arrival instant. Lower trust — callers must
     * keep [AudioConfidence.ARRIVAL_FALLBACK] on the anchor.
     */
    fun arrivalFallback(
        framesRead: Long,
        arrivalNanoTimeNs: Long,
        sampleRate: Int,
    ): AudioAnchor = AudioAnchor(
        framePosition = framesRead,
        nanoTimeNs = arrivalNanoTimeNs,
        sampleRate = sampleRate,
        confidence = AudioConfidence.ARRIVAL_FALLBACK,
    )
}

/**
 * Everything the encoder (Phase 2) needs for one capture. Spans are actual, never assumed:
 * a short analysis stall yields a shorter video, recorded here.
 */
class MotionPending(
    val generation: Int,
    /** Captured JPEG exposure time, session clock. */
    val anchorNs: Long,
    val preFrames: List<MotionFrame>,
    val postFrames: List<MotionFrame>,
    val preAudio: List<TimedPcm>,
    val postAudio: List<TimedPcm>,
    /** Actual pre-roll covered: `anchorNs − oldest pre frame`, 0 when no frames. */
    val preSpanNs: Long,
    /** Actual post-roll covered: `newest post frame − anchorNs`, 0 when no frames. */
    val postSpanNs: Long,
    /** Audio start − video start in the session clock; 0 without audio. */
    val avSkewNs: Long,
    val audioConfidence: AudioConfidence,
    val gapCount: Int,
) {
    val videoOnly: Boolean get() = audioConfidence == AudioConfidence.NONE
}
