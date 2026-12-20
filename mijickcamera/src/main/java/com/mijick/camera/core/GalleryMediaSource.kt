package com.mijick.camera.core

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Abstraction over where gallery items come from. The library itself does not persist captures,
 * so hosts point this at their own directory (default demo) or at MediaStore.
 */
interface GalleryMediaSource {
    suspend fun load(): GalleryLoadResult

    /**
     * Second pass for details that need the file opened: dimensions and video duration.
     * [load] runs before the grid is painted, so a source that pays per item keeps it here.
     * The returned list must keep [load]'s order and ids.
     */
    suspend fun enrich(items: List<GalleryMedia>): List<GalleryMedia> = items

    suspend fun delete(items: List<GalleryMedia>): GalleryDeleteResult =
        GalleryDeleteResult.Unsupported

    val requiresReadPermission: Boolean get() = false
}

/** Scans an app-owned directory. No storage permission is required. */
class FileDirectoryMediaSource(
    private val directory: File,
    private val extensions: Set<String> = DEFAULT_EXTENSIONS,
) : GalleryMediaSource {

    override suspend fun load(): GalleryLoadResult = withContext(Dispatchers.IO) {
        try {
            if (!directory.exists() || !directory.isDirectory) {
                return@withContext GalleryLoadResult.Success(emptyList())
            }
            // Cheap pass: File metadata only, so the grid paints before any file is opened.
            val items = directory.listFiles()
                .orEmpty()
                .asSequence()
                .filter { it.isFile }
                .filter { it.extension.lowercase(Locale.US) in extensions }
                .sortedByDescending { it.lastModified() }
                .take(MAX_ITEMS)
                .map { it.toGalleryMedia() }
                .toList()
            GalleryLoadResult.Success(items)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            GalleryLoadResult.Failure(GalleryError.LoadFailed)
        }
    }

    override suspend fun enrich(items: List<GalleryMedia>): List<GalleryMedia> =
        withContext(Dispatchers.IO) {
            items.map { media ->
                val file = File(media.id)
                if (file.isFile) file.readDetails(media) else media
            }
        }

    override suspend fun delete(items: List<GalleryMedia>): GalleryDeleteResult =
        withContext(Dispatchers.IO) {
            val failed = items.filterNot { media ->
                val file = media.uri.path?.let(::File)
                file?.delete() == true
            }.map { it.id }
            if (failed.isEmpty()) GalleryDeleteResult.Success else GalleryDeleteResult.Partial(failed)
        }

    companion object {
        val DEFAULT_EXTENSIONS: Set<String> =
            setOf("jpg", "jpeg", "png", "webp", "mp4", "webm", "3gp", "m4v")
        internal val VIDEO_EXTENSIONS: Set<String> = setOf("mp4", "webm", "3gp", "m4v")
        private const val MAX_ITEMS = 5_000
    }
}

/** File-backed item: id is the absolute path, uri is `file://`. */
internal fun File.toGalleryMedia(): GalleryMedia {
    val kind = if (extension.lowercase(Locale.US) in FileDirectoryMediaSource.VIDEO_EXTENSIONS) {
        GalleryMediaKind.VIDEO
    } else {
        GalleryMediaKind.IMAGE
    }
    return GalleryMedia(
        id = absolutePath,
        uri = Uri.fromFile(this),
        takenAtMillis = lastModified(),
        kind = kind,
        displayName = name,
    )
}

/** Opens the file: an image header read, or a container parse for a video. */
internal fun File.readDetails(media: GalleryMedia): GalleryMedia {
    var durationMillis: Long? = null
    var width = 0
    var height = 0

    if (media.kind == GalleryMediaKind.VIDEO) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(absolutePath)
            durationMillis = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.takeIf { it > 0 }
            width = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: 0
            height = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: 0
        } catch (_: Throwable) {
            // A corrupt video still shows a tile; the viewer reports playback failure.
        } finally {
            runCatching { retriever.release() }
        }
    } else {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeFile(absolutePath, options) }
        width = options.outWidth.coerceAtLeast(0)
        height = options.outHeight.coerceAtLeast(0)
    }

    return media.copy(durationMillis = durationMillis, width = width, height = height)
}

/**
 * Read-only MediaStore source. The consuming app owns the storage permission declarations;
 * the library manifest intentionally declares none (`docs/gallery.md` §5.2).
 *
 * [localPhotoDirs] merges app-owned photo directories (e.g. motion snapshots hidden from the
 * stock gallery) into the same list so pairing and grouping see one timeline.
 */
