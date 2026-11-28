package com.mijick.camera.dual.engine

import android.content.Context
import android.view.Surface
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ConcurrentCamera
import androidx.camera.core.ImageCapture
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.lifecycle.LifecycleOwner
import com.mijick.camera.core.CameraFlashMode
import com.mijick.camera.core.CameraPosition
import com.mijick.camera.manager.CameraSelectors
import com.mijick.camera.manager.ResolutionSelectors
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.io.File
import java.util.concurrent.Executor

/**
 * Tier 1: both cameras open at once through CameraX non-composition concurrent mode.
 *
 * Each camera gets its own `UseCaseGroup` with `Preview` + `ImageCapture` — the documented maximum of
 * two use cases per camera. The shared-group composition mode is deliberately not used: it is
 * documented for preview and recording, and it has no still-capture output.
 *
 * Nothing is unbound between the two captures, so the shutter never blanks the preview. Manual mode
 * only chooses which `ImageCapture` fires, so both taps stay on the same live binding.
 */
internal class ConcurrentCaptureEngine(
    private val provider: ProcessCameraProvider,
    private val lifecycleOwner: LifecycleOwner,
    private val context: Context,
    private val frontId: String,
    private val backId: String,
    private val executor: Executor,
) : DualCaptureEngine {

    override val tier: DualTier = DualTier.CONCURRENT

    private var rotation: Int = Surface.ROTATION_0

    private var backPreview: Preview? = null
    private var backCapture: ImageCapture? = null
    private var frontPreview: Preview? = null
    private var frontCapture: ImageCapture? = null

    /** Back camera handle, kept for the flash-unit query only. */
    private var backCamera: Camera? = null

    private var flashMode: CameraFlashMode = CameraFlashMode.OFF

    private var backTimestampSource: TimestampSource = TimestampSource.UNKNOWN
    private var frontTimestampSource: TimestampSource = TimestampSource.UNKNOWN

    private var mainSurface: Preview.SurfaceProvider? = null
    private var secondarySurface: Preview.SurfaceProvider? = null

    private val framesDir: File
        get() = File(context.cacheDir, FRAMES_DIRECTORY).apply { mkdirs() }

    override val hasFlash: Boolean
        get() = backCamera?.cameraInfo?.hasFlashUnit() == true

    override suspend fun bind(): Boolean {
        runCatching { provider.unbindAll() }

        val backPreview = Preview.Builder()
            .setResolutionSelector(ResolutionSelectors.previewResolutionSelector())
            .build()
        val frontPreview = Preview.Builder()
            .setResolutionSelector(ResolutionSelectors.previewResolutionSelector())
            .build()

        val backCapture = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setResolutionSelector(ResolutionSelectors.tier1ImageResolutionSelector())
            .setTargetRotation(rotation)
            .build()
            .also { it.flashMode = flashMode.toImageCaptureFlashMode() }
        val frontCapture = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setResolutionSelector(ResolutionSelectors.tier1ImageResolutionSelector())
            .setTargetRotation(rotation)
            .build()

        // Local ids come from the capability probe, so no CameraInfo lookup is needed here.
        backTimestampSource = readTimestampSource(context, backId)
        frontTimestampSource = readTimestampSource(context, frontId)

        val concurrent = runCatching {
            provider.bindToLifecycle(
                listOf(
                    ConcurrentCamera.SingleCameraConfig(
                        CameraSelectors.forPosition(CameraPosition.BACK, backId),
                        UseCaseGroup.Builder()
                            .addUseCase(backPreview)
                            .addUseCase(backCapture)
                            .build(),
                        lifecycleOwner,
                    ),
                    ConcurrentCamera.SingleCameraConfig(
                        CameraSelectors.forPosition(CameraPosition.FRONT, frontId),
                        UseCaseGroup.Builder()
                            .addUseCase(frontPreview)
                            .addUseCase(frontCapture)
                            .build(),
                        lifecycleOwner,
                    ),
                ),
            )
        }.getOrNull()

        if (concurrent == null) {
            runCatching { provider.unbindAll() }
            return false
        }

        this.backPreview = backPreview
        this.backCapture = backCapture
        this.frontPreview = frontPreview
        this.frontCapture = frontCapture
        // The returned cameras follow the config order, so index 0 is the back camera.
        this.backCamera = concurrent.cameras.firstOrNull()
            ?: concurrent.cameras.firstOrNull { camera ->
                camera.cameraInfo.lensFacing == CameraSelector.LENS_FACING_BACK
            }
        attachPreviews(mainSurface, secondarySurface)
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

    override suspend fun capture(onStep: (Int) -> Unit): DualCaptureOutcome = coroutineScope {
        onStep(1)
        val back = backCapture
        val front = frontCapture

        // Both requests are started in the same turn, before either suspends.
        val backDeferred = async {
            back?.captureJpeg(
                executor = executor,
                lensFacing = CameraSelector.LENS_FACING_BACK,
                timestampSource = backTimestampSource,
                timeoutMs = TIER1_TIMEOUT_MS,
                directory = framesDir,
            )
        }
        val frontDeferred = async {
            front?.captureJpeg(
                executor = executor,
                lensFacing = CameraSelector.LENS_FACING_FRONT,
                timestampSource = frontTimestampSource,
                timeoutMs = TIER1_TIMEOUT_MS,
                directory = framesDir,
            )
        }

        val backFrame = backDeferred.await()
        val frontFrame = frontDeferred.await()
        DualCaptureOutcome(
            back = backFrame,
            front = frontFrame,
            tier = tier,
            failures = failuresFor(backFrame, frontFrame),
        )
    }

    override suspend fun captureLens(position: CameraPosition): CapturedFrame? =
        when (position) {
            CameraPosition.BACK -> backCapture?.captureJpeg(
                executor = executor,
                lensFacing = CameraSelector.LENS_FACING_BACK,
                timestampSource = backTimestampSource,
                timeoutMs = TIER1_TIMEOUT_MS,
                directory = framesDir,
            )

            CameraPosition.FRONT -> frontCapture?.captureJpeg(
                executor = executor,
                lensFacing = CameraSelector.LENS_FACING_FRONT,
                timestampSource = frontTimestampSource,
                timeoutMs = TIER1_TIMEOUT_MS,
                directory = framesDir,
            )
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

        /** Locked decision: 3 s per camera, both cameras run in parallel. */
        const val TIER1_TIMEOUT_MS = 3_000L
    }
}

/** Shared failure projection: the outcome is the source of truth, this only names what was missing. */
internal fun failuresFor(back: CapturedFrame?, front: CapturedFrame?): List<CaptureFailure> =
    buildList {
        if (back == null) add(CaptureFailure(CameraSelector.LENS_FACING_BACK))
        if (front == null) add(CaptureFailure(CameraSelector.LENS_FACING_FRONT))
    }
