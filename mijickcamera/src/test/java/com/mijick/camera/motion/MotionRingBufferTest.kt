package com.mijick.camera.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionRingBufferTest {

    private fun frame(tsNs: Long, size: Int = 8) = MotionFrame(ByteArray(size), tsNs)

    // ------------------------------------------------------------- MotionFrameRing

    @Test
    fun `frames older than the window are pruned`() {
        val ring = MotionFrameRing(windowNs = 1_000, minIntervalNs = 0, gapThresholdNs = Long.MAX_VALUE)
        ring.insert(frame(0))
        ring.insert(frame(500))
        ring.insert(frame(2_000)) // cutoff 1_000 → drops 0 and 500
        assertEquals(listOf(2_000L), ring.slice(Long.MIN_VALUE, Long.MAX_VALUE).map { it.timestampNs })
    }

    @Test
    fun `byte cap drops oldest frames but keeps one`() {
        val ring = MotionFrameRing(windowNs = Long.MAX_VALUE, minIntervalNs = 0, maxBytes = 25)
        ring.insert(frame(0, size = 10))
        ring.insert(frame(10, size = 10))
        ring.insert(frame(20, size = 10)) // 30 > 25 → drop first
        val kept = ring.slice(Long.MIN_VALUE, Long.MAX_VALUE)
        assertEquals(listOf(10L, 20L), kept.map { it.timestampNs })
        ring.insert(frame(30, size = 10))
        val kept2 = ring.slice(Long.MIN_VALUE, Long.MAX_VALUE)
        assertEquals(listOf(20L, 30L), kept2.map { it.timestampNs })
        assertEquals(2, kept2.size)
    }

    @Test
    fun `sampling cap rejects frames closer than the interval`() {
        val ring = MotionFrameRing(windowNs = Long.MAX_VALUE, minIntervalNs = 66_000_000)
        ring.insert(frame(0))
        ring.insert(frame(33_000_000)) // rejected
        ring.insert(frame(65_999_999)) // rejected
        ring.insert(frame(66_000_000)) // boundary accepted
        assertEquals(listOf(0L, 66_000_000L), ring.slice(Long.MIN_VALUE, Long.MAX_VALUE).map { it.timestampNs })
    }

    @Test
    fun `wouldAccept mirrors the sampling gate without mutating state`() {
        val ring = MotionFrameRing(windowNs = Long.MAX_VALUE, minIntervalNs = 41_666_667)
        assertTrue(ring.wouldAccept(0))
        ring.insert(frame(0))
        assertFalse(ring.wouldAccept(41_666_666)) // one ns short
        assertTrue(ring.wouldAccept(41_666_667)) // boundary, like insert
        assertEquals(1, ring.slice(Long.MIN_VALUE, Long.MAX_VALUE).size) // pure predicate
    }

    @Test
    fun `analyzer stalls count as gaps but sampling does not`() {
        val ring = MotionFrameRing(windowNs = Long.MAX_VALUE, minIntervalNs = 66_000_000, gapThresholdNs = 150_000_000)
        ring.insert(frame(0))
        ring.insert(frame(66_000_000)) // normal cadence
        ring.insert(frame(132_000_000))
        ring.insert(frame(400_000_000)) // 268 ms stall
        ring.insert(frame(466_000_000))
        assertEquals(1, ring.gapCount)
    }

    @Test
    fun `slice bounds are inclusive on both ends`() {
        val ring = MotionFrameRing(windowNs = Long.MAX_VALUE, minIntervalNs = 0)
        ring.insert(frame(100))
        ring.insert(frame(200))
        ring.insert(frame(300))
        assertEquals(listOf(200L, 300L), ring.slice(200, 300).map { it.timestampNs })
        assertEquals(emptyList<Long>(), ring.slice(400, 500).map { it.timestampNs })
    }

    // ------------------------------------------------------------- RollingFrameBuffer

    @Test
    fun `pre-roll slice uses the jpeg anchor window`() {
        val buffer = RollingFrameBuffer()
        val anchor = 10_000_000_000L
        buffer.insertFrame(frame(anchor - RollingFrameBuffer.PRE_ROLL_NS)) // exactly 1.5 s before
        buffer.insertFrame(frame(anchor - 800_000_000))
        buffer.insertFrame(frame(anchor - 100_000_000))
        buffer.insertFrame(frame(anchor + RollingFrameBuffer.POST_ROLL_NS)) // post side
        val pre = buffer.sliceFrames(anchor - RollingFrameBuffer.PRE_ROLL_NS, anchor)
        assertEquals(3, pre.size)
        val post = buffer.sliceFrames(anchor + 1, Long.MAX_VALUE)
        assertEquals(1, post.size)
    }

    @Test
    fun `audio anchor reset on frame-position jump clears pcm`() {
        val buffer = RollingFrameBuffer()
        buffer.insertPcm(PcmChunk(ByteArray(4), startFrame = 0))
        buffer.updateAudioAnchor(AudioAnchor(framePosition = 100, nanoTimeNs = 1_000, sampleRate = 48_000))
        // stop()/start() reset: frame position goes backwards → old chunks cannot map.
        buffer.updateAudioAnchor(AudioAnchor(framePosition = 10, nanoTimeNs = 2_000, sampleRate = 48_000))
        val mapper = SessionClockMapper(realtimeSource = false)
        val anchor = buffer.latestAudioAnchor()
        assertNotNull(anchor)
        assertTrue(buffer.sliceAudio(0, Long.MAX_VALUE, anchor!!, mapper).isEmpty())
    }

    @Test
    fun `reset clears frames pcm and audio anchor`() {
        val buffer = RollingFrameBuffer()
        val anchor = 10_000_000_000L
        buffer.insertFrame(frame(anchor))
        buffer.insertPcm(PcmChunk(ByteArray(4), startFrame = 0))
        buffer.updateAudioAnchor(AudioAnchor(framePosition = 100, nanoTimeNs = 1_000, sampleRate = 48_000))
        buffer.reset()
        assertTrue(buffer.sliceFrames(Long.MIN_VALUE, Long.MAX_VALUE).isEmpty())
        assertNull(buffer.latestAudioAnchor())
        assertTrue(buffer.wouldAccept(anchor))
        assertEquals(0, buffer.gapCount())
    }

    @Test
    fun `invalid audio anchor is ignored`() {
        val buffer = RollingFrameBuffer()
        buffer.updateAudioAnchor(AudioAnchor(framePosition = 100, nanoTimeNs = 1_000, sampleRate = 48_000))
        buffer.updateAudioAnchor(AudioAnchor(framePosition = 0, nanoTimeNs = 0, sampleRate = 0))
        assertEquals(100L, buffer.latestAudioAnchor()?.framePosition)
    }

    // ------------------------------------------------------------- MotionCaptureEngine

    private fun engineWith(buffer: RollingFrameBuffer = RollingFrameBuffer()): MotionCaptureEngine =
        MotionCaptureEngine(buffer, SessionClockMapper(realtimeSource = false))

    @Test
    fun `shutter is single-flight`() {
        val engine = engineWith()
        val gen = engine.beginCapture(nowWallNs = 0)
        assertNotNull(gen)
        assertNull(engine.beginCapture(nowWallNs = 1))
        assertEquals(MotionCaptureEngine.State.AWAITING_JPEG, engine.state)
    }

    @Test
    fun `stale generation never delivers`() {
        val engine = engineWith()
        val gen = engine.beginCapture(0)!!
        engine.cancel()
        assertEquals(MotionCaptureEngine.State.IDLE, engine.state)
        assertFalse(engine.onJpegArrived(gen, rawAnchorNs = 1_000, nowWallNs = 10))
        assertEquals(MotionCaptureEngine.Result.Aborted, engine.poll(gen, nowWallNs = 20))
        // A fresh capture gets a new generation; the old one stays dead.
        val gen2 = engine.beginCapture(30)!!
        assertTrue(gen2 > gen)
        assertEquals(MotionCaptureEngine.Result.Aborted, engine.poll(gen, nowWallNs = 40))
    }

    @Test
    fun `jpeg arrival freezes pre-roll and poll waits for the sensor window`() {
        val buffer = RollingFrameBuffer()
        val engine = engineWith(buffer)
        val anchor = 10_000_000_000L
        buffer.insertFrame(frame(anchor - 500_000_000))
        buffer.insertFrame(frame(anchor - 200_000_000))
        buffer.insertFrame(frame(anchor - 66_000_000))

        val gen = engine.beginCapture(0)!!
        assertTrue(engine.onJpegArrived(gen, rawAnchorNs = anchor, nowWallNs = 1_000))

        // Post window not reached yet.
        assertEquals(
            MotionCaptureEngine.Result.Pending,
            engine.poll(gen, nowWallNs = 2_000),
        )

        // Frames reach anchor + 1.5 s → sensor condition met, no wall timeout needed.
        buffer.insertFrame(frame(anchor + RollingFrameBuffer.POST_ROLL_NS))
        val result = engine.poll(gen, nowWallNs = 3_000)
        assertTrue(result is MotionCaptureEngine.Result.Ready)
        val pending = (result as MotionCaptureEngine.Result.Ready).pending
        assertEquals(3, pending.preFrames.size)
        assertEquals(1, pending.postFrames.size)
        assertEquals(500_000_000L, pending.preSpanNs)
        assertEquals(RollingFrameBuffer.POST_ROLL_NS, pending.postSpanNs)
        assertEquals(AudioConfidence.NONE, pending.audioConfidence)
        assertTrue(pending.videoOnly)
        assertEquals(MotionCaptureEngine.State.IDLE, engine.state)
    }

    @Test
    fun `wall timeout finalizes with whatever exists`() {
        val buffer = RollingFrameBuffer()
        val engine = engineWith(buffer)
        val anchor = 10_000_000_000L
        buffer.insertFrame(frame(anchor - 200_000_000))
        val gen = engine.beginCapture(0)!!
        engine.onJpegArrived(gen, rawAnchorNs = anchor, nowWallNs = 1_000)

        // Analysis stalled: no frame ever reaches anchor + 1.5 s.
        assertEquals(
            MotionCaptureEngine.Result.Pending,
            engine.poll(gen, nowWallNs = 1_000 + RollingFrameBuffer.WALL_TIMEOUT_NS),
        )
        val result = engine.poll(gen, nowWallNs = 2_000 + RollingFrameBuffer.WALL_TIMEOUT_NS)
        assertTrue(result is MotionCaptureEngine.Result.Ready)
        val pending = (result as MotionCaptureEngine.Result.Ready).pending
        assertEquals(1, pending.preFrames.size)
        assertTrue(pending.postFrames.isEmpty())
        assertEquals(0L, pending.postSpanNs)
    }

    @Test
    fun `await-jpeg timeout aborts and invalidates the generation`() {
        val engine = engineWith()
        val gen = engine.beginCapture(0)!!
        val result = engine.poll(gen, nowWallNs = RollingFrameBuffer.AWAIT_JPEG_TIMEOUT_NS + 1)
        assertEquals(MotionCaptureEngine.Result.Aborted, result)
        assertEquals(MotionCaptureEngine.State.IDLE, engine.state)
        // Late JPEG must not resurrect the capture.
        assertFalse(engine.onJpegArrived(gen, rawAnchorNs = 1_000, nowWallNs = 0))
    }

    @Test
    fun `finishNow freezes the post-roll without bumping the generation`() {
        val buffer = RollingFrameBuffer()
        val engine = engineWith(buffer)
        val anchor = 10_000_000_000L
        buffer.insertFrame(frame(anchor - 200_000_000))
        val gen = engine.beginCapture(0)!!
        engine.onJpegArrived(gen, rawAnchorNs = anchor, nowWallNs = 1_000)

        val pending = engine.finishNow(gen)
        assertNotNull(pending)
        assertEquals(MotionCaptureEngine.State.IDLE, engine.state)
        assertEquals(gen, engine.generation)
        // The concurrent poll aborts without delivering; the handoff owns the single delivery.
        assertEquals(MotionCaptureEngine.Result.Aborted, engine.poll(gen, nowWallNs = 2_000))
        // A second freeze has nothing left to freeze.
        assertNull(engine.finishNow(gen))

        // AWAITING_JPEG has no anchor yet: nothing to freeze (session falls back to plain photo).
        val awaiting = engineWith()
        val gen2 = awaiting.beginCapture(0)!!
        assertNull(awaiting.finishNow(gen2))
        assertEquals(MotionCaptureEngine.State.AWAITING_JPEG, awaiting.state)
    }

    @Test
    fun `audio failure degrades to video-only without losing the capture`() {
        val buffer = RollingFrameBuffer()
        val engine = engineWith(buffer)
        val anchor = 10_000_000_000L
        buffer.insertFrame(frame(anchor - 100_000_000))
        buffer.insertFrame(frame(anchor + RollingFrameBuffer.POST_ROLL_NS))

        val gen = engine.beginCapture(0)!!
        engine.onJpegArrived(gen, rawAnchorNs = anchor, nowWallNs = 1_000)
        val result = engine.poll(gen, nowWallNs = 2_000)
        assertTrue(result is MotionCaptureEngine.Result.Ready)
        val pending = (result as MotionCaptureEngine.Result.Ready).pending
        assertEquals(AudioConfidence.NONE, pending.audioConfidence)
        assertTrue(pending.videoOnly)
        assertEquals(2, pending.preFrames.size + pending.postFrames.size)
    }

    @Test
    fun `mapped audio anchor flows into the pending capture`() {
        val buffer = RollingFrameBuffer()
        val mapper = SessionClockMapper(realtimeSource = false)
        val engine = MotionCaptureEngine(buffer, mapper)
        val anchor = 10_000_000_000L
        val sampleRate = 48_000

        buffer.insertFrame(frame(anchor - 300_000_000))
        buffer.insertFrame(frame(anchor + RollingFrameBuffer.POST_ROLL_NS))
        // Anchor at frame 4800 (0.1 s) with T=9.95 s → frame 0 maps to 9.85 s (pre-roll).
        buffer.updateAudioAnchor(AudioAnchor(framePosition = 4_800, nanoTimeNs = 9_950_000_000L, sampleRate = sampleRate))
        buffer.insertPcm(PcmChunk(ByteArray(4), startFrame = 0)) // → 9_850_000_000 ns (pre)
        buffer.insertPcm(PcmChunk(ByteArray(4), startFrame = 28_800)) // → 10_450_000_000 ns (post)

        val gen = engine.beginCapture(0)!!
        engine.onJpegArrived(gen, rawAnchorNs = anchor, nowWallNs = 1_000)
        val result = engine.poll(gen, nowWallNs = 2_000)
        assertTrue(result is MotionCaptureEngine.Result.Ready)
        val pending = (result as MotionCaptureEngine.Result.Ready).pending
        assertEquals(AudioConfidence.MAPPED, pending.audioConfidence)
        assertEquals(listOf(9_850_000_000L), pending.preAudio.map { it.startSessionNs })
        assertEquals(listOf(10_450_000_000L), pending.postAudio.map { it.startSessionNs })
    }
}
