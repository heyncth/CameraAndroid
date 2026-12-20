package com.mijick.camera.ui.screens.gallery

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.mijick.camera.core.GalleryMedia
import com.mijick.camera.manager.GalleryThumbnailLoader

/** Decodes off the main thread and cancels when the tile leaves composition. */
@Composable
internal fun rememberGalleryBitmap(
    media: GalleryMedia?,
    loader: GalleryThumbnailLoader?,
    targetPx: Int,
): ImageBitmap? {
    val bitmap by produceState<Bitmap?>(
        initialValue = null,
        media?.id,
        targetPx,
        loader,
    ) {
        value = if (media != null && loader != null) loader.load(media, targetPx) else null
    }
    // Keep one wrapper per decoded Bitmap: calling asImageBitmap() on every composition makes a
    // new instance, which looks like a new thumbnail to consumers (e.g. the gallery button replays
    // its grow animation on every recomposition).
    return remember(bitmap) { bitmap?.asImageBitmap() }
}
