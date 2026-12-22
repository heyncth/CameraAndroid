package com.mijick.camera.manager

import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import com.mijick.camera.core.CameraOutputType
import com.mijick.camera.core.MCameraError
import com.mijick.camera.core.MCameraMedia
import com.mijick.camera.enhance.AutoEnhancer
import com.mijick.camera.enhance.ShotMeta
import com.mijick.camera.motion.MotionCaptureEngine
import com.mijick.camera.motion.MotionPending
import com.mijick.camera.motion.MotionVideoEncoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** Motion Snapshot delivery events: the still photo arrives first, the MP4 sidecar later. */
internal sealed interface MotionDelivery {
    data class Photo(val bitmap: Bitmap, val baseName: String) : MotionDelivery
    data class Video(val videoUri: Uri, val baseName: String) : MotionDelivery
}

/** Serializes MP4 encodes so back-to-back shots cannot run two encoders at once. */
private val motionEncodeMutex = Mutex()

/** Survives ViewModel clear so a sidecar frozen during teardown still lands in cache. */
private val motionEncodeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/**
 * Photo capture port of `CameraManager+PhotoOutput.swift`:
 * in-memory buffer, orientation from image info, mirror rule, filter chain, media hand-off.
 *
 * Motion Snapshot (docs/motion_snapshot.md §5): when enabled the shutter opens the engine,
 * the JPEG's `imageInfo.timestamp` anchors the pre-roll. The still photo is delivered at once
 * (`MotionDelivery.Photo`); the post-roll + MP4 encode run in the background and deliver
 * `MotionDelivery.Video` when done. Any failure keeps the photo — the sidecar is just skipped.
 */
internal fun CameraManager.takePicture() {
    val imageCapture = this.imageCapture ?: return
    val state = attributes.value
    // One photo capture in flight at a time: a second tap while busy is ignored.
    if (state.isCapturing) return
    // A new capture supersedes any stale failure card from the previous attempt.
    updateError(null)
    previewView?.display?.rotation?.let { imageCapture.targetRotation = it }
    val shutterMs = SystemClock.elapsedRealtime()
    // Shutter-moment snapshot: last CaptureResult + current zoom, not a later preview frame.
    val meta = shotMeta()
    val shotGeneration = photoGeneration.incrementAndGet()
    update { copy(isCapturing = true, capturePulse = capturePulse + 1) }
    val motionActive = state.isMotionEnabled && state.outputType == CameraOutputType.PHOTO
    val generation = if (motionActive) motion.beginCapture(System.nanoTime()) else null

    imageCapture.takePicture(
        executor,
        object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val anchorRawNs = image.imageInfo.timestamp
                val bitmap = try {
                    val raw = image.toBitmap()
                    val transformed = BitmapTransform.transform(
                        raw,
                        image.imageInfo.rotationDegrees,
                        shouldMirrorOutput(),
                        state.cameraFilters,
                    )
                    if (transformed !== raw) raw.recycle()
                    transformed
                } finally {
                    image.close()
                }
                // Unlock the shutter as soon as the still is decoded; enhancement is best-effort.
                update { copy(isCapturing = false) }

                if (generation == null) {
                    enhanceAndDeliver(bitmap, meta, shutterMs, shotGeneration)
                    return
                }
                // A stale generation (rebind/cancel/timeout) delivers the photo plain (docs §5).
                val accepted = motion.onJpeg(generation, anchorRawNs, System.nanoTime())
                if (!accepted) {
                    enhanceAndDeliver(bitmap, meta, shutterMs, shotGeneration)
                    return
                }
                val baseName = motion.baseName(generation) ?: "capture_${System.currentTimeMillis()}"
                deliverMotionPhoto(bitmap, baseName, shutterMs)
                watchPostRoll(generation, baseName)
            }

            override fun onError(exception: ImageCaptureException) {
                if (generation != null) motion.cancelCapture()
                update { copy(isCapturing = false) }
                // The session stays alive; only the capture is reported, so the shutter is not
                // pressed into a silent no-op.
                updateError(MCameraError.CAPTURE_FAILED)
            }
        },
    )
}

/**
 * Background auto-enhance then hand off; timeout or failure keeps the original bitmap.
 */