class MediaStoreMediaSource(
    private val context: Context,
    private val localPhotoDirs: List<File> = emptyList(),
) : GalleryMediaSource {

    override val requiresReadPermission: Boolean get() = true

    override suspend fun load(): GalleryLoadResult = withContext(Dispatchers.IO) {
        try {
            val images = queryImages()
            val videos = queryVideos()
            val local = localPhotos()
            GalleryLoadResult.Success(
                (images + videos + local)
                    .sortedByDescending { it.takenAtMillis }
                    .take(MAX_ITEMS)
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: SecurityException) {
            GalleryLoadResult.Failure(GalleryError.PermissionDenied)
        } catch (_: Throwable) {
            GalleryLoadResult.Failure(GalleryError.LoadFailed)
        }
    }

    override suspend fun enrich(items: List<GalleryMedia>): List<GalleryMedia> =
        withContext(Dispatchers.IO) {
            items.map { media ->
                if (media.uri.scheme == "file") {
                    val file = File(media.id)
                    if (file.isFile) file.readDetails(media) else media
                } else {
                    media
                }
            }
        }

    override suspend fun delete(items: List<GalleryMedia>): GalleryDeleteResult =
        withContext(Dispatchers.IO) {
            val failed = items.filterNot { media ->
                if (media.uri.scheme == "file") {
                    media.uri.path?.let(::File)?.delete() == true
                } else {
                    runCatching { context.contentResolver.delete(media.uri, null, null) > 0 }
                        .getOrDefault(false)
                }
            }.map { it.id }
            if (failed.isEmpty()) GalleryDeleteResult.Success else GalleryDeleteResult.Partial(failed)
        }

    private fun localPhotos(): List<GalleryMedia> = localPhotoDirs
        .asSequence()
        .filter { it.isDirectory }
        .flatMap { dir ->
            dir.listFiles().orEmpty().asSequence()
                .filter { it.isFile }
                .filter { it.extension.lowercase(Locale.US) in PHOTO_EXTENSIONS }
        }
        .map { it.toGalleryMedia() }
        .toList()

    private fun queryImages(): List<GalleryMedia> {
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.ImageColumns.DATE_TAKEN,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT,
        )
        return query(
            collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection = projection,
            kind = GalleryMediaKind.IMAGE,
            durationColumn = null,
        )
    }

    private fun queryVideos(): List<GalleryMedia> {
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.VideoColumns.DATE_TAKEN,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
            MediaStore.Video.Media.DURATION,
        )
        return query(
            collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            projection = projection,
            kind = GalleryMediaKind.VIDEO,
            durationColumn = MediaStore.Video.Media.DURATION,
        )
    }

    private fun query(
        collection: Uri,
        projection: Array<String>,
        kind: GalleryMediaKind,
        durationColumn: String?,
    ): List<GalleryMedia> {
        val items = mutableListOf<GalleryMedia>()
        // Newest first, pushed into the query so the provider can stop reading at MAX_ITEMS
        // instead of materialising every row on the device.
        context.contentResolver.query(collection, projection, null, null, TAKEN_AT_DESC)?.use { cursor ->
            val idIndex = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
            val nameIndex = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
            val takenIndex = cursor.getColumnIndex(MediaStore.Images.ImageColumns.DATE_TAKEN)
            val addedIndex = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED)
            val widthIndex = cursor.getColumnIndex(MediaStore.MediaColumns.WIDTH)
            val heightIndex = cursor.getColumnIndex(MediaStore.MediaColumns.HEIGHT)
            val durationIndex = durationColumn?.let { cursor.getColumnIndex(it) } ?: -1

            while (cursor.moveToNext()) {
                if (items.size >= MAX_ITEMS) break
                if (idIndex < 0) continue
                val id = cursor.getLong(idIndex)
                val taken = takenIndex.takeIf { it >= 0 }?.let { cursor.getLong(it) } ?: 0L
                val added = addedIndex.takeIf { it >= 0 }?.let { cursor.getLong(it) } ?: 0L
                val duration = durationIndex.takeIf { it >= 0 }
                    ?.let { cursor.getLong(it) }
                    ?.takeIf { it > 0 }
                items += GalleryMedia(
                    id = "$collection/$id",
                    uri = ContentUris.withAppendedId(collection, id),
                    takenAtMillis = if (taken > 0) taken else added * 1_000L,
                    kind = kind,
                    durationMillis = duration,
                    width = widthIndex.takeIf { it >= 0 }?.let { cursor.getInt(it) } ?: 0,
                    height = heightIndex.takeIf { it >= 0 }?.let { cursor.getInt(it) } ?: 0,
                    displayName = nameIndex.takeIf { it >= 0 }?.let { cursor.getString(it) }.orEmpty(),
                )
            }
        }
        return items
    }

    private companion object {
        private const val MAX_ITEMS = 5_000
        private val PHOTO_EXTENSIONS: Set<String> = setOf("jpg", "jpeg", "png", "webp")

        /**
         * Newest first, with the `date_added` fallback folded in: a plain `DATE_TAKEN DESC` sort
         * drops rows with no `datetaken` to the end, which would rank fresh downloads as oldest.
         */
        private val TAKEN_AT_DESC =
            "CASE WHEN ${MediaStore.Images.ImageColumns.DATE_TAKEN} IS NULL " +
                "THEN ${MediaStore.MediaColumns.DATE_ADDED} * 1000 " +
                "ELSE ${MediaStore.Images.ImageColumns.DATE_TAKEN} END DESC"
    }
}

/** Read-permission sets for MediaStore sources on every supported API level. */
object GalleryPermissions {

    fun requiredReadPermissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
        )
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun hasReadPermission(context: Context): Boolean =
        requiredReadPermissions().all { permission ->
            ContextCompat.checkSelfPermission(context, permission) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        }
}
