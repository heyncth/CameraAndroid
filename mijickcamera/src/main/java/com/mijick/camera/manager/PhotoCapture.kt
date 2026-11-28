package com.mijick.camera.manager

import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import com.mijick.camera.core.MCameraError
import com.mijick.camera.core.MCameraMedia

/**
 * Photo capture port of `CameraManager+PhotoOutput.swift`:
 * in-memory buffer, orientation from image info, mirror rule, filter chain, media hand-off.
 */
internal fun CameraManager.takePicture() {
    val imageCapture = this.imageCapture ?: return
    previewView?.display?.rotation?.let { imageCapture.targetRotation = it }
    val state = attributes.value

    imageCapture.takePicture(
        executor,
        object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val bitmap = try {
                    val raw = image.toBitmap()
                    val rotated = BitmapTransform.rotate(raw, image.imageInfo.rotationDegrees)
                    val flipped = if (shouldMirrorOutput()) BitmapTransform.mirror(rotated) else rotated
                    BitmapTransform.applyFilters(flipped, state.cameraFilters)
                } finally {
                    image.close()
                }
                setCapturedMedia(MCameraMedia.of(bitmap))
            }

            override fun onError(exception: ImageCaptureException) {
                // The session stays alive; only the capture is reported, so the shutter is not
                // pressed into a silent no-op.
                updateError(MCameraError.CAPTURE_FAILED)
            }
        },
    )
}
