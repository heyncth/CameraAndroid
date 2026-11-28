package com.mijick.camera.core

import android.net.Uri
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class GalleryMediaKind { IMAGE, VIDEO }

/** One photo or video shown in the gallery. `id` is stable (file path or MediaStore id). */
data class GalleryMedia(
    val id: String,
    val uri: Uri,
    val takenAtMillis: Long,
    val kind: GalleryMediaKind,
    val durationMillis: Long? = null,
    val width: Int = 0,
    val height: Int = 0,
    val displayName: String = "",
)

data class GalleryGroup(val key: String, val label: String, val items: List<GalleryMedia>)

data class GalleryState(
    val isConfigured: Boolean = false,
    val isVisible: Boolean = false,
    val isLoading: Boolean = false,
    val items: List<GalleryMedia> = emptyList(),
    val groups: List<GalleryGroup> = emptyList(),
    val selection: Set<String> = emptySet(),
    val cover: GalleryMedia? = null,
    val error: GalleryError? = null,
    val columns: Int = DEFAULT_COLUMNS,
) {
    companion object {
        const val DEFAULT_COLUMNS = 3
    }
}

sealed interface GalleryError {
    data object PermissionDenied : GalleryError
    data object LoadFailed : GalleryError
    data class DeleteFailed(val failed: List<String>) : GalleryError
}

sealed interface GalleryLoadResult {
    data class Success(val items: List<GalleryMedia>) : GalleryLoadResult
    data class Failure(val error: GalleryError) : GalleryLoadResult
}

sealed interface GalleryDeleteResult {
    data object Success : GalleryDeleteResult
    data class Partial(val failed: List<String>) : GalleryDeleteResult
    data object Unsupported : GalleryDeleteResult
}

/** Discrete density snapping with hysteresis (`docs/gallery.md` §3.5). */
object GalleryColumns {
    fun columnsFor(scale: Float, current: Int): Int = when {
        scale >= 1.35f -> 5
        scale <= 0.70f -> 1
        current == 5 && scale >= 0.90f -> 5
        current == 1 && scale <= 0.95f -> 1
        else -> GalleryState.DEFAULT_COLUMNS
    }

    fun snap(columns: Int): Int = when {
        columns <= 1 -> 1
        columns >= 5 -> 5
        else -> GalleryState.DEFAULT_COLUMNS
    }
}

/** Month grouping, newest first. API 24-safe (`SimpleDateFormat`, no desugaring). */
object GalleryGrouping {

    fun monthKey(takenAtMillis: Long, locale: Locale = Locale.getDefault()): String =
        SimpleDateFormat("yyyy-MM", locale).format(Date(takenAtMillis))

    fun monthLabel(takenAtMillis: Long, locale: Locale = Locale.getDefault()): String =
        SimpleDateFormat("LLLL yyyy", locale).format(Date(takenAtMillis))

    fun group(
        items: List<GalleryMedia>,
        locale: Locale = Locale.getDefault(),
    ): List<GalleryGroup> {
        val newestById = LinkedHashMap<String, GalleryMedia>()
        items.sortedByDescending { it.takenAtMillis }.forEach { media ->
            val existing = newestById[media.id]
            if (existing == null || media.takenAtMillis > existing.takenAtMillis) {
                newestById[media.id] = media
            }
        }
        val keyFormat = SimpleDateFormat("yyyy-MM", locale)
        val labelFormat = SimpleDateFormat("LLLL yyyy", locale)
        val buckets = LinkedHashMap<String, MutableList<GalleryMedia>>()
        newestById.values.forEach { media ->
            val key = keyFormat.format(Date(media.takenAtMillis))
            buckets.getOrPut(key) { mutableListOf() }.add(media)
        }
        return buckets.map { (key, bucket) ->
            GalleryGroup(
                key = key,
                label = labelFormat.format(Date(bucket.first().takenAtMillis)),
                items = bucket,
            )
        }
    }
}

/** Downsample maths shared by the thumbnail loader and its unit test. */
object GallerySampling {
    fun sampleSize(outWidth: Int, outHeight: Int, targetPx: Int): Int {
        if (outWidth <= 0 || outHeight <= 0 || targetPx <= 0) return 1
        var sample = 1
        while (outWidth / (sample * 2) >= targetPx || outHeight / (sample * 2) >= targetPx) {
            sample *= 2
        }
        return sample
    }
}
