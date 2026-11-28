package com.mijick.camera.dual

import com.mijick.camera.dual.engine.CapturedFrame
import com.mijick.camera.dual.engine.DualCaptureOutcome
import com.mijick.camera.dual.engine.DualTier
import com.mijick.camera.dual.engine.TimestampSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Unit tests for the pure parts of `docs/dual_photo.md` §5.1, §6.3, §7.1–§7.2.
 *
 * Nothing here touches a device: the capability decision table, the concurrent pair selector, the
 * delta policy and the composition geometry are all plain values.
 */
class DualPhotoTest {

    // ---------------------------------------------------------- capability

    @Test
    fun `no front or back camera is unsupported`() {
        assertEquals(
            DualCapability.Unsupported,
            DualCapabilityDetector.decideSequential(hasFront = false, hasBack = true),
        )
        assertEquals(
            DualCapability.Unsupported,
            DualCapabilityDetector.decideSequential(hasFront = true, hasBack = false),
        )
        assertEquals(
            DualCapability.Unsupported,
            DualCapabilityDetector.decideSequential(hasFront = false, hasBack = false),
        )
    }

    @Test
    fun `front and back pair supports sequential capture`() {
        assertEquals(
            DualCapability.SequentialOnly("1", "0"),
            DualCapabilityDetector.decideSequential(
                hasFront = true,
                hasBack = true,
                frontId = "1",
                backId = "0",
            ),
        )
    }

    @Test
    fun `sequential ids may be unknown`() {
        assertEquals(
            DualCapability.SequentialOnly(null, null),
            DualCapabilityDetector.decideSequential(hasFront = true, hasBack = true),
        )
    }

    @Test
    fun `concurrent pair wins when the api is available`() {
        val pair = CameraRef("3", LensFacing.FRONT) to CameraRef("0", LensFacing.BACK)
        assertEquals(
            DualCapability.Concurrent("3", "0"),
            DualCapabilityDetector.decideCapability(
                hasFront = true,
                hasBack = true,
                frontId = "1",
                backId = "0",
                concurrentApiAvailable = true,
                concurrentPair = pair,
            ),
        )
    }

    @Test
    fun `concurrent pair is ignored below api 30`() {
        val pair = CameraRef("3", LensFacing.FRONT) to CameraRef("0", LensFacing.BACK)
        assertEquals(
            DualCapability.SequentialOnly("1", "0"),
            DualCapabilityDetector.decideCapability(
                hasFront = true,
                hasBack = true,
                frontId = "1",
                backId = "0",
                concurrentApiAvailable = false,
                concurrentPair = pair,
            ),
        )
    }

    @Test
    fun `missing camera stays unsupported even with a concurrent pair`() {
        val pair = CameraRef("3", LensFacing.FRONT) to CameraRef("0", LensFacing.BACK)
        assertEquals(
            DualCapability.Unsupported,
            DualCapabilityDetector.decideCapability(
                hasFront = false,
                hasBack = true,
                frontId = null,
                backId = "0",
                concurrentApiAvailable = true,
                concurrentPair = pair,
            ),
        )
    }

    // ------------------------------------------------- pair selection

    @Test
    fun `front and back in one combination are selected`() {
        val pair = DualCapabilityDetector.selectConcurrentPair(
            listOf(listOf(CameraRef("2", LensFacing.BACK), CameraRef("1", LensFacing.FRONT))),
        )
        assertEquals("1", pair?.first?.id)
        assertEquals("2", pair?.second?.id)
    }

    @Test
    fun `back plus back combination is rejected`() {
        assertNull(
            DualCapabilityDetector.selectConcurrentPair(
                listOf(listOf(CameraRef("0", LensFacing.BACK), CameraRef("2", LensFacing.BACK))),
            ),
        )
    }

    @Test
    fun `other facing is not a substitute`() {
        assertNull(
            DualCapabilityDetector.selectConcurrentPair(
                listOf(listOf(CameraRef("3", LensFacing.OTHER), CameraRef("1", LensFacing.FRONT))),
            ),
        )
    }

    @Test
    fun `preferred pair wins over provider order`() {
        val pair = DualCapabilityDetector.selectConcurrentPair(
            combinations = listOf(
                listOf(CameraRef("4", LensFacing.BACK), CameraRef("5", LensFacing.FRONT)),
                listOf(CameraRef("0", LensFacing.BACK), CameraRef("1", LensFacing.FRONT)),
            ),
            preferredFrontId = "1",
            preferredBackId = "0",
        )
        assertEquals("1", pair?.first?.id)
        assertEquals("0", pair?.second?.id)
    }

    @Test
    fun `preferred back wins when the front differs`() {
        val pair = DualCapabilityDetector.selectConcurrentPair(
            combinations = listOf(
                listOf(CameraRef("2", LensFacing.BACK), CameraRef("5", LensFacing.FRONT)),
                listOf(CameraRef("0", LensFacing.BACK), CameraRef("1", LensFacing.FRONT)),
            ),
            preferredFrontId = "9",
            preferredBackId = "0",
        )
        assertEquals("0", pair?.second?.id)
    }

