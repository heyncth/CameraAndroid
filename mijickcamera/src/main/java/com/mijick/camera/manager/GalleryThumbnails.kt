package com.mijick.camera.manager

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.LruCache
import com.mijick.camera.core.GalleryMedia
import com.mijick.camera.core.GalleryMediaKind
import com.mijick.camera.core.GallerySampling
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max

/**
 * Bounded asynchronous thumbnail decoding for the gallery and the camera cover button.
 * Platform APIs only (no Coil), keyed by item id + requested size.
 */
internal class GalleryThumbnailLoader(
    private val context: Context,
    maxBytes: Int = (Runtime.getRuntime().maxMemory() / 8).toInt(),
) {
    // Grid tiles (~512 px) and the full-screen viewer (~2048 px) differ by an order of magnitude
    // in bytes. Sharing one LRU let a couple of viewer pages evict every visible tile, so each
    // size class gets its own budget.
    private val gridCache = newCache(maxBytes / 2)
    private val viewerCache = newCache(maxBytes - maxBytes / 2)

    private fun newCache(bytes: Int) = object : LruCache<String, Bitmap>(bytes) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    private fun cacheFor(targetPx: Int) =
        if (targetPx <= GRID_TARGET_MAX_PX) gridCache else viewerCache

    suspend fun load(media: GalleryMedia, targetPx: Int): Bitmap? = withContext(Dispatchers.IO) {
        val target = targetPx.coerceAtLeast(64)
        val key = "${media.id}@$target"
        val cache = cacheFor(target)
        cache.get(key)?.let { return@withContext it }
        val bitmap = when (media.kind) {
            GalleryMediaKind.IMAGE -> decodeImage(media, target)
            GalleryMediaKind.VIDEO -> decodeVideo(media, target)
        }
        if (bitmap != null) cache.put(key, bitmap)
        bitmap
    }

    private fun decodeImage(media: GalleryMedia, targetPx: Int): Bitmap? {
        val path = media.uri.path
        return if (media.uri.scheme == "file" && path != null) {
            decodeFile(path, targetPx)
        } else {
            decodeStream(media, targetPx)
        }
    }

    private fun decodeFile(path: String, targetPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = GallerySampling.sampleSize(bounds.outWidth, bounds.outHeight, targetPx)
        }
        return runCatching { BitmapFactory.decodeFile(path, options) }.getOrNull()
    }

    private fun decodeStream(media: GalleryMedia, targetPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching {
            context.contentResolver.openInputStream(media.uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = GallerySampling.sampleSize(bounds.outWidth, bounds.outHeight, targetPx)
        }
        return runCatching {
            context.contentResolver.openInputStream(media.uri)?.use {
                BitmapFactory.decodeStream(it, null, options)
            }
        }.getOrNull()
    }

    private fun decodeVideo(media: GalleryMedia, targetPx: Int): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, media.uri)
            // API 27+: decode directly at thumbnail size instead of a full-size frame plus a copy.
            decodeScaledVideoFrame(retriever, media, targetPx)
                ?: decodeFullVideoFrame(retriever, targetPx)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun decodeScaledVideoFrame(
        retriever: MediaMetadataRetriever,
        media: GalleryMedia,
        targetPx: Int,
    ): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return null
        val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            ?.toIntOrNull()?.takeIf { it > 0 } ?: media.width
        val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            ?.toIntOrNull()?.takeIf { it > 0 } ?: media.height
        if (width <= 0 || height <= 0) return null
        val longest = max(width, height)
        val ratio = if (longest > targetPx) targetPx.toFloat() / longest else 1f
        val targetWidth = (width * ratio).toInt().coerceAtLeast(1)
        val targetHeight = (height * ratio).toInt().coerceAtLeast(1)
        return runCatching {
            retriever.getScaledFrameAtTime(
                0,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                targetWidth,
                targetHeight,
            )
        }.getOrNull()
    }

    /** Pre-API 27 fallback (or when the scaled call fails): decode the full frame and scale it. */
    private fun decodeFullVideoFrame(retriever: MediaMetadataRetriever, targetPx: Int): Bitmap? {
        val frame = retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            ?: return null
        val longest = max(frame.width, frame.height)
        if (longest <= targetPx || longest == 0) return frame
        val ratio = targetPx.toFloat() / longest
        return Bitmap.createScaledBitmap(
            frame,
            (frame.width * ratio).toInt().coerceAtLeast(1),
            (frame.height * ratio).toInt().coerceAtLeast(1),
            true,
        ).also { if (it !== frame) frame.recycle() }
    }

    private companion object {
        /** Tile and cover decodes stay at or below this; anything larger is a viewer cover page. */
        const val GRID_TARGET_MAX_PX = 512
    }
}
