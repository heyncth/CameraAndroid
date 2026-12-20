package com.mijick.camera.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** P2 audio anchor mapping, continuity and confidence (`docs/motion_snapshot.md`). */
class AudioTimestampTest {

    private val sampleRate = 48_000

    // --------------------------------------------------------------- AudioAnchor

    @Test
    fun `chunk start maps from the anchor point`() {
        // Anchor: frame 4800 (0.1 s) captured at 5 s → frame 0 was captured at 4.9 s.
        val anchor = AudioAnchor(framePosition = 4_800, nanoTimeNs = 5_000_000_000L, sampleRate = sampleRate)
        assertEquals(4_900_000_000L, anchor.nanoTimeOf(0))
        assertEquals(5_000_000_000L, anchor.nanoTimeOf(4_800))
        // One second after the anchor.
        assertEquals(6_000_000_000L, anchor.nanoTimeOf(4_800L + sampleRate))
    }

    @Test
    fun `chunk start before the anchor maps backwards`() {
        val anchor = AudioAnchor(framePosition = 48_000, nanoTimeNs = 10_000_000_000L, sampleRate = sampleRate)
        // 0.5 s before the anchor.
        assertEquals(9_500_000_000L, anchor.nanoTimeOf(48_000L - sampleRate / 2))
    }

    @Test
    fun `anchor validity rejects zeroed timestamps`() {
        assertTrue(AudioAnchor(100, 1_000, sampleRate).isValid)
        assertFalse(AudioAnchor(0, 1_000, sampleRate).isValid)
        assertFalse(AudioAnchor(100, 0, sampleRate).isValid)
        assertFalse(AudioAnchor(100, 1_000, 0).isValid)
    }

    // ------------------------------------------------------------ AudioAnchors

    @Test
    fun `frame position reset breaks the session`() {
        val previous = AudioAnchor(1_000, 1_000, sampleRate)
        assertTrue(AudioAnchors.sameSession(previous, AudioAnchor(1_500, 2_000, sampleRate)))
        assertFalse(AudioAnchors.sameSession(previous, AudioAnchor(10, 3_000, sampleRate)))
        // First anchor of a session always fits.
        assertTrue(AudioAnchors.sameSession(null, AudioAnchor(10, 3_000, sampleRate)))
    }

    @Test
    fun `arrival fallback is marked with its own confidence`() {
        val anchor = AudioAnchors.arrivalFallback(
            framesRead = 48_000,
            arrivalNanoTimeNs = 9_000_000_000L,
            sampleRate = sampleRate,
        )
        assertEquals(AudioConfidence.ARRIVAL_FALLBACK, anchor.confidence)
        assertTrue(anchor.isValid)
        // Frames read so far map to the arrival instant; earlier chunks fall behind it.
        assertEquals(9_000_000_000L, anchor.nanoTimeOf(48_000))
        assertEquals(8_500_000_000L, anchor.nanoTimeOf(48_000L - sampleRate / 2))
    }

    // --------------------------------------------------- PcmRing slice mapping

    @Test
    fun `slices keep only chunks inside the session-clock range`() {
        val ring = PcmRing(sampleRate = sampleRate)
        val mapper = SessionClockMapper(realtimeSource = false)
        val anchor = AudioAnchor(framePosition = 4_800, nanoTimeNs = 9_950_000_000L, sampleRate = sampleRate)
        ring.insert(PcmChunk(ByteArray(4), startFrame = 0)) // 9.85 s
        ring.insert(PcmChunk(ByteArray(4), startFrame = 4_800)) // 9.95 s
        ring.insert(PcmChunk(ByteArray(4), startFrame = 9_600)) // 10.05 s

        val pre = ring.slice(8_500_000_000L, 10_000_000_000L, anchor, mapper)
        assertEquals(listOf(9_850_000_000L, 9_950_000_000L), pre.map { it.startSessionNs })

        val post = ring.slice(10_000_000_001L, Long.MAX_VALUE, anchor, mapper)
        assertEquals(listOf(10_050_000_000L), post.map { it.startSessionNs })
    }

    @Test
    fun `invalid anchor yields no audio slices`() {
        val ring = PcmRing(sampleRate = sampleRate)
        val mapper = SessionClockMapper(realtimeSource = false)
        ring.insert(PcmChunk(ByteArray(4), startFrame = 0))
        val invalid = AudioAnchor(framePosition = 0, nanoTimeNs = 0, sampleRate = 0)
        assertTrue(ring.slice(0, Long.MAX_VALUE, invalid, mapper).isEmpty())
    }

    @Test
    fun `realtime mapper shifts audio into the camera session clock`() {
        val ring = PcmRing(sampleRate = sampleRate)
        val mapper = SessionClockMapper(realtimeSource = true)
        mapper.bind(measuredOffsetNs = 500)
        val anchor = AudioAnchor(framePosition = 4_800, nanoTimeNs = 9_950_000_000L, sampleRate = sampleRate)
        ring.insert(PcmChunk(ByteArray(4), startFrame = 0)) // nano 9.85 s = session clock

        val timed = ring.slice(0, Long.MAX_VALUE, anchor, mapper)
        assertEquals(listOf(9_850_000_000L), timed.map { it.startSessionNs })
        // Camera side of the same mapper lands on the same clock: raw − offset.
        assertEquals(9_850_000_000L, mapper.cameraToSession(9_850_000_500L))
    }

    @Test
    fun `pcm ring respects the byte cap`() {
        val ring = PcmRing(sampleRate = sampleRate, windowNs = Long.MAX_VALUE, maxBytes = 100)
        ring.insert(PcmChunk(ByteArray(60), startFrame = 0))
        ring.insert(PcmChunk(ByteArray(60), startFrame = 48_000))
        ring.insert(PcmChunk(ByteArray(60), startFrame = 96_000))
        // 180 bytes over the 100-byte cap → oldest chunks go, the newest survives.
        val anchor = AudioAnchor(framePosition = 96_000, nanoTimeNs = 1_000_000_000L, sampleRate = sampleRate)
        val mapper = SessionClockMapper(realtimeSource = false)
        val kept = ring.slice(0, Long.MAX_VALUE, anchor, mapper)
        assertEquals(1, kept.size)
    }
}
