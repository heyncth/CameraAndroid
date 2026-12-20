package com.mijick.camera.enhance

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Device sanity check for the channel order: `Utils.bitmapToMat` yields RGBA, the pipeline runs in
 * RGB and converts back to RGBA for `Utils.matToBitmap`. A pure red pixel must stay red.
 */
@RunWith(AndroidJUnit4::class)
class AutoEnhancerColorTest {

    @Test
    fun redPixelStaysRed() {
        val source = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        source.eraseColor(Color.rgb(255, 0, 0))
        val meta = ShotMeta(iso = 400, exposureNs = null, lens = ActiveLens.MAIN_1X)

        val out = AutoEnhancer.enhance(source, meta)
        assertNotNull("enhance returned null (OpenCV failed to load?)", out)
        out!!
        assertEquals("width", SIZE, out.width)
        assertEquals("height", SIZE, out.height)
        val pixel = out.getPixel(SIZE / 2, SIZE / 2)
        val r = Color.red(pixel)
        val g = Color.green(pixel)
        val b = Color.blue(pixel)
        assertTrue("should stay red, got R=$r G=$g B=$b", r > 180 && r > b + 100)
        assertTrue("green should stay low, got G=$g", g < 60)
        assertTrue("blue should stay low, got B=$b", b < 60)
    }

    @Test
    fun neutralGreyStaysNeutral() {
        val source = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        source.eraseColor(Color.rgb(128, 128, 128))
        val meta = ShotMeta(iso = 400, exposureNs = null, lens = ActiveLens.MAIN_1X)

        val out = AutoEnhancer.enhance(source, meta)
        assertNotNull("enhance returned null (OpenCV failed to load?)", out)
        out!!
        val pixel = out.getPixel(SIZE / 2, SIZE / 2)
        val r = Color.red(pixel)
        val g = Color.green(pixel)
        val b = Color.blue(pixel)
        val spread = maxOf(r, g, b) - minOf(r, g, b)
        assertTrue("grey should stay neutral, got R=$r G=$g B=$b", spread <= 4)
        assertTrue("grey should stay mid-tone, got R=$r G=$g B=$b", r in 60..220)
    }

    private companion object {
        const val SIZE = 64
    }
}