private fun CameraManager.enhanceAndDeliver(
    bitmap: Bitmap,
    meta: ShotMeta,
    shutterMs: Long,
    shotGeneration: Int,
) {
    scope.launch {
        val enhanced = enhanceKeyPhoto(bitmap, meta)
        if (shotGeneration != photoGeneration.get()) {
            // A newer shot superseded this one; drop the late result.
            if (enhanced !== bitmap) enhanced.recycle()
            bitmap.recycle()
            Log.i(TAG, "stale enhance discarded (shot $shotGeneration)")
            return@launch
        }
        // The pre-enhance bitmap has no other owner on this path.
        if (enhanced !== bitmap) bitmap.recycle()
        setCapturedMedia(MCameraMedia.of(enhanced))
        Log.i(
            TAG,
            "photo ready: shutter→delivered ${SystemClock.elapsedRealtime() - shutterMs}ms " +
                "(enhance=${if (enhanced !== bitmap) "applied" else "original"})",
        )
    }
}

private suspend fun CameraManager.enhanceKeyPhoto(bitmap: Bitmap, meta: ShotMeta): Bitmap =
    AutoEnhancer.enhanceWithTimeout(
        bitmap = bitmap,
        meta = meta,
        timeoutMs = ENHANCE_TIMEOUT_MS,
    ) ?: bitmap

/** Motion path: the still photo is handed off now; the MP4 follows when the encode finishes. */
private fun CameraManager.deliverMotionPhoto(bitmap: Bitmap, baseName: String, shutterMs: Long) {
    setPendingMotion(baseName, true)
    val delivered = sendMotionDelivery(MotionDelivery.Photo(bitmap, baseName))
    Log.i(
        TAG,
        "motion photo ready: shutter→delivered=${delivered} " +
            "${SystemClock.elapsedRealtime() - shutterMs}ms base=$baseName",
    )
}

/** Drives the post-roll poll until the engine freezes the data or aborts. */
private fun CameraManager.watchPostRoll(generation: Int, baseName: String) {
    scope.launch {
        while (true) {
            delay(POLL_INTERVAL_MS)
            when (val result = motion.poll(generation, System.nanoTime())) {
                MotionCaptureEngine.Result.Pending -> Unit

                // Photo was already delivered; an abort only skips the MP4 sidecar — unless a
                // lifecycle freeze handed the encode off, which keeps the pending entry alive
                // until deliverMotionVideo settles it.
                MotionCaptureEngine.Result.Aborted -> {
                    if (!motion.consumeHandoff(baseName)) setPendingMotion(baseName, false)
                    return@launch
                }

                is MotionCaptureEngine.Result.Ready -> {
                    deliverMotionVideo(result.pending, baseName)
                    return@launch
                }
            }
        }
    }
}

/** Hands a sidecar frozen by [MotionSession.finishInFlight] to the out-of-lifetime encode scope. */
internal fun CameraManager.handoffMotionEncode(frozen: Pair<MotionPending, String>?) {
    val (pending, baseName) = frozen ?: return
    motionEncodeScope.launch { deliverMotionVideo(pending, baseName) }
}

/** Marks a sidecar's basename as encoding / settled, mirroring the set into the gallery grid. */
private fun CameraManager.setPendingMotion(baseName: String, pending: Boolean) {
    val current = attributes.value.pendingMotionBaseNames
    val next = if (pending) current + baseName else current - baseName
    if (next == current) return
    update { copy(pendingMotionBaseNames = next) }
    gallery.setPendingMotion(next)
}

/** Encode-then-deliver the sidecar; any encoder failure simply skips it (photo is safe). */
internal suspend fun CameraManager.deliverMotionVideo(pending: MotionPending, baseName: String) {
    val context = context ?: return
    val dir = File(context.cacheDir, "motion").apply { mkdirs() }
    val file = File(dir, "$baseName.mp4")
    val startedMs = SystemClock.elapsedRealtime()
    val result = withContext(Dispatchers.IO) {
        motionEncodeMutex.withLock { MotionVideoEncoder().encode(pending, file) }
    }
    when (result) {
        is MotionVideoEncoder.Result.Success -> {
            val delivered = sendMotionDelivery(MotionDelivery.Video(Uri.fromFile(result.file), baseName))
            Log.i(
                TAG,
                "motion sidecar ready: encode→delivered=$delivered " +
                    "${SystemClock.elapsedRealtime() - startedMs}ms base=$baseName",
            )
        }

        MotionVideoEncoder.Result.Failed -> Log.w(TAG, "motion sidecar encode failed; photo kept")
    }
    setPendingMotion(baseName, false)
}

private const val TAG = "PhotoCapture"
private const val POLL_INTERVAL_MS = 100L

/** Auto-enhance budget per key photo; over budget the original bitmap is delivered. */
private const val ENHANCE_TIMEOUT_MS = 1500L
