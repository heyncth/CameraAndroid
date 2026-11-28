package com.mijick.camera.core

import android.graphics.Bitmap
import android.net.Uri

data class MCameraMedia(
    private val bitmap: Bitmap? = null,
    private val video: Uri? = null,
) {
    init {
        require(bitmap != null || video != null) { "MCameraMedia requires an image or a video" }
    }

    fun getImage(): Bitmap? = bitmap
    fun getVideo(): Uri? = video

    companion object {
        fun of(bitmap: Bitmap): MCameraMedia = MCameraMedia(bitmap = bitmap)
        fun of(video: Uri): MCameraMedia = MCameraMedia(video = video)
    }
}
