package com.mijick.camera.theme

import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Geometry, type and timing shared by the camera chrome and the gallery.
 *
 * The palette stays in [MijickColors]; this file only holds values that must read the same on every
 * screen (chrome gutters, touch-target sizes, type scale). Screens reference the tokens instead of
 * repeating the number, so a spacing change stays one edit.
 */
internal object MijickSpace {
    /** The only vertical/horizontal rhythm steps used by the chrome. */
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 24.dp

    /** Top-bar gutter: settings and flash sit this far from the screen edge. */
    val chromeEdgeTop = 16.dp

    /** Bottom-bar gutter: gallery and camera-switch sit this far from the screen edge. */
    val chromeEdgeBottom = 28.dp

    /**
     * Fixed content height of the top bar. The bar must not resize when a recording starts or
     * stops, otherwise the viewfinder jumps by the height difference between the rows.
     */
    val topBarContent = 48.dp
}

internal object MijickRadius {
    val badge = 4.dp
    val media = 10.dp
    val card = 16.dp
    val sheet = 20.dp
}

internal object MijickIcon {
    /** Visual circle in the top bar; the touch target around it is [topHit]. */
    val top = 32.dp
    val topGlyph = 16.dp
    val topHit = 48.dp
    val bottom = 52.dp
    val bottomGlyph = 26.dp

    /** Touch target for text rows (mode selector, zoom presets); their visuals stay smaller. */
    val rowHit = 44.dp
}

internal object MijickType {
    val caption = 11.sp
    val meta = 12.sp
    val control = 14.sp
    val body = 15.sp
    val section = 17.sp
    val title = 20.sp
}

internal object MijickMotion {
    /** Press feedback scale on every circular control. */
    val pressScale = 0.96f

    /** Duration of a colour / label change (mode tint, active states). */
    val stateTweenMs = 180
}
