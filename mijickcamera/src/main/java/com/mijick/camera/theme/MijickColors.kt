package com.mijick.camera.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * Colors extracted from `Sources/Internal/Assets/Colors.xcassets` (sRGB, 0xRRGGBB, alpha 0..1).
 */
object MijickColors {
    val BackgroundPrimary = Color(0xFF050505)
    val BackgroundPrimary50 = Color(0x80050505)
    /** 65 % — scrims that sit over the live viewfinder (zoom capsule) and must stay legible. */
    val BackgroundPrimary65 = Color(0xA6050505)
    val BackgroundPrimary80 = Color(0xCC050505)
    val BackgroundSecondary = Color(0xFF202020)
    val BackgroundInverted = Color(0xFFF1EFEF)
    val BackgroundRed = Color(0xFFBC363A)
    val BackgroundYellow = Color(0xFFF3CA40)

    val TextPrimary = Color(0xFFF1EFEF)
    val TextSecondary = Color(0xFFC6C6C8)
    val TextTertiary = Color(0xFFA8A8AB)
    val TextBrand = Color(0xFF8A90DF)

    /** White at 20% alpha, used by the rule-of-thirds grid (`CameraView+Grid.swift`). */
    val GridLine = Color(0x33FFFFFF)
}

/**
 * Brand slots that have no Material 3 equivalent, exposed through a composition local so screens
 * never reference the palette object directly.
 */
@Immutable
data class MijickExtendedColors(
    val backgroundPrimary: Color = MijickColors.BackgroundPrimary,
    val backgroundPrimary50: Color = MijickColors.BackgroundPrimary50,
    val backgroundPrimary65: Color = MijickColors.BackgroundPrimary65,
    val backgroundPrimary80: Color = MijickColors.BackgroundPrimary80,
    val backgroundSecondary: Color = MijickColors.BackgroundSecondary,
    val backgroundInverted: Color = MijickColors.BackgroundInverted,
    val backgroundRed: Color = MijickColors.BackgroundRed,
    val backgroundYellow: Color = MijickColors.BackgroundYellow,
    val textTertiary: Color = MijickColors.TextTertiary,
    val gridLine: Color = MijickColors.GridLine,
)
