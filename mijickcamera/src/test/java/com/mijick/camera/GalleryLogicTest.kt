package com.mijick.camera

import com.mijick.camera.core.GalleryColumns
import com.mijick.camera.core.GalleryGrouping
import com.mijick.camera.core.GallerySampling
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

class GalleryLogicTest {

    private lateinit var previousTimeZone: TimeZone

    @Before
    fun useUtc() {
        previousTimeZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }

    @After
    fun restoreTimeZone() {
        TimeZone.setDefault(previousTimeZone)
    }

    @Test
    fun `density snaps between one three and five columns with hysteresis`() {
        assertEquals(3, GalleryColumns.columnsFor(1f, 3))
        assertEquals(5, GalleryColumns.columnsFor(1.35f, 3))
        assertEquals(1, GalleryColumns.columnsFor(0.70f, 3))

        assertEquals(5, GalleryColumns.columnsFor(0.95f, 5))
        assertEquals(3, GalleryColumns.columnsFor(0.85f, 5))
        assertEquals(1, GalleryColumns.columnsFor(0.95f, 1))
        assertEquals(3, GalleryColumns.columnsFor(1f, 1))

        assertEquals(5, GalleryColumns.columnsFor(1.40f, 5))
        assertEquals(1, GalleryColumns.columnsFor(0.50f, 1))
    }

    @Test
    fun `column snap rejects unsupported densities`() {
        assertEquals(1, GalleryColumns.snap(0))
        assertEquals(1, GalleryColumns.snap(1))
        assertEquals(3, GalleryColumns.snap(2))
        assertEquals(3, GalleryColumns.snap(4))
        assertEquals(5, GalleryColumns.snap(5))
        assertEquals(5, GalleryColumns.snap(9))
    }

    @Test
    fun `month key and label are formatted for api 24`() {
        val calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            set(2026, Calendar.NOVEMBER, 26, 14, 5, 0)
            set(Calendar.MILLISECOND, 0)
        }
        assertEquals("2026-11", GalleryGrouping.monthKey(calendar.timeInMillis, Locale.US))
        assertEquals("November 2026", GalleryGrouping.monthLabel(calendar.timeInMillis, Locale.US))

        val january = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            set(2026, Calendar.JANUARY, 1, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        assertEquals("January 2026", GalleryGrouping.monthLabel(january.timeInMillis, Locale.US))
    }

    @Test
    fun `thumbnail sampling downsamples to about twice the target`() {
        assertEquals(4, GallerySampling.sampleSize(4000, 3000, 512))
        assertEquals(2, GallerySampling.sampleSize(2000, 1000, 512))
        assertEquals(1, GallerySampling.sampleSize(1000, 1000, 512))
        assertEquals(1, GallerySampling.sampleSize(0, 1000, 512))
        assertEquals(1, GallerySampling.sampleSize(1000, 1000, 0))
    }
}
