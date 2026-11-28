package com.mijick.camera

import com.mijick.camera.core.CameraClamps
import com.mijick.camera.core.CameraFlashMode
import com.mijick.camera.core.CameraHDRMode
import com.mijick.camera.core.CameraLightMode
import com.mijick.camera.core.CameraOutputType
import com.mijick.camera.core.CameraPosition
import com.mijick.camera.core.DeviceOrientation
import com.mijick.camera.core.RecordingTime
import com.mijick.camera.core.ZoomPresets
import com.mijick.camera.core.canRetainRecording
import com.mijick.camera.core.next
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraLogicTest {

    @Test
    fun `zoom is clamped between min and the iOS cap of five`() {
        assertEquals(1f, CameraClamps.zoom(0.1f, 1f, 10f), 0f)
        assertEquals(3f, CameraClamps.zoom(3f, 1f, 10f), 0f)
        assertEquals(5f, CameraClamps.zoom(9f, 1f, 10f), 0f)
        assertEquals(2f, CameraClamps.zoom(9f, 2f, 2f), 0f)
    }

    @Test
    fun `zoom presets follow the lenses actually present`() {
        // One back lens: nothing below 1x exists, so only digital stops are offered.
        assertEquals(listOf(1f, 2f, 3f, 5f), ZoomPresets.build(listOf(1f), 10f))
        // Ultra-wide (0.47x of the main focal) plus the main lens.
        assertEquals(listOf(0.5f, 1f, 2f, 3f, 5f), ZoomPresets.build(listOf(0.4758f, 1f), 10f))
        // Device maximum below the 5x cap, and no invented ultra-wide preset.
        assertEquals(listOf(1f, 2f), ZoomPresets.build(listOf(1f), 2f))
        // Unknown lens list still offers 1x plus the digital stops, never a fake ultra-wide.
        assertEquals(listOf(1f, 2f, 3f, 5f), ZoomPresets.build(emptyList(), 10f))
        // A second rear lens at ~0.76x is the main lens in disguise: no 0.8x preset.
        assertEquals(listOf(1f, 2f, 3f, 5f), ZoomPresets.build(listOf(0.76f, 1f), 10f))
        assertEquals(1f, ZoomPresets.normalize(0.76f))
        assertEquals(1f, ZoomPresets.normalize(1f))
        assertEquals(0.5f, ZoomPresets.normalize(0.4758f))
        assertEquals(0.3f, ZoomPresets.normalize(0.31f))
    }

    @Test
    fun `zoom labels and nearest preset`() {
        assertEquals("1x", ZoomPresets.label(1f))
        assertEquals("0.5x", ZoomPresets.label(0.5f))
        assertEquals("2.5x", ZoomPresets.label(2.5f))
        assertEquals(3f, ZoomPresets.nearest(listOf(1f, 2f, 3f, 5f), 2.7f))
        assertNull(ZoomPresets.nearest(emptyList(), 2f))
        assertEquals(0.5f, ZoomPresets.minFactor(listOf(0.5f, 1f, 5f)))
        assertEquals(5f, ZoomPresets.maxFactor(listOf(0.5f, 1f, 5f)))
    }

    @Test
    fun `iso stays inside the supported range`() {
        assertEquals(100f, CameraClamps.iso(50f, 100f, 800f), 0f)
        assertEquals(800f, CameraClamps.iso(3200f, 100f, 800f), 0f)
        assertEquals(400f, CameraClamps.iso(400f, 100f, 800f), 0f)
    }

    @Test
    fun `exposure duration and bias are clamped`() {
        assertEquals(1.0 / 60, CameraClamps.exposureDuration(0.001, 1.0 / 60, 0.5), 0.0001)
        assertEquals(0.5, CameraClamps.exposureDuration(2.0, 1.0 / 60, 0.5), 0.0001)
        assertEquals(-2f, CameraClamps.exposureTargetBias(-9f, -2f, 2f), 0f)
        assertEquals(1.5f, CameraClamps.exposureTargetBias(1.5f, -2f, 2f), 0f)
    }

    @Test
    fun `frame rate is clamped and fps range falls back to the closest supported band`() {
        assertEquals(30, CameraClamps.frameRate(10, 30, 60))
        assertEquals(60, CameraClamps.frameRate(120, 30, 60))
        assertEquals(45, CameraClamps.frameRate(45, 30, 60))

        assertEquals(30..60, CameraClamps.fpsRange(60, listOf(15..30, 30..60)))
        assertEquals(15..30, CameraClamps.fpsRange(16, listOf(15..30, 30..60)))
        assertEquals(15..30, CameraClamps.fpsRange(5, listOf(15..30, 60..60)))
        assertNull(CameraClamps.fpsRange(30, emptyList()))

        // A fixed band the device lists beats the wider band it also lists, so a locked 30 fps
        // request does not silently become 15-30.
        assertEquals(30..30, CameraClamps.fpsRange(30, listOf(15..30, 30..30)))
        assertEquals(24..24, CameraClamps.fpsRange(24, listOf(15..30, 24..24, 30..30)))
    }

    @Test
    fun `device orientation maps sensor degrees at every boundary`() {
        assertEquals(DeviceOrientation.PORTRAIT, DeviceOrientation.fromDegrees(0))
        assertEquals(DeviceOrientation.PORTRAIT, DeviceOrientation.fromDegrees(44))
        assertEquals(DeviceOrientation.LANDSCAPE_LEFT, DeviceOrientation.fromDegrees(45))
        assertEquals(DeviceOrientation.LANDSCAPE_LEFT, DeviceOrientation.fromDegrees(134))
        assertEquals(DeviceOrientation.PORTRAIT_UPSIDE_DOWN, DeviceOrientation.fromDegrees(135))
        assertEquals(DeviceOrientation.PORTRAIT_UPSIDE_DOWN, DeviceOrientation.fromDegrees(224))
        assertEquals(DeviceOrientation.LANDSCAPE_RIGHT, DeviceOrientation.fromDegrees(225))
        assertEquals(DeviceOrientation.LANDSCAPE_RIGHT, DeviceOrientation.fromDegrees(314))
        assertEquals(DeviceOrientation.PORTRAIT, DeviceOrientation.fromDegrees(315))
        assertEquals(DeviceOrientation.PORTRAIT, DeviceOrientation.fromDegrees(359))
    }

    @Test
    fun `recording time is formatted as minutes and padded seconds`() {
        assertEquals("0:00", RecordingTime.format(0))
        assertEquals("0:05", RecordingTime.format(5))
        assertEquals("0:59", RecordingTime.format(59))
        assertEquals("1:00", RecordingTime.format(60))
        assertEquals("1:05", RecordingTime.format(65))
        assertEquals("10:00", RecordingTime.format(600))
        assertEquals("0:00", RecordingTime.format(-4))
    }

    @Test
    fun `enums cycle in declaration order`() {
        assertEquals(CameraPosition.FRONT, CameraPosition.BACK.next())
        assertEquals(CameraPosition.BACK, CameraPosition.FRONT.next())
        assertEquals(CameraFlashMode.ON, CameraFlashMode.OFF.next())
        assertEquals(CameraFlashMode.AUTO, CameraFlashMode.ON.next())
        assertEquals(CameraFlashMode.OFF, CameraFlashMode.AUTO.next())
        assertEquals(CameraLightMode.OFF, CameraLightMode.ON.next())
        assertEquals(CameraHDRMode.ON, CameraHDRMode.OFF.next())
        assertEquals(CameraHDRMode.AUTO, CameraHDRMode.ON.next())
        assertEquals(CameraHDRMode.OFF, CameraHDRMode.AUTO.next())
        assertEquals(CameraOutputType.VIDEO, CameraOutputType.PHOTO.next())
        assertEquals(CameraOutputType.DUAL, CameraOutputType.VIDEO.next())
        assertEquals(CameraOutputType.PHOTO, CameraOutputType.DUAL.next())
    }

    @Test
    fun `recording is retained only when active and bound`() {
        assertTrue(canRetainRecording(hasActiveRecording = true, useCasesReady = true))
        assertFalse(canRetainRecording(hasActiveRecording = false, useCasesReady = true))
        assertFalse(canRetainRecording(hasActiveRecording = true, useCasesReady = false))
        assertFalse(canRetainRecording(hasActiveRecording = false, useCasesReady = false))
    }
}
