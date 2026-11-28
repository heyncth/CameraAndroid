package com.mijick.camera.dual

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.view.Surface
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mijick.camera.dual.engine.CapturedFrame
import com.mijick.camera.dual.engine.ConcurrentCaptureEngine
import com.mijick.camera.dual.engine.DualCaptureEngine
import com.mijick.camera.dual.engine.DualTier
import com.mijick.camera.dual.engine.SequentialCaptureEngine
import com.mijick.camera.manager.BitmapTransform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max

/** UI state of the dual-photo session (`docs/dual_photo.md` §3.6). */
sealed interface DualUiState {
    data object Preparing : DualUiState

    data class Ready(
        /** Tier actually bound, so the UI knows whether the selfie panel can be live. */
        val tier: DualTier,
        val pipCorner: PipCorner,
        val captureFailed: Boolean = false,
    ) : DualUiState

    data class Capturing(val step: Int, val total: Int) : DualUiState
    data class Review(val result: DualCaptureResult) : DualUiState
    data object Unsupported : DualUiState

    /** CAMERA is not granted: the session cannot start until the user allows it. */
    data object PermissionDenied : DualUiState
}

/**
 * Dual Photo state machine.
 *
 * Camera work is delegated to a [DualCaptureEngine]: tier 1 captures both cameras concurrently,
 * tier 2 falls back to a single unbind/rebind cycle. A failed tier-1 bind downgrades silently and
 * rewrites the cached capability, so the device is not probed twice on every launch.
 */
class DualPhotoManager : ViewModel() {

    private val _state = MutableStateFlow<DualUiState>(DualUiState.Preparing)
    val state: StateFlow<DualUiState> = _state.asStateFlow()

    private var context: Context? = null
    private var lifecycleOwner: LifecycleOwner? = null
    private var provider: ProcessCameraProvider? = null
    private var engine: DualCaptureEngine? = null

    private var pipCorner: PipCorner = PipCorner.TOP_LEFT

    /** Last [DualUiState.Ready] snapshot, so the capture overlay can keep the preview visible. */
    private var lastReady: DualUiState.Ready? = null

    private var mainPreviewView: PreviewView? = null
    private var secondaryPreviewView: PreviewView? = null

    /** Most recent [DualUiState.Review] payload, held so its bitmaps can be released deliberately. */
    private var lastResult: DualCaptureResult? = null

    /** Two threads: tier 1 writes two JPEGs at the same time. */
    private val executor: ExecutorService = Executors.newFixedThreadPool(2)

    // ------------------------------------------------------------------ setup

