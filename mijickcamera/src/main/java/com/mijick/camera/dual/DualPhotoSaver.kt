package com.mijick.camera.dual

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore

/**
 * Saves the three dual-photo outputs through MediaStore (`docs/dual_photo.md` §8).
 *
 * Originals are never replaced by the combined image, and every file carries the dual metadata
 * (capture id, tier, delta, PiP corner, device model) in `DESCRIPTION`.
 */
object DualPhotoSaver {

    private const val ALBUM = "MijickCamera"
    private const val JPEG_QUALITY = 95

    fun save(context: Context, result: DualCaptureResult): Result<List<Uri>> = runCatching {
        val captureId = System.currentTimeMillis().toString()
        val description = buildString {
            append("dual_capture_id=").append(captureId)
            append(";pip=").append(result.pipCorner.name.lowercase())
            append(";tier=").append(result.tier.name.lowercase())
            result.deltaMs?.let {
                append(";delta_ms=").append(it)
                append(";delta_approx=").append(result.deltaApproximate)
            }
            append(";device_model=").append(Build.MODEL)
        }
        val uris = mutableListOf<Uri>()
        result.back?.let {
            uris += saveBitmap(context, it.bitmap, "dual_${captureId}_back.jpg", description)
        }
        result.front?.let {
            uris += saveBitmap(context, it.bitmap, "dual_${captureId}_front.jpg", description)
        }
        result.combined?.let {
            uris += saveBitmap(context, it, "dual_${captureId}_combined.jpg", description)
        }
        uris.toList()
    }

    private fun saveBitmap(context: Context, bitmap: Bitmap, name: String, description: String): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.DESCRIPTION, description)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/$ALBUM")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("MediaStore refused $name")
        try {
            resolver.openOutputStream(uri)?.use { stream ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, stream)) {
                    error("Could not encode $name")
                }
            } ?: error("Could not open $name for writing")
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val published = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            resolver.update(uri, published, null, null)
        }
        return uri
    }
}
