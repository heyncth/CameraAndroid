package com.mijick.camera.enhance

/**
 * V2 auto-enhance parameters (approved pipeline): AWB → global tone → guided base/detail →
 * chroma denoise → L sharpen.
 *
 * ISO bands are anchored to the Mate 20's `maxAnalogSensitivity = 1600`:
 * <=200 clean / 201-800 indoor / 801-1600 analog ceiling / 1601+ digital gain.
 */
data class EnhanceParams(
    /** Shades-of-Gray gain strength toward neutral (0..1); gains are clamped to 0.8..1.25. */
    val awbStrength: Float,
    /** LAB a/b median shift toward neutral (0..1); applies only with enough neutral pixels. */
    val labShiftStrength: Float,
    /** Maximum absolute LAB a/b shift, in 8-bit LAB units. */
    val labShiftMax: Float,
    /** Minimum fraction of bright low-chroma sample pixels needed for the LAB cast shift. */
    val neutralMinFraction: Float,
    /** Adaptive gamma moves the L median toward this normalized value. */
    val toneGammaTarget: Float,
    /** Blend toward the smoothstep S-curve in the tone LUT (0..1). */
    val sCurveStrength: Float,
    /** Guided-filter (boxFilter implementation) radius for the edge-aware base layer. */
    val detailRadius: Int,
    /** Guided-filter epsilon for the base layer (8-bit L units squared). */
    val detailEps: Float,
    /** Detail gain added on top of the base: L' = base + (1 + gain) * (L - base). */
    val detailGain: Float,
    /** Guided-filter radius for chroma denoise; 0 disables the stage. */
    val chromaDenoiseRadius: Int,
    /** Guided-filter epsilon for chroma denoise (8-bit a/b units squared); 0 disables. */
    val chromaDenoiseEps: Float,
    /** L-channel Gaussian sigma for the unsharp mask. */
    val sharpSigma: Float,
    /** Unsharp amount on L (already multiplied by lens/front multipliers). */
    val unsharpAmount: Float,
) {
    companion object {
        const val AWB_MIN_GAIN = 0.80f
        const val AWB_MAX_GAIN = 1.25f
        const val AWB_STRENGTH_REAR = 0.55f
        const val AWB_STRENGTH_FRONT = 0.60f
        const val LAB_SHIFT_STRENGTH_REAR = 0.80f
        const val LAB_SHIFT_STRENGTH_FRONT = 0.85f
        const val LAB_SHIFT_MAX = 8f
        const val NEUTRAL_MIN_FRACTION = 0.05f
        const val CHROMA_EPS_NEUTRAL = 30f

        private val UNSHARP_NATURAL = floatArrayOf(0.18f, 0.14f, 0.11f, 0.08f)
        private val CHROMA_EPS = floatArrayOf(0f, 20f, 30f, 40f)

        fun pick(
            iso: Int,
            lens: ActiveLens,
            isFront: Boolean = false,
        ): EnhanceParams {
            val band = when {
                iso <= 200 -> 0
                iso <= 800 -> 1
                iso <= 1600 -> 2
                else -> 3
            }
            val lensSharpen = when (lens) {
                ActiveLens.UW_05X -> 0.85f
                ActiveLens.MAIN_1X -> 1f
                ActiveLens.DIGITAL_ZOOM -> 0.65f
            }
            val frontSharpen = if (isFront) 0.85f else 1f
            val inspectSharpen = lensSharpen * frontSharpen

            val denoiseMult = when {
                isFront -> 0.85f
                lens == ActiveLens.DIGITAL_ZOOM -> 1.15f
                else -> 1f
            }
            val chromaRadius = if (band == 0) {
                0
            } else {
                val base = 6
                (base * denoiseMult).toInt().coerceAtLeast(3)
            }
            val chromaEps = if (band == 0) 0f else CHROMA_EPS[band] * denoiseMult

            val detailBase = 0.20f
            val detailMult = if (isFront) 0.85f else 1f

            return EnhanceParams(
                awbStrength = if (isFront) AWB_STRENGTH_FRONT else AWB_STRENGTH_REAR,
                labShiftStrength = if (isFront) LAB_SHIFT_STRENGTH_FRONT else LAB_SHIFT_STRENGTH_REAR,
                labShiftMax = LAB_SHIFT_MAX,
                neutralMinFraction = NEUTRAL_MIN_FRACTION,
                toneGammaTarget = 0.42f,
                sCurveStrength = 0.25f,
                detailRadius = 16,
                detailEps = 400f,
                detailGain = detailBase * detailMult,
                chromaDenoiseRadius = chromaRadius,
                chromaDenoiseEps = chromaEps.coerceAtLeast(if (band == 0) 0f else 10f),
                sharpSigma = 0.9f,
                unsharpAmount = UNSHARP_NATURAL[band] * inspectSharpen,
            )
        }
    }
}