    @Test
    fun `duplicate facings pick the first of each`() {
        val pair = DualCapabilityDetector.selectConcurrentPair(
            listOf(
                listOf(
                    CameraRef("0", LensFacing.BACK),
                    CameraRef("4", LensFacing.BACK),
                    CameraRef("1", LensFacing.FRONT),
                ),
            ),
        )
        assertEquals("1", pair?.first?.id)
        assertEquals("0", pair?.second?.id)
    }

    @Test
    fun `empty combination list has no pair`() {
        assertNull(DualCapabilityDetector.selectConcurrentPair(emptyList()))
        assertNull(DualCapabilityDetector.selectConcurrentPair(listOf(emptyList())))
    }

    // ------------------------------------------------------------ cache codec

    @Test
    fun `capability cache round trips`() {
        val values = listOf(
            DualCapability.Concurrent("1", "0"),
            DualCapability.SequentialOnly("1", "0"),
            DualCapability.SequentialOnly(null, null),
            DualCapability.Unsupported,
        )
        values.forEach { capability ->
            assertEquals(capability, DualCapabilityDetector.decode(DualCapabilityDetector.encode(capability)))
        }
    }

    @Test
    fun `unknown cache values are a miss`() {
        assertNull(DualCapabilityDetector.decode(""))
        assertNull(DualCapabilityDetector.decode("supported:1:0"))
        assertNull(DualCapabilityDetector.decode("concurrent"))
        assertNull(DualCapabilityDetector.decode("concurrent\u001F1"))
    }

    // ---------------------------------------------------------- outcome policy

    @Test
    fun `both frames is a complete capture`() {
        val outcome = outcome(back = frame(0, 1_000_000_000), front = frame(1, 1_000_000_100))
        assertFalse(outcome.isPartial)
        assertFalse(outcome.isTotalFailure)
        assertEquals(2, outcome.frames.size)
    }

    @Test
    fun `single frame is partial in either direction`() {
        assertTrue(outcome(back = frame(0, 1L), front = null).isPartial)
        assertTrue(outcome(back = null, front = frame(1, 1L)).isPartial)
        assertTrue(outcome(back = null, front = null).isTotalFailure)
    }

    @Test
    fun `realtime timestamps give a trusted delta`() {
        val outcome = outcome(
            back = frame(0, 1_000_000_000),
            front = frame(1, 1_030_000_000),
        )
        assertTrue(outcome.deltaTrusted)
        assertFalse(outcome.deltaApproximate)
        assertEquals(30L, outcome.deltaMs)
    }

    @Test
    fun `unknown timestamps fall back to a marked approximate delta`() {
        val outcome = outcome(
            back = frame(0, 1_000_000_000, TimestampSource.UNKNOWN, callbackNs = 5_000_000_000),
            front = frame(1, 2_000_000_000, TimestampSource.UNKNOWN, callbackNs = 5_400_000_000),
        )
        assertFalse(outcome.deltaTrusted)
        assertTrue(outcome.deltaApproximate)
        assertEquals(400L, outcome.deltaMs)
    }

    @Test
    fun `delta needs two frames`() {
        assertNull(outcome(back = frame(0, 1L), front = null).deltaMs)
        assertNull(outcome(back = null, front = null).deltaMs)
    }

    @Test
    fun `concurrent tier never warns about delta`() {
        val outcome = outcome(
            back = frame(0, 1_000_000_000),
            front = frame(1, 1_900_000_000),
            tier = DualTier.CONCURRENT,
        )
        assertFalse(outcome.shouldWarnDelta(thresholdMs = 300))
    }

    @Test
    fun `sequential tier warns when trusted delta exceeds the threshold`() {
        val slow = outcome(
            back = frame(0, 1_000_000_000),
            front = frame(1, 1_900_000_000),
            tier = DualTier.SEQUENTIAL,
        )
        assertTrue(slow.shouldWarnDelta(thresholdMs = 300))

        val fast = outcome(
            back = frame(0, 1_000_000_000),
            front = frame(1, 1_100_000_000),
            tier = DualTier.SEQUENTIAL,
        )
        assertFalse(fast.shouldWarnDelta(thresholdMs = 300))
    }

    @Test
    fun `untrusted delta never warns even in the sequential tier`() {
        val outcome = outcome(
            back = frame(0, 1_000_000_000, TimestampSource.UNKNOWN, callbackNs = 0),
            front = frame(1, 1_000_000_000, TimestampSource.UNKNOWN, callbackNs = 900_000_000),
            tier = DualTier.SEQUENTIAL,
        )
        assertTrue(outcome.deltaApproximate)
        assertFalse(outcome.shouldWarnDelta(thresholdMs = 300))
    }

