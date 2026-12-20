package com.mijick.camera.manager

import android.net.Uri
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import com.mijick.camera.core.CameraOutputType
import com.mijick.camera.core.MCameraError
import com.mijick.camera.core.MCameraMedia
import com.mijick.camera.motion.MotionCaptureEngine
import com.mijick.camera.motion.MotionPending
import com.mijick.camera.motion.MotionVideoEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import android.graphics.Bitmap

/**
 * Photo capture port of `CameraManager+PhotoOutput.swift`:
 * in-memory buffer, orientation from image info, mirror rule, filter chain, media hand-off.
 *
 * Motion Snapshot (docs/motion_snapshot.md §5): when enabled the shutter opens the engine,
 * the JPEG's `imageInfo.timestamp` anchors the pre-roll, and the pair is delivered once —
 * `onMotionCaptured` on encode success, `onImageCaptured` on any failure (photo never lost).
 */
internal fun CameraManager.takePicture() {
    val imageCapture = this.imageCapture ?: return
    previewView?.display?.rotation?.let { imageCapture.targetRotation = it }
    val state = attributes.value
    val motionActive = state.isMotionEnabled && state.outputType == CameraOutputType.PHOTO
    val generation = if (motionActive) motion.beginCapture(System.nanoTime()) else null

    imageCapture.takePicture(
        executor,
        object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val anchorRawNs = image.imageInfo.timestamp
                val bitmap = try {
                    val raw = image.toBitmap()
                    val rotated = BitmapTransform.rotate(raw, image.imageInfo.rotationDegrees)
                    val flipped = if (shouldMirrorOutput()) BitmapTransform.mirror(rotated) else rotated
                    BitmapTransform.applyFilters(flipped, state.cameraFilters)
                } finally {
                    image.close()
                }

                if (generation == null) {
                    setCapturedMedia(MCameraMedia.of(bitmap))
                    return
                }
                // A stale generation (rebind/cancel/timeout) delivers the photo plain (docs §5).
                val accepted = motion.onJpeg(generation, anchorRawNs, System.nanoTime())
                if (!accepted) {
                    setCapturedMedia(MCameraMedia.of(bitmap))
                    return
                }
                watchPostRoll(generation, bitmap)
            }

            override fun onError(exception: ImageCaptureException) {
                if (generation != null) motion.cancelCapture()
                // The session stays alive; only the capture is reported, so the shutter is not
                // pressed into a silent no-op.
                updateError(MCameraError.CAPTURE_FAILED)
            }
        },
    )
}

/** Drives the post-roll poll until the engine freezes the data or aborts. */
private fun CameraManager.watchPostRoll(generation: Int, bitmap: Bitmap) {
    scope.launch {
        while (true) {
            delay(POLL_INTERVAL_MS)
            when (val result = motion.poll(generation, System.nanoTime())) {
                MotionCaptureEngine.Result.Pending -> Unit

                MotionCaptureEngine.Result.Aborted -> {
                    setCapturedMedia(MCameraMedia.of(bitmap))
                    return@launch
                }

                is MotionCaptureEngine.Result.Ready -> {
                    deliverMotionPair(generation, bitmap, result.pending)
                    return@launch
                }
            }
        }
    }
}

/** Encode-then-deliver: pair on success, plain photo on any encoder failure (docs §P6). */
private suspend fun CameraManager.deliverMotionPair(
    generation: Int,
    bitmap: Bitmap,
    pending: MotionPending,
) {
    val context = context
    val baseName = motion.baseName(generation)
    val result = if (context == null || baseName == null) {
        MotionVideoEncoder.Result.Failed
    } else {
        val dir = File(context.cacheDir, "motion").apply { mkdirs() }
        val file = File(dir, "$baseName.mp4")
        withContext(Dispatchers.IO) { MotionVideoEncoder().encode(pending, file) }
    }
    when (result) {
        is MotionVideoEncoder.Result.Success ->
            setCapturedMedia(MCameraMedia.of(bitmap, Uri.fromFile(result.file), baseName!!))

        MotionVideoEncoder.Result.Failed ->
            setCapturedMedia(MCameraMedia.of(bitmap))
    }
}

private const val POLL_INTERVAL_MS = 100L
