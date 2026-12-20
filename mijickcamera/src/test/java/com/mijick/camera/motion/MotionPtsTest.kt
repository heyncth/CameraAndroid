package com.mijick.camera.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** P1 clock conversion + drift probe, P5 PTS rules (`docs/motion_snapshot.md`). */
class MotionPtsTest {

    // ------------------------------------------------------- SessionClockMapper

    @Test
    fun `realtime camera is shifted by the bind-time offset in both directions`() {
        val mapper = SessionClockMapper(realtimeSource = true)
        // elapsedRealtime was 100 ns ahead of nanoTime when bound.
        mapper.bind(measuredOffsetNs = 100)
        assertEquals(1_000L, mapper.cameraToSession(1_100L))
        // Session clock is the nanoTime domain: audio passes through unchanged.
        assertEquals(2_000L, mapper.nanoToSession(2_000L))
        // A realtime camera ts and its nano equivalent agree on the session clock.
        assertEquals(mapper.cameraToSession(5_100), mapper.nanoToSession(5_000))
    }

    @Test
    fun `unknown camera passes raw and ignores the offset`() {
        val mapper = SessionClockMapper(realtimeSource = false)
        mapper.bind(measuredOffsetNs = 100)
        assertEquals(1_100L, mapper.cameraToSession(1_100L))
        assertEquals(2_000L, mapper.nanoToSession(2_000L))
    }

    @Test
    fun `rebind replaces the offset instead of accumulating it`() {
        val mapper = SessionClockMapper(realtimeSource = true)
        mapper.bind(measuredOffsetNs = 100)
        mapper.bind(measuredOffsetNs = 250)
        assertEquals(1_250L, mapper.cameraToSession(1_500L))
    }

    // ----------------------------------------------------------- ClockDriftProbe

    @Test
    fun `small accumulated divergence stays stable`() {
        val probe = ClockDriftProbe(maxAccumulatedNs = 50_000_000)
        repeat(10) { assertFalse(probe.add(cameraDeltaNs = 100_000_000, nanoDeltaNs = 100_000_000)) }
        assertFalse(probe.isUnstable)
    }

    @Test
    fun `divergence past the budget trips once and stays tripped`() {
        val probe = ClockDriftProbe(maxAccumulatedNs = 50_000_000)
        assertFalse(probe.add(cameraDeltaNs = 100_000_000, nanoDeltaNs = 90_000_000)) // 10 ms
        assertTrue(probe.add(cameraDeltaNs = 100_000_000, nanoDeltaNs = 40_000_000)) // 60 ms → 70 ms total
        assertTrue(probe.add(cameraDeltaNs = 100_000_000, nanoDeltaNs = 100_000_000)) // still tripped
        assertTrue(probe.isUnstable)
    }

    // ------------------------------------------------------------------ MotionPts

    @Test
    fun `first frame takes the raw timestamp`() {
        val result = MotionPts.next(lastPtsUs = null, rawPtsUs = 12_345)
        assertEquals(MotionPts.Result.Accept(12_345, clamped = false), result)
    }

    @Test
    fun `monotonic timestamps pass through`() {
        val result = MotionPts.next(lastPtsUs = 1_000, rawPtsUs = 67_000)
        assertEquals(MotionPts.Result.Accept(67_000, clamped = false), result)
    }

    @Test
    fun `tiny duplicate clamps by one microsecond`() {
        val result = MotionPts.next(lastPtsUs = 67_000, rawPtsUs = 67_000)
        assertEquals(MotionPts.Result.Accept(67_001, clamped = true), result)
    }

    @Test
    fun `regression under the abort threshold clamps`() {
        // 9 ms behind — suspicious but clampable.
        val result = MotionPts.next(lastPtsUs = 100_000, rawPtsUs = 91_000)
        assertEquals(MotionPts.Result.Accept(100_001, clamped = true), result)
        // Exactly the threshold still clamps; only beyond it aborts.
        val boundary = MotionPts.next(lastPtsUs = 100_000, rawPtsUs = 90_000)
        assertEquals(MotionPts.Result.Accept(100_001, clamped = true), boundary)
    }

    @Test
    fun `large regression aborts instead of papering over`() {
        val result = MotionPts.next(lastPtsUs = 100_000, rawPtsUs = 89_999)
        assertEquals(MotionPts.Result.Abort, result)
    }

    @Test
    fun `negative first timestamp is normalized to zero`() {
        val result = MotionPts.next(lastPtsUs = null, rawPtsUs = -500)
        assertEquals(MotionPts.Result.Accept(0, clamped = true), result)
    }

    @Test
    fun `clamped sequence stays strictly monotonic`() {
        var last: Long? = null
        val inputs = listOf(0L, 0L, -5L, 0L, 10L, 10L, 5_000L)
        val outputs = mutableListOf<Long>()
        for (raw in inputs) {
            val result = MotionPts.next(last, raw)
            assertTrue(result is MotionPts.Result.Accept)
            val pts = (result as MotionPts.Result.Accept).ptsUs
            last?.let { assertTrue(pts > it) }
            last = pts
            outputs += pts
        }
        assertEquals(listOf(0L, 1L, 2L, 3L, 10L, 11L, 5_000L), outputs)
    }
}
