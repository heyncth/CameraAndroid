package com.mijick.camera.enhance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EnhanceParamsTest {

    // ---------------------------------------------------------------- ISO bands

    @Test
    fun `band edges split at 200_800_1600`() {
        // <=200 clean: bilateral off.
        assertEquals(0, EnhanceParams.pick(200, ActiveLens.MAIN_1X, EnhanceMode.NATURAL).bilateralD)
        assertEquals(5, EnhanceParams.pick(201, ActiveLens.MAIN_1X, EnhanceMode.NATURAL).bilateralD)
        // 201-800 indoor.
        assertEquals(5, EnhanceParams.pick(800, ActiveLens.MAIN_1X, EnhanceMode.NATURAL).bilateralD)
        assertEquals(7, EnhanceParams.pick(801, ActiveLens.MAIN_1X, EnhanceMode.NATURAL).bilateralD)
        // 801-1600 analog ceiling.
        assertEquals(7, EnhanceParams.pick(1600, ActiveLens.MAIN_1X, EnhanceMode.NATURAL).bilateralD)
        // 1601+ digital gain.
        assertEquals(7, EnhanceParams.pick(1601, ActiveLens.MAIN_1X, EnhanceMode.NATURAL).bilateralD)
        assertEquals(7, EnhanceParams.pick(3500, ActiveLens.MAIN_1X, EnhanceMode.NATURAL).bilateralD)
    }

    @Test
    fun `digital gain band softens sharpening and keeps denoise`() {
        val digital = EnhanceParams.pick(2000, ActiveLens.DIGITAL_ZOOM, EnhanceMode.NATURAL)
        val main = EnhanceParams.pick(2000, ActiveLens.MAIN_1X, EnhanceMode.NATURAL)
        assertEquals(0.08f * 0.65f, digital.unsharpAmount, 1e-6f)
        assertEquals(0.08f, main.unsharpAmount, 1e-6f)
        // denoise x1.15: 7 -> 8.05 -> rounds to 8 -> forced odd -> 9.
        assertEquals(9, digital.bilateralD)
        assertEquals(7, main.bilateralD)
    }

    // ------------------------------------------------------ natural vs vivid

    @Test
    fun `vivid raises clahe and unsharp and enables color stage`() {
        val natural = EnhanceParams.pick(400, ActiveLens.MAIN_1X, EnhanceMode.NATURAL)
        val vivid = EnhanceParams.pick(400, ActiveLens.MAIN_1X, EnhanceMode.VIVID)
        assertEquals(1.4f, natural.claheClip, 1e-6f)
        assertEquals(2.2f, vivid.claheClip, 1e-6f)
        assertEquals(0.20f, natural.unsharpAmount, 1e-6f)
        assertEquals(0.38f, vivid.unsharpAmount, 1e-6f)
        assertEquals(0f, natural.vividSaturationBoost, 1e-6f)
        assertEquals(1f, natural.vividGamma, 1e-6f)
        assertEquals(0.125f, vivid.vividSaturationBoost, 1e-6f)
        assertEquals(0.95f, vivid.vividGamma, 1e-6f)
    }

    // -------------------------------------------------------- lens multipliers

    @Test
    fun `ultra-wide keeps denoise and softens sharpening`() {
        val uw = EnhanceParams.pick(400, ActiveLens.UW_05X, EnhanceMode.VIVID)
        assertEquals(0.38f * 0.85f, uw.unsharpAmount, 1e-6f)
        assertEquals(5, uw.bilateralD)
    }

    @Test
    fun `main lens is the reference multiplier`() {
        val main = EnhanceParams.pick(400, ActiveLens.MAIN_1X, EnhanceMode.VIVID)
        assertEquals(0.38f, main.unsharpAmount, 1e-6f)
        assertEquals(5, main.bilateralD)
    }

    @Test
    fun `bilateral diameter is always odd when on`() {
        for (iso in listOf(100, 400, 1200, 2400)) {
            for (lens in ActiveLens.entries) {
                val d = EnhanceParams.pick(iso, lens, EnhanceMode.NATURAL).bilateralD
                if (d != 0) {
                    assertTrue("d=$d at iso=$iso", d >= 3 && d % 2 == 1)
                }
            }
        }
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
        // 400 sits in the 201-800 band: bilateral on, moderate sharpening.
        val params = EnhanceParams.pick(meta.iso, meta.lens, EnhanceMode.NATURAL)
        assertEquals(5, params.bilateralD)
        assertEquals(0.20f, params.unsharpAmount, 1e-6f)
    }
}
