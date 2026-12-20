package com.mijick.camera.enhance

import kotlin.math.roundToInt

/**
 * OpenCV stage parameters for one shot. The ISO bands are anchored to the Mate 20's
 * `maxAnalogSensitivity = 1600`: everything above is digital gain with a much higher noise floor.
 *
 * Source table: camera_profile_hma_l29.md + V1 tuning decisions (docs/auto_enhance.md).
 */
data class EnhanceParams(
    /** CLAHE clip limit on the LAB L channel. */
    val claheClip: Float,
    /** `bilateralFilter` diameter; 0 disables the denoise stage. Always odd (>= 3) when on. */
    val bilateralD: Int,
    val bilateralSigmaColor: Float,
    val bilateralSigmaSpace: Float,
    /** Unsharp mask amount (base value already multiplied by the lens sharpen factor). */
    val unsharpAmount: Float,
    /** VIVID only: fractional S-channel boost with a soft knee near saturation. 0 = off. */
    val vividSaturationBoost: Float,
    /** VIVID only: gamma exponent on the V channel. 1.0 = off. */
    val vividGamma: Float,
) {
    companion object {
        /** VIVID S boost: midpoint of the +10%..+15% range. */
        const val VIVID_SATURATION_BOOST = 0.125f
        const val VIVID_GAMMA = 0.95f

        private val CLAHE_NATURAL = floatArrayOf(1.2f, 1.4f, 1.6f, 1.4f)
        private val CLAHE_VIVID = floatArrayOf(1.8f, 2.2f, 2.5f, 2.0f)
        private val AMOUNT_NATURAL = floatArrayOf(0.25f, 0.20f, 0.15f, 0.08f)
        private val AMOUNT_VIVID = floatArrayOf(0.45f, 0.38f, 0.28f, 0.15f)

        // Bands: <=200 clean / 201-800 indoor / 801-1600 analog ceiling / 1601+ digital gain.
        // Bilateral is off in the clean band (nothing to denoise, saves full-res time).
        private val BILATERAL_D = intArrayOf(0, 5, 7, 7)
        private val BILATERAL_SIGMA_COLOR = floatArrayOf(0f, 25f, 40f, 60f)
        private val BILATERAL_SIGMA_SPACE = floatArrayOf(0f, 25f, 35f, 50f)

        fun pick(iso: Int, lens: ActiveLens, mode: EnhanceMode): EnhanceParams {
            val band = when {
                iso <= 200 -> 0
                iso <= 800 -> 1
                iso <= 1600 -> 2
                else -> 3
            }
            val vivid = mode == EnhanceMode.VIVID
            val sharpenMult = when (lens) {
                ActiveLens.UW_05X -> 0.85f
                ActiveLens.MAIN_1X -> 1f
                ActiveLens.DIGITAL_ZOOM -> 0.65f
            }
            val denoiseMult = if (lens == ActiveLens.DIGITAL_ZOOM) 1.15f else 1f
            return EnhanceParams(
                claheClip = if (vivid) CLAHE_VIVID[band] else CLAHE_NATURAL[band],
                bilateralD = oddDiameter(BILATERAL_D[band] * denoiseMult),
                bilateralSigmaColor = BILATERAL_SIGMA_COLOR[band],
                bilateralSigmaSpace = BILATERAL_SIGMA_SPACE[band],
                unsharpAmount = (if (vivid) AMOUNT_VIVID[band] else AMOUNT_NATURAL[band]) * sharpenMult,
                vividSaturationBoost = if (vivid) VIVID_SATURATION_BOOST else 0f,
                vividGamma = if (vivid) VIVID_GAMMA else 1f,
            )
        }

        /** `bilateralFilter` needs an odd diameter >= 3; 0 stays 0 (stage off). */
        private fun oddDiameter(d: Float): Int {
            if (d <= 0f) return 0
            val rounded = d.roundToInt().coerceAtLeast(3)
            return if (rounded % 2 == 0) rounded + 1 else rounded
        }
    }
}
