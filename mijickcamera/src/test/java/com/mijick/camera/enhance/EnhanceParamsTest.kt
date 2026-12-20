package com.mijick.camera.enhance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EnhanceParamsTest {

    // ---------------------------------------------------------------- ISO bands

    @Test
    fun `band edges split at 200_800_1600`() {
        // <=200 clean: chroma denoise off.
        assertEquals(0, EnhanceParams.pick(200, ActiveLens.MAIN_1X).chromaDenoiseRadius)
        assertEquals(0f, EnhanceParams.pick(200, ActiveLens.MAIN_1X).chromaDenoiseEps)
        // 201-800 indoor: eps 20.
        assertEquals(6, EnhanceParams.pick(201, ActiveLens.MAIN_1X).chromaDenoiseRadius)
        assertEquals(20f, EnhanceParams.pick(800, ActiveLens.MAIN_1X).chromaDenoiseEps)
        // 801-1600 analog ceiling: eps 30.
        assertEquals(30f, EnhanceParams.pick(801, ActiveLens.MAIN_1X).chromaDenoiseEps)
        assertEquals(30f, EnhanceParams.pick(1600, ActiveLens.MAIN_1X).chromaDenoiseEps)
        // 1601+ digital gain: eps 40.
        assertEquals(40f, EnhanceParams.pick(1601, ActiveLens.MAIN_1X).chromaDenoiseEps)
        assertEquals(40f, EnhanceParams.pick(3500, ActiveLens.MAIN_1X).chromaDenoiseEps)
    }

    @Test
    fun `digital gain band softens sharpening and keeps denoise`() {
        val digital = EnhanceParams.pick(2000, ActiveLens.DIGITAL_ZOOM)
        val main = EnhanceParams.pick(2000, ActiveLens.MAIN_1X)
        assertEquals(0.08f * 0.65f, digital.unsharpAmount, 1e-6f)
        assertEquals(0.08f, main.unsharpAmount, 1e-6f)
        // denoise x1.15 on eps: 40 * 1.15 = 46.
        assertEquals(46f, digital.chromaDenoiseEps, 1e-3f)
        assertEquals(40f, main.chromaDenoiseEps, 1e-3f)
    }

    @Test
    fun `default profile is the natural baseline`() {
        val params = EnhanceParams.pick(400, ActiveLens.MAIN_1X)
        assertEquals(0.25f, params.sCurveStrength, 1e-6f)
        assertEquals(0.20f, params.detailGain, 1e-6f)
        assertEquals(0.14f, params.unsharpAmount, 1e-6f)
        assertEquals(0.42f, params.toneGammaTarget, 1e-6f)
        assertEquals(6, params.chromaDenoiseRadius)
        assertEquals(20f, params.chromaDenoiseEps, 1e-6f)
    }

    // -------------------------------------------------------- lens multipliers

    @Test
    fun `ultra-wide keeps denoise and softens sharpening`() {
        val uw = EnhanceParams.pick(400, ActiveLens.UW_05X)
        assertEquals(0.14f * 0.85f, uw.unsharpAmount, 1e-6f)
        assertEquals(6, uw.chromaDenoiseRadius)
    }

    @Test
    fun `main lens is the reference multiplier`() {
        val main = EnhanceParams.pick(400, ActiveLens.MAIN_1X)
        assertEquals(0.14f, main.unsharpAmount, 1e-6f)
        assertEquals(6, main.chromaDenoiseRadius)
    }

    @Test
    fun `front selfie lightens sharpen and denoise and strengthens cast shift`() {
        val rear = EnhanceParams.pick(400, ActiveLens.MAIN_1X, isFront = false)
        val front = EnhanceParams.pick(400, ActiveLens.MAIN_1X, isFront = true)
        assertEquals(0.14f * 0.85f, front.unsharpAmount, 1e-6f)
        assertEquals(0.20f * 0.85f, front.detailGain, 1e-6f)
        assertEquals(5, front.chromaDenoiseRadius)
        assertEquals(20f * 0.85f, front.chromaDenoiseEps, 1e-3f)
        assertEquals(EnhanceParams.AWB_STRENGTH_FRONT, front.awbStrength, 1e-6f)
        assertTrue(front.awbStrength > rear.awbStrength)
        assertEquals(EnhanceParams.LAB_SHIFT_STRENGTH_FRONT, front.labShiftStrength, 1e-6f)
        assertTrue(front.labShiftStrength > rear.labShiftStrength)
    }

    // ------------------------------------------------------------ lens class

    @Test
    fun `classifyLens follows the zoom preset thresholds`() {
        assertEquals(ActiveLens.UW_05X, ShotMeta.classifyLens(0.5f))
        assertEquals(ActiveLens.UW_05X, ShotMeta.classifyLens(0.74f))
        assertEquals(ActiveLens.MAIN_1X, ShotMeta.classifyLens(0.76f))
        assertEquals(ActiveLens.MAIN_1X, ShotMeta.classifyLens(1f))
        assertEquals(ActiveLens.MAIN_1X, ShotMeta.classifyLens(1.99f))
        assertEquals(ActiveLens.DIGITAL_ZOOM, ShotMeta.classifyLens(2f))
        assertEquals(ActiveLens.DIGITAL_ZOOM, ShotMeta.classifyLens(5f))
    }

    @Test
    fun `missing metadata falls back to the mid iso band`() {
        val meta = ShotMeta.missing(1.5f)
        assertEquals(ShotMeta.FALLBACK_ISO, meta.iso)
        assertEquals(ActiveLens.MAIN_1X, meta.lens)
        assertFalse(meta.isFront)
        val params = EnhanceParams.pick(meta.iso, meta.lens)
        assertEquals(6, params.chromaDenoiseRadius)
        assertEquals(0.14f, params.unsharpAmount, 1e-6f)
    }

    // -------------------------------------------------------------- pure math

    @Test
    fun `neutral scene gets identity awb gains`() {
        val meanPow = Math.pow(0.5, EnhanceMath.SHADES_OF_GRAY_P).toFloat()
        val gains = EnhanceMath.shadesOfGrayGains(
            floatArrayOf(meanPow, meanPow, meanPow),
            0.55f,
            0.80f,
            1.25f,
        )
        assertTrue(EnhanceMath.isIdentityGains(gains))
    }

    @Test
    fun `cast gains are damped and clamped for colourful scenes`() {
        // Strong red cast: red is near saturation while green/blue are almost black.
        val gains = EnhanceMath.shadesOfGrayGains(
            floatArrayOf(0.99f, 0.0001f, 0.0001f),
            0.55f,
            0.80f,
            1.25f,
        )
        assertEquals(0.80f, gains[0], 1e-6f)
        assertEquals(1.25f, gains[1], 1e-6f)
        assertEquals(1.25f, gains[2], 1e-6f)
        // Damping: a mild cast must stay closer to 1 than an undamped correction.
        val mild = EnhanceMath.shadesOfGrayGains(
            floatArrayOf(0.02f, 0.015f, 0.015f),
            0.55f,
            0.80f,
            1.25f,
        )
        assertTrue("green gain ${mild[1]}", mild[1] > 1f && mild[1] < 1.25f)
    }

    @Test
    fun `lab shift is damped clamped and gated by neutral fraction`() {
        val shift = EnhanceMath.labShift(120f, 140f, 0.8f, 8f)
        assertEquals(6.4f, shift[0], 1e-4f)
        assertEquals(-8f, shift[1], 1e-4f) // (128-140)*0.8 = -9.6 clamped to -8
        assertTrue(EnhanceMath.shouldApplyLabShift(0.05f, 0.05f))
        assertFalse(EnhanceMath.shouldApplyLabShift(0.049f, 0.05f))
        assertFalse(EnhanceMath.shouldApplyLabShift(0f, 0.05f))
    }

    @Test
    fun `tone lut is identity for flat image and stretches a real range`() {
        val flat = EnhanceMath.buildToneLut(128, 128, 128, 0.42, 0.25)
        assertTrue(flat.indices.all { flat[it] == it })

        val medium = EnhanceMath.buildToneLut(20, 220, 100, 0.42, 0.25)
        assertEquals(0, medium[0])
        assertEquals(255, medium[255])
        assertEquals(0, medium[20])
        assertEquals(255, medium[220])
        for (i in 1..255) {
            assertTrue("LUT must be monotonic at $i", medium[i] >= medium[i - 1])
        }
    }
}
