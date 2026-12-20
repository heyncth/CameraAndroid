package com.mijick.camera.enhance

import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Pure math for the auto-enhance pipeline (no Android/OpenCV types) so it can be unit-tested
 * on the JVM. Values follow the approved V2 pipeline (AWB → global tone → guided base/detail →
 * chroma denoise → L sharpen → vibrance).
 */
internal object EnhanceMath {
    /** Shades-of-Gray order p (Minkowski norm). Higher p is less sensitive to colourful scenes. */
    const val SHADES_OF_GRAY_P = 6.0

    /**
     * Shades-of-Gray gains from the sample's per-channel mean of `(x/255)^p`.
     * Gains are damped toward 1 by [strength] (0 = off, 1 = full) and clamped to
     * [minGain]..[maxGain] so colourful scenes are not white-balanced away.
     */
    fun shadesOfGrayGains(
        powMeans: FloatArray,
        strength: Float,
        minGain: Float,
        maxGain: Float,
    ): FloatArray {
        val illum = DoubleArray(3) {
            max(powMeans[it].toDouble(), 1e-12).pow(1.0 / SHADES_OF_GRAY_P)
        }
        val target = illum.average()
        return FloatArray(3) { i ->
            val raw = target / illum[i]
            (1.0 + strength * (raw - 1.0)).coerceIn(minGain.toDouble(), maxGain.toDouble()).toFloat()
        }
    }

    fun isIdentityGains(gains: FloatArray): Boolean =
        gains.all { kotlin.math.abs(it - 1f) < 1e-4f }

    /** LAB a/b shift toward neutral 128, damped by [strength] and clamped to ±[maxShift]. */
    fun labShift(medianA: Float, medianB: Float, strength: Float, maxShift: Float): FloatArray {
        val da = ((128f - medianA) * strength).coerceIn(-maxShift, maxShift)
        val db = ((128f - medianB) * strength).coerceIn(-maxShift, maxShift)
        return floatArrayOf(da, db)
    }

    /** The LAB cast shift runs only when enough bright low-chroma pixels exist in the sample. */
    fun shouldApplyLabShift(neutralFraction: Float, minFraction: Float): Boolean =
        neutralFraction >= minFraction

    /** Histogram percentile (0..1), returning the first bin whose cumulative count passes target. */
    fun percentile(hist: IntArray, total: Int, fraction: Double): Int {
        if (total <= 0) return 0
        val target = total * fraction
        var acc = 0
        for (i in hist.indices) {
            acc += hist[i]
            if (acc > target) return i
        }
        return hist.lastIndex
    }

    /**
     * 256-entry tone LUT on L: percentile stretch, adaptive gamma so median moves toward
     * [gammaTarget], then a gentle blend toward smoothstep ([sCurveStrength], 0..1).
     * Flat images (hi - lo < 8) keep the identity LUT, so a uniform grey or red image is stable.
     */
    fun buildToneLut(
        low: Int,
        high: Int,
        median: Int,
        gammaTarget: Double,
        sCurveStrength: Double,
    ): IntArray {
        val identity = IntArray(256) { it }
        if (high - low < 8) return identity
        val span = (high - low).toDouble()
        val medianNorm = ((median - low) / span).coerceIn(0.04, 0.96)
        val gamma = (ln(gammaTarget) / ln(medianNorm)).coerceIn(0.70, 1.30)
        val strength = sCurveStrength.coerceIn(0.0, 1.0)
        return IntArray(256) { i ->
            val t = ((i - low) / span).coerceIn(0.0, 1.0)
            val g = if (t <= 0.0) 0.0 else t.pow(gamma)
            val s = g * g * (3.0 - 2.0 * g)
            val out = g * (1.0 - strength) + s * strength
            (out * 255.0).roundToInt().coerceIn(0, 255)
        }
    }
}
