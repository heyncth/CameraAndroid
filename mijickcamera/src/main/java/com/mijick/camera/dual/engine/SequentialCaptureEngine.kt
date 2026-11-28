package com.mijick.camera.dual.engine

import android.content.Context
import android.view.Surface
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.lifecycle.LifecycleOwner
import com.mijick.camera.core.CameraPosition
import com.mijick.camera.manager.CameraSelectors
import com.mijick.camera.manager.ResolutionSelectors
import java.io.File
import java.util.concurrent.Executor

/**
 * Tier 2: one shutter, two captures in series, for devices without a concurrently bindable pair.
 *
 * The back preview stays live until the shutter is pressed. Exactly one unbind/bind cycle is used:
 * back capture → bind front → front capture → restore back preview. The front panel has no live
 * surface in this tier; the UI is expected to show a placement placeholder instead.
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
    private var frontCapture: ImageCapture? = null

    private var backTimestampSource: TimestampSource = TimestampSource.UNKNOWN
    private var frontTimestampSource: TimestampSource = TimestampSource.UNKNOWN

    private var mainSurface: Preview.SurfaceProvider? = null

    private val framesDir: File
        get() = File(context.cacheDir, FRAMES_DIRECTORY).apply { mkdirs() }

    private val backSelector: CameraSelector
        get() = CameraSelectors.forPosition(CameraPosition.BACK, backId)

    private val frontSelector: CameraSelector
        get() = CameraSelectors.forPosition(CameraPosition.FRONT, frontId)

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
        val front = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setResolutionSelector(ResolutionSelectors.tier2ImageResolutionSelector())
            .setTargetRotation(rotation)
            .build()

        // Read once at bind: one IPC per camera, and the value cannot change mid-session.
        backTimestampSource = readTimestampSource(context, backId)
        frontTimestampSource = readTimestampSource(context, frontId)

        val bound = runCatching {
            provider.bindToLifecycle(lifecycleOwner, backSelector, preview, capture)
            true
        }.getOrDefault(false)

        if (!bound) {
            runCatching { provider.unbindAll() }
            return false
        }

        backPreview = preview
        backCapture = capture
        frontCapture = front
        preview.setSurfaceProvider(mainSurface)
        return true
    }

    override fun attachPreviews(main: Preview.SurfaceProvider?, secondary: Preview.SurfaceProvider?) {
        mainSurface = main
        // The secondary panel is intentionally not bound in this tier.
        backPreview?.setSurfaceProvider(main)
    }

    override suspend fun capture(onStep: (Int) -> Unit): DualCaptureOutcome {
        onStep(1)
        val back = backCapture?.captureJpeg(
            executor = executor,
            lensFacing = CameraSelector.LENS_FACING_BACK,
            timestampSource = backTimestampSource,
            timeoutMs = TIER2_TIMEOUT_MS,
            directory = framesDir,
        )

        onStep(2)
        val front = captureFront()

        // Always restore the live preview, even when the second frame failed.
        restoreBackPreview()

        return DualCaptureOutcome(
            back = back,
            front = front,
            tier = tier,
            failures = failuresFor(back, front),
        )
    }

    /** Binds the front camera for exactly one frame; any failure degrades to a partial result. */
    private suspend fun captureFront(): CapturedFrame? {
        val frontCapture = frontCapture ?: return null
        val bound = runCatching {
            provider.unbindAll()
            provider.bindToLifecycle(lifecycleOwner, frontSelector, frontCapture)
            true
        }.getOrDefault(false)
        if (!bound) return null

        return frontCapture.captureJpeg(
            executor = executor,
            lensFacing = CameraSelector.LENS_FACING_FRONT,
            timestampSource = frontTimestampSource,
            timeoutMs = TIER2_TIMEOUT_MS,
            directory = framesDir,
        )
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
        frontCapture = null
    }

    private companion object {
        const val FRAMES_DIRECTORY = "dual_capture"

        /** Locked decision: 5 s for the sequential tier, which includes the camera switch. */
        const val TIER2_TIMEOUT_MS = 5_000L
    }
}
