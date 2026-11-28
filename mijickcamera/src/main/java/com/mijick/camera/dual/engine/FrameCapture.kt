package com.mijick.camera.dual.engine

import android.graphics.ImageFormat
import android.os.SystemClock
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.Executor
import kotlin.coroutines.resume

/**
 * One JPEG capture that keeps the camera's original bytes.
 *
 * CameraX hands back the encoded JPEG in `planes[0]`; that buffer is written to disk verbatim, so
 * EXIF and encoder quality survive instead of going through `toBitmap()` → re-encode.
 *
 * The `ImageProxy` is always closed — including after a timeout, when a late frame still arrives and
 * would otherwise wedge the capture queue.
 *
 * @return the frame, or `null` on timeout, encoder error, non-JPEG output or IO failure.
 */
internal suspend fun ImageCapture.captureJpeg(
    executor: Executor,
    lensFacing: Int,
    timestampSource: TimestampSource,
    timeoutMs: Long,
    directory: File,
): CapturedFrame? = withTimeoutOrNull(timeoutMs) {
    suspendCancellableCoroutine { continuation ->
        takePicture(
            executor,
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    var frame: CapturedFrame? = null
                    try {
                        frame = image.toJpegFile(directory, lensFacing, timestampSource)
                    } catch (_: Throwable) {
                        frame = null
                    } finally {
                        image.close()
                    }
                    if (continuation.isActive) {
                        continuation.resume(frame)
                    } else {
                        // Timed out (or cancelled) while the frame was in flight: the bytes are
                        // unusable, so drop them rather than leave a stray file in the cache.
                        frame?.file?.delete()
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    if (continuation.isActive) continuation.resume(null)
                }
            },
        )
    }
}

private fun ImageProxy.toJpegFile(
    directory: File,
    lensFacing: Int,
    timestampSource: TimestampSource,
): CapturedFrame {
    require(format == ImageFormat.JPEG) { "Expected JPEG output, got $format" }
    val plane = planes.firstOrNull() ?: error("JPEG capture returned no plane")
    val buffer = plane.buffer
    val bytes = ByteArray(buffer.remaining())
    buffer.get(bytes)

    directory.mkdirs()
    val file = File(directory, "cap_${lensFacing}_${imageInfo.timestamp}.jpg")
    file.writeBytes(bytes)

    return CapturedFrame(
        file = file,
        width = width,
        height = height,
        rotationDegrees = imageInfo.rotationDegrees,
        timestampNs = imageInfo.timestamp,
        timestampSource = timestampSource,
        lensFacing = lensFacing,
        callbackElapsedRealtimeNs = SystemClock.elapsedRealtimeNanos(),
    )
}