    private fun outcome(
        back: CapturedFrame?,
        front: CapturedFrame?,
        tier: DualTier = DualTier.CONCURRENT,
    ): DualCaptureOutcome = DualCaptureOutcome(back = back, front = front, tier = tier)

    private fun frame(
        lensFacing: Int,
        timestampNs: Long,
        source: TimestampSource = TimestampSource.REALTIME,
        callbackNs: Long = timestampNs,
    ): CapturedFrame = CapturedFrame(
        file = File("cap_${lensFacing}_$timestampNs.jpg"),
        width = 1920,
        height = 1440,
        rotationDegrees = 0,
        timestampNs = timestampNs,
        timestampSource = source,
        lensFacing = lensFacing,
        callbackElapsedRealtimeNs = callbackNs,
    )

    // ------------------------------------------------------------- geometry

    @Test
    fun `pip sits inside the frame and keeps its aspect`() {
        val bounds = PanelRect(0, 0, 1080, 1440)
        val pip = DualGeometry.pipRect(bounds, aspect = 3f / 4f)
        assertTrue(pip.left >= bounds.left && pip.top >= bounds.top)
        assertTrue(pip.right <= bounds.right && pip.bottom <= bounds.bottom)
        assertEquals(3f / 4f, pip.width.toFloat() / pip.height, 0.02f)
        assertEquals((1080 * DualGeometry.PIP_WIDTH_FRACTION).toInt(), pip.width)
    }

    @Test
    fun `pip defaults to the top-left corner`() {
        val bounds = PanelRect(0, 0, 1000, 1000)
        val pip = DualGeometry.pipRect(bounds)
        val margin = (1000 * DualGeometry.PIP_MARGIN_FRACTION).toInt()
        assertEquals(bounds.left + margin, pip.left)
        assertEquals(bounds.top + margin, pip.top)
    }

    @Test
    fun `every corner stays inside the frame`() {
        val bounds = PanelRect(0, 0, 1080, 1920)
        val margin = (1080 * DualGeometry.PIP_MARGIN_FRACTION).toInt()
        PipCorner.entries.forEach { corner ->
            val pip = DualGeometry.pipRect(bounds, corner)
            assertTrue("$corner left", pip.left >= bounds.left)
            assertTrue("$corner top", pip.top >= bounds.top)
            assertTrue("$corner right", pip.right <= bounds.right)
            assertTrue("$corner bottom", pip.bottom <= bounds.bottom)
            assertEquals(
                "$corner x inset",
                if (corner.isLeft) bounds.left + margin else bounds.right - margin,
                if (corner.isLeft) pip.left else pip.right,
            )
            assertEquals(
                "$corner y inset",
                if (corner.isTop) bounds.top + margin else bounds.bottom - margin,
                if (corner.isTop) pip.top else pip.bottom,
            )
        }
    }

    @Test
    fun `snapping picks the corner nearest the drop point`() {
        val bounds = PanelRect(0, 0, 1080, 1920)
        fun pick(x: Float, y: Float) = DualGeometry.nearestCorner(bounds, x, y)
        assertEquals(PipCorner.TOP_LEFT, pick(0f, 0f))
        assertEquals(PipCorner.TOP_RIGHT, pick(1080f, 0f))
        assertEquals(PipCorner.BOTTOM_LEFT, pick(0f, 1920f))
        assertEquals(PipCorner.BOTTOM_RIGHT, pick(1080f, 1920f))
        // Just below the top-left panel still snaps back to it.
        assertEquals(PipCorner.TOP_LEFT, pick(200f, 200f))
    }

    @Test
    fun `pip is clamped for a frame too small for the inset`() {
        val pip = DualGeometry.pipRect(PanelRect(0, 0, 20, 20))
        assertEquals(0, pip.left)
        assertEquals(0, pip.top)
        assertTrue(pip.right <= 20)
        assertTrue(pip.bottom <= 20)
    }

    @Test
    fun `center crop trims the long side only`() {
        // Already 4:3, nothing to trim.
        assertEquals(PanelRect(0, 0, 1600, 1200), DualGeometry.centerCrop(1600, 1200, 4f / 3f))

        // Wider than the target: trim width, keep full height.
        val wide = DualGeometry.centerCrop(2000, 1000, 1f)
        assertEquals(1000, wide.width)
        assertEquals(1000, wide.height)
        assertEquals(500, wide.left)

        // Taller than the target: trim height, keep full width.
        val tall = DualGeometry.centerCrop(1000, 2000, 3f / 4f)
        assertEquals(1000, tall.width)
        assertEquals(1333, tall.height)
        assertEquals(333, tall.top)
    }

    @Test
    fun `center crop never returns an empty rect`() {
        assertEquals(PanelRect(0, 0, 1, 1), DualGeometry.centerCrop(0, 0, 1f))
    }
}
