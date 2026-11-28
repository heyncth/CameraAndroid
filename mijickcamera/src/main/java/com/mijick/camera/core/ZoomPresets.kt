package com.mijick.camera.core

import java.util.Locale

/**
 * Builds the zoom preset row (`0.5x / 1x / 2x / 3x / 5x`) from the lenses the device actually has.
 *
 * Presets below 1x are real lens switches: they only exist when a shorter-focal lens (ultra-wide)
 * is present. Presets from 1x up are digital ratios on the main lens, capped at the iOS cap of 5x
 * (see [CameraClamps.zoom]). Nothing is invented per device: an unknown sensor simply yields fewer
 * presets, and a phone with a single back lens yields `1x / 2x / 3x / 5x`.
 */
object ZoomPresets {

    /** Digital stops added above the main lens. */
    val DIGITAL_STOPS = listOf(2f, 3f, 5f)

    /**
     * Lens ratios at or above this count as the main lens. Huawei exposes a second rear camera at
     * ~0.76x of the main lens that shows no visible difference, so it must not become a `0.8x`
     * preset (it also reports no flash unit, which hid the top-bar controls).
     */
    const val MAIN_LENS_TOLERANCE = 0.75f

    /** Collapses a lens ratio that is effectively the main lens onto exactly `1x`. */
    fun normalize(lensFactor: Float): Float =
        if (lensFactor >= MAIN_LENS_TOLERANCE) 1f else round1(lensFactor)

    /**
     * @param lensFactors relative focal length of each physical lens of one camera position,
     *   where the default lens is `1.0` and an ultra-wide is e.g. `0.5`.
     * @param maxZoom device `maxZoomRatio`, capped at 5x like the rest of the library.
     */
    fun build(lensFactors: List<Float>, maxZoom: Float): List<Float> {
        val cap = minOf(maxZoom, CameraClamps.MAX_ZOOM)
        if (cap <= 0f) return listOf(1f)
        // 1x is always offered: it is the main lens, even when the lens list is unavailable.
        val fromLenses = (lensFactors.filter { it > 0f }.map { normalize(it) } + 1f)
            .filter { it <= cap }
            .distinct()
        val widest = fromLenses.minOrNull() ?: 1f
        val digital = DIGITAL_STOPS.filter { it > widest && it <= cap }
        return (fromLenses + digital).sorted()
    }

    /** Highest ratio a preset row offers, used as the fine-zoom slider's upper bound. */
    fun maxFactor(presets: List<Float>): Float = presets.maxOrNull() ?: 1f

    /** Lowest ratio a preset row offers, used as the fine-zoom slider's lower bound. */
    fun minFactor(presets: List<Float>): Float = presets.minOrNull() ?: 1f

    /** `1x` for whole ratios, `0.5x` for half steps. */
    fun label(factor: Float): String =
        if (factor % 1f == 0f) {
            "${factor.toInt()}x"
        } else {
            String.format(Locale.US, "%.1fx", factor)
        }

    /** Nearest preset for a continuous zoom factor, so pinch zoom keeps a sensible highlight. */
    fun nearest(presets: List<Float>, factor: Float): Float? =
        presets.minByOrNull { kotlin.math.abs(it - factor) }

    internal fun round1(value: Float): Float = kotlin.math.round(value * 10f) / 10f
}
