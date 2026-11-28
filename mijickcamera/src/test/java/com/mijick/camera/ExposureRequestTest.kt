package com.mijick.camera

import com.mijick.camera.core.CameraExposure
import com.mijick.camera.core.ExposureMode
import com.mijick.camera.core.buildExposureRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers the exposure branch that Camera2 honours silently: an invalid `CaptureRequest` is dropped
 * without an exception, so the resolved request is asserted here instead of on a device.
 */
class ExposureRequestTest {

    private val exposureRange = 1_000_000L..1_000_000_000L // 1 ms .. 1 s
    private val sensitivityRange = 100..3200

    @Test
    fun `auto exposure leaves the manual sensor keys alone`() {
        val request = buildExposureRequest(
            exposure = CameraExposure(targetBias = 0.5f, mode = ExposureMode.AUTO_EXPOSE),
            exposureRangeNs = exposureRange,
            sensitivityRange = sensitivityRange,
            compensationStep = 0.5f,
            compensationRange = -4..4,
        )

        assertTrue(request.autoExposureEnabled == true)
        assertNull(request.exposureTimeNs)
        assertNull(request.sensitivity)
        assertEquals(1, request.compensationIndex)
    }

    @Test
    fun `custom duration and iso disable auto exposure and are clamped`() {
        val request = buildExposureRequest(
            exposure = CameraExposure(
                durationSeconds = 5.0,
                iso = 50f,
                mode = ExposureMode.CUSTOM,
            ),
            exposureRangeNs = exposureRange,
            sensitivityRange = sensitivityRange,
            compensationStep = 0f,
            compensationRange = null,
        )

        assertFalse(request.autoExposureEnabled!!)
        assertEquals(1_000_000_000L, request.exposureTimeNs)
        assertEquals(100, request.sensitivity)
        assertNull(request.compensationIndex)
    }

    @Test
    fun `custom mode without usable values leaves the camera's AE mode untouched`() {
        val request = buildExposureRequest(
            exposure = CameraExposure(mode = ExposureMode.CUSTOM),
            exposureRangeNs = exposureRange,
            sensitivityRange = sensitivityRange,
            compensationStep = 0.5f,
            compensationRange = -4..4,
        )

        assertNull(request.autoExposureEnabled)
        assertNull(request.exposureTimeNs)
        assertNull(request.sensitivity)
        // Bias 0 EV is still a real compensation index when the device exposes a step.
        assertEquals(0, request.compensationIndex)
    }

    @Test
    fun `compensation index is rounded to the device step and clamped`() {
        fun indexFor(bias: Float) = buildExposureRequest(
            exposure = CameraExposure(targetBias = bias),
            exposureRangeNs = null,
            sensitivityRange = null,
            compensationStep = 0.5f,
            compensationRange = -2..2,
        ).compensationIndex

        assertEquals(0, indexFor(0.1f))
        assertEquals(1, indexFor(0.6f))
        assertEquals(2, indexFor(3f))
        assertEquals(-2, indexFor(-3f))
    }

    @Test
    fun `a missing device range drops only the value it would have produced`() {
        val request = buildExposureRequest(
            exposure = CameraExposure(
                durationSeconds = 0.5,
                iso = 400f,
                mode = ExposureMode.CUSTOM,
            ),
            exposureRangeNs = null,
            sensitivityRange = sensitivityRange,
            compensationStep = 0f,
            compensationRange = null,
        )

        assertFalse(request.autoExposureEnabled!!)
        assertNull(request.exposureTimeNs)
        assertEquals(400, request.sensitivity)
    }
}
