package com.mijick.camera.dual.engine

import android.content.Context
import android.view.Surface
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.lifecycle.LifecycleOwner
import com.mijick.camera.core.CameraFlashMode
import com.mijick.camera.core.CameraPosition
import com.mijick.camera.manager.CameraSelectors
import com.mijick.camera.manager.ResolutionSelectors
import java.io.File
import java.util.concurrent.Executor

/**
 * Tier 2: one shutter, two captures in series, for devices without a concurrently bindable pair.
 *
 * The back preview stays live until the shutter is pressed. Exactly one unbind/bind cycle is used:
 * back capture → bind front → front capture → restore back preview.
 *
 * The front camera gets no live panel in this tier's automatic path. The manual sequence is the
 * exception: its second tap binds a front `Preview` onto the PiP surface, so the selfie is framed in
 * the panel it will actually occupy even though the two cameras are never open together.
 *
 * Capture uses `CAPTURE_MODE_MAXIMIZE_QUALITY` with an aspect-ratio-only selector, so the originals
 * are the largest JPEG the sensor offers rather than the 1440p concurrent ceiling.
 */
internal class SequentialCaptureEngine(
    private val provider: ProcessCameraProvider,
    private val lifecycleOwner: LifecycleOwner,
    private val context: Context,
    private val frontId: String?,
    private val backId: String?,
    private val executor: Executor,
) : DualCaptureEngine {

    override val tier: DualTier = DualTier.SEQUENTIAL

    private var rotation: Int = Surface.ROTATION_0

    private var backPreview: Preview? = null
    private var backCapture: ImageCapture? = null
    private var frontPreview: Preview? = null
    private var frontCapture: ImageCapture? = null

    private var backCamera: Camera? = null

    private var flashMode: CameraFlashMode = CameraFlashMode.OFF

    private var backTimestampSource: TimestampSource = TimestampSource.UNKNOWN
    private var frontTimestampSource: TimestampSource = TimestampSource.UNKNOWN

    private var mainSurface: Preview.SurfaceProvider? = null
    private var secondarySurface: Preview.SurfaceProvider? = null

    private val framesDir: File
        get() = File(context.cacheDir, FRAMES_DIRECTORY).apply { mkdirs() }

    private val backSelector: CameraSelector
        get() = CameraSelectors.forPosition(CameraPosition.BACK, backId)

    private val frontSelector: CameraSelector
        get() = CameraSelectors.forPosition(CameraPosition.FRONT, frontId)

    override val hasFlash: Boolean
        get() = backCamera?.cameraInfo?.hasFlashUnit() == true

    override suspend fun bind(): Boolean {
        runCatching { provider.unbindAll() }

        val preview = Preview.Builder()
            .setResolutionSelector(ResolutionSelectors.previewResolutionSelector())
            .build()
        val capture = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setResolutionSelector(ResolutionSelectors.tier2ImageResolutionSelector())
            .setTargetRotation(rotation)
            .build()
            .also { it.flashMode = flashMode.toImageCaptureFlashMode() }
        val front = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setResolutionSelector(ResolutionSelectors.tier2ImageResolutionSelector())
            .setTargetRotation(rotation)
            .build()
        // Built here, bound only for the manual sequence's second tap.
        val frontPreview = Preview.Builder()
            .setResolutionSelector(ResolutionSelectors.previewResolutionSelector())
            .build()

        // Read once at bind: one IPC per camera, and the value cannot change mid-session.
        backTimestampSource = readTimestampSource(context, backId)
        frontTimestampSource = readTimestampSource(context, frontId)

        val camera = runCatching {
            provider.bindToLifecycle(lifecycleOwner, backSelector, preview, capture)
        }.getOrNull()

        if (camera == null) {
            runCatching { provider.unbindAll() }
            return false
        }

        backPreview = preview
        backCapture = capture
        frontCapture = front
        this.frontPreview = frontPreview
        backCamera = camera
        preview.setSurfaceProvider(mainSurface)
        frontPreview.setSurfaceProvider(secondarySurface)
        return true
    }

    override fun attachPreviews(main: Preview.SurfaceProvider?, secondary: Preview.SurfaceProvider?) {
        mainSurface = main
        secondarySurface = secondary
        backPreview?.setSurfaceProvider(main)
        frontPreview?.setSurfaceProvider(secondary)
    }

    override fun setFlashMode(mode: CameraFlashMode) {
        flashMode = mode
        runCatching { backCapture?.flashMode = mode.toImageCaptureFlashMode() }
    }

    override suspend fun capture(onStep: (Int) -> Unit): DualCaptureOutcome {
        onStep(1)
        val back = captureBack()

        onStep(2)
        val front = captureFront(withPreview = false)

        return DualCaptureOutcome(
            back = back,
            front = front,
            tier = tier,
            failures = failuresFor(back, front),
        )
    }

    override suspend fun captureLens(position: CameraPosition): CapturedFrame? =
        when (position) {
            CameraPosition.BACK -> captureBack()
            // The manual sequence frames the selfie where it will be composed.
            CameraPosition.FRONT -> captureFront(withPreview = true)
        }

    private suspend fun captureBack(): CapturedFrame? = backCapture?.captureJpeg(
        executor = executor,
        lensFacing = CameraSelector.LENS_FACING_BACK,
        timestampSource = backTimestampSource,
        timeoutMs = TIER2_TIMEOUT_MS,
        directory = framesDir,
    )

    /**
     * Binds the front camera for exactly one frame; any failure degrades to a partial result.
     * Always restores the back preview, even when the capture failed.
     */
    private suspend fun captureFront(withPreview: Boolean): CapturedFrame? {
        val frontCapture = frontCapture ?: return null
        val preview = frontPreview.takeIf { withPreview }
        val bound = runCatching {
            provider.unbindAll()
            if (preview == null) {
                provider.bindToLifecycle(lifecycleOwner, frontSelector, frontCapture)
            } else {
                preview.setSurfaceProvider(secondarySurface)
                provider.bindToLifecycle(lifecycleOwner, frontSelector, preview, frontCapture)
            }
        }.isSuccess

        val frame = if (bound) {
            frontCapture.captureJpeg(
                executor = executor,
                lensFacing = CameraSelector.LENS_FACING_FRONT,
                timestampSource = frontTimestampSource,
                timeoutMs = TIER2_TIMEOUT_MS,
                directory = framesDir,
            )
        } else {
            null
        }

        restoreBackPreview()
        return frame
    }

    private fun restoreBackPreview() {
        val preview = backPreview ?: return
        val capture = backCapture ?: return
        runCatching {
            provider.unbindAll()
            provider.bindToLifecycle(lifecycleOwner, backSelector, preview, capture)
            preview.setSurfaceProvider(mainSurface)
        }
    }

    override fun updateTargetRotation(surfaceRotation: Int) {
        rotation = surfaceRotation
        backCapture?.targetRotation = surfaceRotation
        frontCapture?.targetRotation = surfaceRotation
    }

    override fun unbind() {
        runCatching { provider.unbindAll() }
        backPreview = null
        backCapture = null
        frontPreview = null
        frontCapture = null
        backCamera = null
    }

    private companion object {
        const val FRAMES_DIRECTORY = "dual_capture"

        /** Locked decision: 5 s for the sequential tier, which includes the camera switch. */
        const val TIER2_TIMEOUT_MS = 5_000L
    }
}