    fun setup(context: Context, lifecycleOwner: LifecycleOwner) {
        this.context = context.applicationContext
        this.lifecycleOwner = lifecycleOwner
        // Without this guard a denied request leaves the state at Preparing forever.
        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            _state.value = DualUiState.PermissionDenied
            return
        }
        viewModelScope.launch {
            _state.value = DualUiState.Preparing
            engine?.unbind()
            engine = null

            val provider = runCatching { awaitProvider(context) }.getOrNull()
            if (provider == null) {
                _state.value = DualUiState.Unsupported
                return@launch
            }
            this@DualPhotoManager.provider = provider

            val capability = DualCapabilityDetector.detect(context, provider)
            val bound = bindEngine(capability, provider, lifecycleOwner)
            if (bound == null) {
                _state.value = DualUiState.Unsupported
                return@launch
            }
            engine = bound
            syncPreviews()
            publishReady()
        }
    }

    /** §5.5 "Try again": drop the cached probe and bind from scratch. */
    fun retry() {
        val context = context ?: return
        val owner = lifecycleOwner ?: return
        DualCapabilityDetector.clearCache(context)
        setup(context, owner)
    }

    private suspend fun bindEngine(
        capability: DualCapability,
        provider: ProcessCameraProvider,
        owner: LifecycleOwner,
    ): DualCaptureEngine? = when (capability) {
        is DualCapability.Concurrent -> {
            val appContext = context ?: return null
            val concurrent = ConcurrentCaptureEngine(
                provider = provider,
                lifecycleOwner = owner,
                context = appContext,
                frontId = capability.frontId,
                backId = capability.backId,
                executor = executor,
            )
            if (concurrent.bind()) {
                concurrent
            } else {
                // Hardware advertised the pair but refused the bind: downgrade silently and remember
                // it, so the next launch skips the failing probe.
                concurrent.unbind()
                DualCapabilityDetector.markSequentialOnly(
                    appContext,
                    DualCapability.SequentialOnly(capability.frontId, capability.backId),
                )
                bindSequential(provider, owner, capability.frontId, capability.backId)
            }
        }
        is DualCapability.SequentialOnly ->
            bindSequential(provider, owner, capability.frontId, capability.backId)
        DualCapability.Unsupported -> null
    }

    private suspend fun bindSequential(
        provider: ProcessCameraProvider,
        owner: LifecycleOwner,
        frontId: String?,
        backId: String?,
    ): DualCaptureEngine? {
        val appContext = context ?: return null
        val sequential = SequentialCaptureEngine(
            provider = provider,
            lifecycleOwner = owner,
            context = appContext,
            frontId = frontId,
            backId = backId,
            executor = executor,
        )
        return if (sequential.bind()) sequential else null
    }

    // -------------------------------------------------------------- previews

    fun attachMainPreviewView(view: PreviewView?) {
        mainPreviewView = view
        syncPreviews()
    }

    fun attachSecondaryPreviewView(view: PreviewView?) {
        secondaryPreviewView = view
        syncPreviews()
    }

    /**
     * Detaches a view only when it is still the active one. A layout switch creates the new
     * [PreviewView] before the old composition is disposed, so an unconditional detach would
     * clear the replacement.
     */
    fun detachPreviewView(view: PreviewView) {
        if (mainPreviewView === view) mainPreviewView = null
        if (secondaryPreviewView === view) secondaryPreviewView = null
        syncPreviews()
    }

    private fun syncPreviews() {
        engine?.attachPreviews(
            main = mainPreviewView?.surfaceProvider,
            secondary = secondaryPreviewView?.surfaceProvider,
        )
    }

    // --------------------------------------------------------------- controls

    /**
     * Called once the drag settles: the panel snaps to [corner], which composition then reuses.
     *
     * Ignored outside [DualUiState.Ready]: publishing `Ready` mid-capture would dismiss the capture
     * overlay while the shutter is still running.
     */
    fun setPipCorner(corner: PipCorner) {
        if (pipCorner == corner || _state.value !is DualUiState.Ready) return
        pipCorner = corner
        publishReady()
    }

    /** Preview/layout snapshot captured before a shutter press, `null` before the first bind. */
    fun readySnapshot(): DualUiState.Ready? = lastReady

    private fun publishReady(captureFailed: Boolean = false) {
        val ready = DualUiState.Ready(
            tier = engine?.tier ?: DualTier.SEQUENTIAL,
            pipCorner = pipCorner,
            captureFailed = captureFailed,
        )
        lastReady = ready
        _state.value = ready
    }

    // ---------------------------------------------------------------- capture

    fun capture() {
        // §6.1/§6.6: no queueing, no overlapping sessions.
        if (_state.value !is DualUiState.Ready) return
        val engine = engine ?: return
        // The previous review has been left for good; its three full-size bitmaps go now rather
        // than whenever the collector next runs.
        recycleLastResult()
        val total = if (engine.tier == DualTier.CONCURRENT) 1 else 2
        _state.value = DualUiState.Capturing(1, total)
        viewModelScope.launch {
            updateRotation()
            val outcome = engine.capture { step ->
                _state.value = DualUiState.Capturing(step, total)
            }
            if (outcome.isTotalFailure) {
                publishReady(captureFailed = true)
                return@launch
            }
            val result = withContext(Dispatchers.Default) {
                val back = outcome.back?.toDualImage()
                val front = outcome.front?.toDualImage()
                if (back == null && front == null) return@withContext null
                DualCaptureResult(
                    back = back,
                    front = front,
                    combined = if (back != null && front != null) {
                        DualComposer.compose(back.bitmap, front.bitmap, pipCorner)
                    } else {
                        null
                    },
                    pipCorner = pipCorner,
                    tier = outcome.tier,
                    deltaMs = outcome.deltaMs,
                    deltaApproximate = outcome.deltaApproximate,
                    showDeltaWarning = outcome.shouldWarnDelta(DELTA_WARNING_MS),
                )
            }
            // Always restore the live preview, even when the second frame failed (§9).
            syncPreviews()
            if (result == null) {
                publishReady(captureFailed = true)
                return@launch
            }
            lastResult = result
            _state.value = DualUiState.Review(result)
        }
    }

    private fun updateRotation() {
        val rotation = mainPreviewView?.display?.rotation ?: Surface.ROTATION_0
        engine?.updateTargetRotation(rotation)
    }

    /**
     * Decodes at most [COMPOSE_MAX_LONG_EDGE] on the long edge, then applies the capture rotation.
     *
     * Tier 2 originals can be tens of megapixels; decoding them whole would blow the heap during
     * composition. The original JPEG on disk is untouched.
     */
    private fun CapturedFrame.toDualImage(): DualImage? {
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(width, height, COMPOSE_MAX_LONG_EDGE)
        }
        val decoded = runCatching { BitmapFactory.decodeFile(file.absolutePath, options) }.getOrNull()
        file.delete()
        if (decoded == null) return null
        val upright = if (rotationDegrees % 360 == 0) {
            decoded
        } else {
            BitmapTransform.rotate(decoded, rotationDegrees)
        }
        return DualImage(upright, timestampNs)
    }

    private fun sampleSize(width: Int, height: Int, maxLongEdge: Int): Int {
        if (width <= 0 || height <= 0) return 1
        var sample = 1
        var longest = max(width, height)
        while (longest / 2 >= maxLongEdge) {
            longest /= 2
            sample *= 2
        }
        return sample
    }

    // ------------------------------------------------------------------ review

    fun discard() {
        publishReady()
    }

    /** §8: save 2 originals + the combined image through MediaStore. */
    suspend fun saveAll(result: DualCaptureResult): Result<List<Uri>> {
        val context = context ?: return Result.failure(IllegalStateException("No context"))
        return withContext(Dispatchers.IO) { DualPhotoSaver.save(context, result) }
    }

    override fun onCleared() {
        recycleLastResult()
        engine?.unbind()
        executor.shutdown()
        super.onCleared()
    }

    private fun recycleLastResult() {
        lastResult?.recycle()
        lastResult = null
    }

    private suspend fun awaitProvider(context: Context): ProcessCameraProvider =
        suspendCancellableCoroutine { continuation ->
            val future = ProcessCameraProvider.getInstance(context)
            future.addListener(
                { runCatching { continuation.resume(future.get()) }.onFailure { continuation.resumeWithException(it) } },
                ContextCompat.getMainExecutor(context),
            )
        }

    companion object {
        /** §6.3 (pending decision, 300 ms suggested). */
        const val DELTA_WARNING_MS = 300L

        /** Longest edge used when decoding frames for review and composition. */
        const val COMPOSE_MAX_LONG_EDGE = 2048
    }
}
