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
    /** Sidecar MP4 of a Motion Snapshot pair (docs/motion_snapshot.md); null for plain photos. */
    val motionVideoUri: Uri? = null,
)

/**
 * Pairs `capture_*` photos with their sidecar MP4 of the same basename. Sidecars are removed
 * from the grid (they are not standalone memories) and linked onto the photo instead.
 * Only `capture_` basenames pair — other apps' same-named jpg/mp4 stay independent.
 */
object GalleryMotionPairing {

    const val PAIR_PREFIX = "capture_"

    fun baseName(displayName: String): String = displayName.substringBeforeLast('.')

    fun pair(items: List<GalleryMedia>): List<GalleryMedia> {
        val sidecars = items.asSequence()
            .filter { it.kind == GalleryMediaKind.VIDEO }
            .filter { baseName(it.displayName).startsWith(PAIR_PREFIX) }
            .associateBy { baseName(it.displayName) }
        if (sidecars.isEmpty()) return items
        return items.mapNotNull { media ->
            if (media.kind == GalleryMediaKind.IMAGE) {
                media.copy(motionVideoUri = sidecars[baseName(media.displayName)]?.uri)
            } else if (baseName(media.displayName) in sidecars) {
                null
            } else {
                media
            }
        }
    }
}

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
    /** Basenames of sidecars still encoding; a matching tile shows a spinner instead of the badge. */
    val pendingMotionBaseNames: Set<String> = emptySet(),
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

/**
 * Shared `SimpleDateFormat` instances keyed by pattern + locale. `SimpleDateFormat` is not
 * thread-safe, so both lookup and formatting are synchronized.
 */
object DateFormatterCache {
    private val formatters = HashMap<String, SimpleDateFormat>()

    fun format(pattern: String, takenAtMillis: Long, locale: Locale = Locale.getDefault()): String {
        val key = "$pattern|${locale.toLanguageTag()}"
        synchronized(formatters) {
            val formatter = formatters.getOrPut(key) { SimpleDateFormat(pattern, locale) }
            return formatter.format(Date(takenAtMillis))
        }
    }
}

/** Month grouping, newest first. API 24-safe (`SimpleDateFormat`, no desugaring). */
object GalleryGrouping {

    fun monthKey(takenAtMillis: Long, locale: Locale = Locale.getDefault()): String =
        DateFormatterCache.format("yyyy-MM", takenAtMillis, locale)

    fun monthLabel(takenAtMillis: Long, locale: Locale = Locale.getDefault()): String =
        DateFormatterCache.format("LLLL yyyy", takenAtMillis, locale)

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
        val buckets = LinkedHashMap<String, MutableList<GalleryMedia>>()
        newestById.values.forEach { media ->
            val key = monthKey(media.takenAtMillis, locale)
            buckets.getOrPut(key) { mutableListOf() }.add(media)
        }
        return buckets.map { (key, bucket) ->
            GalleryGroup(
                key = key,
                label = monthLabel(bucket.first().takenAtMillis, locale),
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
