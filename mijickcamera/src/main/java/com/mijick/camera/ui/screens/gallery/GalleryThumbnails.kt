package com.mijick.camera.ui.screens.gallery

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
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
    return bitmap?.asImageBitmap()
}
