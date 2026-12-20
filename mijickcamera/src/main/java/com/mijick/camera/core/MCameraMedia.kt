package com.mijick.camera.core

import android.graphics.Bitmap
import android.net.Uri

data class MCameraMedia(
    private val bitmap: Bitmap? = null,
    private val video: Uri? = null,
    private val motionVideo: Uri? = null,
    private val motionBaseName: String? = null,
) {
    init {
        require(bitmap != null || video != null) { "MCameraMedia requires an image or a video" }
    }

    fun getImage(): Bitmap? = bitmap
    fun getVideo(): Uri? = video

    /** Sidecar MP4 of a Motion Snapshot pair; null for a plain photo. */
    fun getMotionVideo(): Uri? = motionVideo

    /** Shared `capture_<millis>` basename of the pair, for hosts saving both files. */
    fun getMotionBaseName(): String? = motionBaseName

    companion object {
        fun of(bitmap: Bitmap): MCameraMedia = MCameraMedia(bitmap = bitmap)
        fun of(video: Uri): MCameraMedia = MCameraMedia(video = video)
        fun of(bitmap: Bitmap, motionVideo: Uri, motionBaseName: String): MCameraMedia =
            MCameraMedia(bitmap = bitmap, motionVideo = motionVideo, motionBaseName = motionBaseName)
    }
}
