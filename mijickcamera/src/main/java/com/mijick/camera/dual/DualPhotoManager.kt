package com.mijick.camera.dual

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.view.Surface
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mijick.camera.core.CameraFlashMode
import com.mijick.camera.core.CameraPosition
import com.mijick.camera.dual.engine.CapturedFrame
import com.mijick.camera.dual.engine.DualCaptureEngine
import com.mijick.camera.dual.engine.SequentialCaptureEngine
import com.mijick.camera.manager.BitmapTransform
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max

/** How a dual shot is driven from the shutter (top-bar pill in Dual mode). */
enum class DualCaptureMode {
    /** One tap captures both cameras. */
    AUTO,

    /** One tap per camera; the app switches the capture target between taps. */
    MANUAL,
}

/** UI state of the dual-photo session (`docs/dual_photo.md` §3.6). */
sealed interface DualUiState {
    data object Preparing : DualUiState

    data class Ready(
        val pipCorner: PipCorner,
        /** Main panel shows the front camera; the PiP holds the back camera. */
        val mainIsFront: Boolean = false,
        val captureMode: DualCaptureMode = DualCaptureMode.MANUAL,
        /** Manual mode: the first frame is held and the next tap captures the other camera. */
        val awaitingSecond: Boolean = false,
        /** True while the held frame and the live preview have been exchanged by a PiP tap. */
        val pipSwapped: Boolean = false,
        /** Frozen first frame shown in a panel while the second capture waits; `null` otherwise. */
        val pipPreview: Bitmap? = null,
        val captureFailed: Boolean = false,
        val gridVisible: Boolean = true,
        val flashMode: CameraFlashMode = CameraFlashMode.OFF,
        val hasFlash: Boolean = false,
        /** Mirror the selfie in previews and in the composed image (default off). */
        val mirrorSelfie: Boolean = false,
    ) : DualUiState

    data class Capturing(val step: Int, val total: Int) : DualUiState
    data object Unsupported : DualUiState

    /** CAMERA is not granted: the session cannot start until the user allows it. */
    data object PermissionDenied : DualUiState
}

/**
 * Dual Photo state machine.
 *
 * Camera work is delegated to [SequentialCaptureEngine]: one lens is bound at a time and each
 * shutter sequence captures back/front in series. The capability check is pure and uncached.
 *
 * One shot produces exactly one combined [Bitmap], sent on a buffered channel exposed via
 * [captures]. The two originals are decoded, composed and recycled, so nothing is kept alive
 * after the hand-off.
 */
class DualPhotoManager : ViewModel() {

    private val _state = MutableStateFlow<DualUiState>(DualUiState.Preparing)
    val state: StateFlow<DualUiState> = _state.asStateFlow()

    private val captureChannel = Channel<Bitmap>(Channel.BUFFERED)

    /**
     * One combined image per shutter sequence. [receiveAsFlow] gives the single host collector
     * ownership of a delivered bitmap (never recycled here); results stay buffered across
     * rotation/backgrounding and are drained only when the manager is cleared.
     */
    val captures: Flow<Bitmap> = captureChannel.receiveAsFlow()

    private var context: Context? = null
    private var lifecycleOwner: LifecycleOwner? = null
    private var provider: ProcessCameraProvider? = null
    private var engine: DualCaptureEngine? = null

    private var pipCorner: PipCorner = PipCorner.TOP_RIGHT
    private var mainIsFront: Boolean = false
    /** The lens the main panel showed when the manual sequence started; the panel returns to it. */
    private var step0MainIsFront: Boolean = false
    private var captureMode: DualCaptureMode = DualCaptureMode.MANUAL
    /** Set by a PiP tap while the second capture waits; cleared when the sequence ends. */
    private var pipSwapped: Boolean = false

    private var gridVisible: Boolean = true
    private var flashMode: CameraFlashMode = CameraFlashMode.OFF
    /** Mirrors the selfie in the composed image; previews follow the same flag (WYSIWYG). */
    private var mirrorSelfie: Boolean = false

    /** First frame of a manual sequence, decoded and held until the second tap. */
    private var pending: Bitmap? = null

    private var captureJob: Job? = null

    /** In-flight bind. Cancelled when the user leaves Dual, so a late bind cannot steal the provider. */
    private var setupJob: Job? = null

    /** Serializes panel rebinds (swap, mode change, capture steps); never overlaps. */
    private val panelMutex = Mutex()
    private var panelJob: Job? = null
    private val _panelBusy = MutableStateFlow(false)

    /** True while a panel rebind is running; the shutter ignores taps meanwhile. */
    val panelBusy: StateFlow<Boolean> = _panelBusy.asStateFlow()

    /** Last [DualUiState.Ready] snapshot, so the capture overlay can keep the preview visible. */
    private var lastReady: DualUiState.Ready? = null

    private var mainPreviewView: PreviewView? = null
    private var secondaryPreviewView: PreviewView? = null

    /** One thread: the sequential engine writes one JPEG at a time. */
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()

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
        setupJob?.cancel()
        setupJob = viewModelScope.launch {
            captureJob?.cancel()
            captureJob = null
            recyclePending()
            _state.value = DualUiState.Preparing
            engine?.unbind()
            engine = null

            val provider = try {
                awaitProvider(context)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (provider == null) {
                if (isActive) _state.value = DualUiState.Unsupported
                return@launch
            }
            if (!isActive) return@launch
            this@DualPhotoManager.provider = provider

            val capability = DualCapabilityDetector.detect(context)
            val bound = bindEngine(capability, provider, lifecycleOwner)
            if (bound == null) {
                if (isActive) _state.value = DualUiState.Unsupported
                return@launch
            }
            // The user may have left Dual while the bind was running: give the provider back at once
            // instead of leaving a dual session bound underneath the single camera.
            if (!isActive) {
                bound.unbind()
                return@launch
            }
            engine = bound
            bound.setFlashMode(flashMode)
            syncPreviews()
            publishReady()
        }
    }

    /**
     * Drops the camera binding when the user leaves Dual mode. The mode row, not a close button,
     * is the way out, so this has to be as complete as [onCleared].
     */
    fun release() {
        setupJob?.cancel()
        setupJob = null
        panelJob?.cancel()
        panelJob = null
        _panelBusy.value = false
        captureJob?.cancel()
        captureJob = null
        engine?.unbind()
        engine = null
        provider = null
        recyclePending()
        lastReady = null
        mainIsFront = false
        step0MainIsFront = false
        _state.value = DualUiState.Preparing
    }

    /** Releases the session and waits for cancelled binds/captures to finish unwinding. */
    suspend fun releaseAndJoin() {
        val setup = setupJob
        val panel = panelJob
        val capture = captureJob
        release()
        setup?.join()
        panel?.join()
        capture?.join()
    }

    /** "Try again": re-run the pure capability check and bind from scratch. */
    fun retry() {
        val context = context ?: return
        val owner = lifecycleOwner ?: return
        setup(context, owner)
    }

    private suspend fun bindEngine(
        capability: DualCapability,
        provider: ProcessCameraProvider,
        owner: LifecycleOwner,
    ): DualCaptureEngine? = when (capability) {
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

    /**
     * Sequential tier: exactly one lens is bound and the engine parks it on the surface the manager
     * hands out, so the raw mapping is always the right one. While the second capture waits and the
     * user tapped the PiP, the surfaces are exchanged so the live camera renders in the PiP.
     */
    private fun syncPreviews() {
        val engine = engine ?: return
        val main = mainPreviewView?.surfaceProvider
        val secondary = secondaryPreviewView?.surfaceProvider
        if (pipSwapped && pending != null) engine.attachPreviews(main = secondary, secondary = main)
        else engine.attachPreviews(main = main, secondary = secondary)
    }

    /**
     * Moves the main panel to [targetIsFront] by rebinding the one live camera. Returns false when
     * the rebind failed (state is left untouched).
     */
    private suspend fun moveMainPanel(targetIsFront: Boolean): Boolean {
        val engine = engine ?: return false
        val target = if (targetIsFront) CameraPosition.FRONT else CameraPosition.BACK
        if (!engine.bindMain(target)) return false
        mainIsFront = targetIsFront
        syncPreviews()
        return true
    }

    /** Serialized panel rebind: marks the manager busy and never overlaps another rebind. */
    private suspend fun rebindMainPanel(targetIsFront: Boolean): Boolean {
        _panelBusy.value = true
        return try {
            panelMutex.withLock { moveMainPanel(targetIsFront) }
        } finally {
            _panelBusy.value = false
        }
    }

    // --------------------------------------------------------------- controls

    /** Preferences carried over when Dual mode is entered, so the top bar does not reset.
     *  The mirror toggle stays dual's own (default off) and is deliberately not carried over. */
    fun applyPreferences(
        gridVisible: Boolean,
        flashMode: CameraFlashMode,
    ) {
        this.gridVisible = gridVisible
        this.flashMode = flashMode
        engine?.setFlashMode(flashMode)
        if (_state.value is DualUiState.Ready) publishReady()
    }

    fun setGridVisible(visible: Boolean) {
        if (gridVisible == visible) return
        gridVisible = visible
        if (_state.value is DualUiState.Ready) publishReady()
    }

    fun setFlashMode(mode: CameraFlashMode) {
        if (flashMode == mode) return
        flashMode = mode
        engine?.setFlashMode(mode)
        if (_state.value is DualUiState.Ready) publishReady()
    }

    fun setMirrorSelfie(enabled: Boolean) {
        if (mirrorSelfie == enabled) return
        mirrorSelfie = enabled
        if (_state.value is DualUiState.Ready) publishReady()
    }

    fun setCaptureMode(mode: DualCaptureMode) {
        if (captureMode == mode || _panelBusy.value) return
        captureMode = mode
        // A half-finished sequence belongs to the old mode; it can never be completed.
        val hadPending = pending != null
        recyclePending()
        if (hadPending) {
            // The panel was swapped for the second tap; send it back to the step-0 lens.
            panelJob = viewModelScope.launch {
                try {
                    if (rebindMainPanel(step0MainIsFront) && _state.value is DualUiState.Ready) {
                        publishReady()
                    }
                } finally {
                    panelJob = null
                }
            }
        } else if (_state.value is DualUiState.Ready) {
            publishReady()
        }
    }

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

    /** Swap the main panel and the PiP by rebinding the one live camera. Blocked while a manual
     * sequence holds its first frame or another panel rebind is still running. */
    fun swapCameras() {
        val ready = _state.value as? DualUiState.Ready ?: return
        if (ready.awaitingSecond || _panelBusy.value) return
        _panelBusy.value = true
        panelJob = viewModelScope.launch {
            try {
                if (rebindMainPanel(!mainIsFront) && _state.value is DualUiState.Ready) {
                    publishReady()
                }
            } finally {
                panelJob = null
            }
        }
    }

    /**
     * Exchanges the held frame and the live preview while the second capture waits. No rebind:
     * the bound camera is re-pointed at the other surface, the panels swap what they show.
     * The saved image follows this state — swapped means the second frame lands in the main slot.
     */
    fun swapPipDuringWait() {
        val ready = _state.value as? DualUiState.Ready ?: return
        if (!ready.awaitingSecond) return
        pipSwapped = !pipSwapped
        syncPreviews()
        publishReady()
    }

    /** Preview/layout snapshot captured before a shutter press, `null` before the first bind. */
    fun readySnapshot(): DualUiState.Ready? = lastReady

    private fun publishReady(
        captureFailed: Boolean = false,
        awaitingSecond: Boolean = pending != null,
    ) {
        val ready = DualUiState.Ready(
            pipCorner = pipCorner,
            mainIsFront = mainIsFront,
            captureMode = captureMode,
            awaitingSecond = awaitingSecond,
            captureFailed = captureFailed,
            gridVisible = gridVisible,
            flashMode = flashMode,
            hasFlash = engine?.hasFlash == true,
            mirrorSelfie = mirrorSelfie,
            pipSwapped = pipSwapped,
            pipPreview = pending,
        )
        lastReady = ready
        _state.value = ready
    }

    // ---------------------------------------------------------------- capture

    fun capture() {
        // §6.1/§6.6: no queueing, no overlapping sessions; ignore taps during a panel rebind.
        val ready = _state.value as? DualUiState.Ready ?: return
        if (_panelBusy.value) return
        val engine = engine ?: return
        if (captureMode == DualCaptureMode.MANUAL) {
            if (ready.awaitingSecond) captureSecond(engine) else captureFirst(engine)
        } else {
            captureAutomatic(engine)
        }
    }

    /** AUTO: one tap, both cameras; the composed main slot follows the panel at shutter time. */
    private fun captureAutomatic(engine: DualCaptureEngine) {
        recyclePending()
        captureJob = viewModelScope.launch {
            val mainAtRest = mainIsFront
            _state.value = DualUiState.Capturing(1, 2)
            updateRotation()
            val outcome = engine.capture { step -> _state.value = DualUiState.Capturing(step, 2) }
            // engine.capture leaves the binding on the front camera; put the panel back where it was.
            if (!rebindMainPanel(mainAtRest)) {
                mainIsFront = mainAtRest
                syncPreviews()
            }
            if (outcome.isTotalFailure) {
                publishReady(captureFailed = true)
                return@launch
            }
            // Main slot = the lens the panel showed when the shutter was pressed.
            deliver(
                mainFrame = if (mainAtRest) outcome.front else outcome.back,
                pipFrame = if (mainAtRest) outcome.back else outcome.front,
            )
        }
    }

    /** MANUAL step 1: hold the main frame; the main panel then moves to the other lens. */
    private fun captureFirst(engine: DualCaptureEngine) {
        recyclePending()
        step0MainIsFront = mainIsFront
        _state.value = DualUiState.Capturing(1, 2)
        captureJob = viewModelScope.launch {
            updateRotation()
            val frame = engine.captureLens(mainPosition())
            val bitmap = withContext(Dispatchers.Default) { frame?.decodeUpright() }
            if (bitmap == null) {
                syncPreviews()
                publishReady(captureFailed = true)
                return@launch
            }
            pending = bitmap
            // Step 1: frame the second shot where it will land — on the main panel.
            if (!rebindMainPanel(!step0MainIsFront)) {
                recyclePending()
                publishReady(captureFailed = true)
                return@launch
            }
            publishReady(awaitingSecond = true)
        }
    }

    /** MANUAL step 2: capture the other camera, restore the step-0 panel, compose. */
    private fun captureSecond(engine: DualCaptureEngine) {
        val first = pending ?: return
        pending = null
        val step0 = step0MainIsFront
        // A PiP tap during the wait flips which frame lands in the main slot of the saved image.
        val swapped = pipSwapped
        pipSwapped = false
        _state.value = DualUiState.Capturing(2, 2)
        captureJob = viewModelScope.launch {
            updateRotation()
            val other = if (step0) CameraPosition.BACK else CameraPosition.FRONT
            val frame = engine.captureLens(other)
            val second = withContext(Dispatchers.Default) { frame?.decodeUpright() }
            // Panel returns to the step-0 lens before the result is shown. Even when the rebind
            // fails the state must match the step-0 lens, or the composed mirror slot is wrong.
            if (!rebindMainPanel(step0)) {
                mainIsFront = step0
                syncPreviews()
            }
            composeAndDeliver(
                // Save matches the panels during the wait: the frame shown large on the main
                // panel lands in the main slot of the image.
                main = if (swapped) first else second,
                pip = if (swapped) second else first,
                mainHoldsFront = if (swapped) step0 else !step0,
            )
        }
    }

    private fun mainPosition(): CameraPosition =
        if (mainIsFront) CameraPosition.FRONT else CameraPosition.BACK

    private suspend fun deliver(mainFrame: CapturedFrame?, pipFrame: CapturedFrame?) {
        val decoded = withContext(Dispatchers.Default) {
            mainFrame?.decodeUpright() to pipFrame?.decodeUpright()
        }
        composeAndDeliver(main = decoded.first, pip = decoded.second)
    }

    /**
     * Composes the combined image, recycles both inputs and hands the result to the collector.
     * [mainHoldsFront] says which panel got the front frame, so only that slot is mirrored by
     * default (toggle off = natural mirror preview), matching the single-camera front path.
     */
    private suspend fun composeAndDeliver(
        main: Bitmap?,
        pip: Bitmap?,
        mainHoldsFront: Boolean = mainIsFront,
    ) {
        syncPreviews()
        if (main == null || pip == null) {
            main?.recycle()
            pip?.recycle()
            publishReady(captureFailed = true)
            return
        }
        val mirrorMain = mainHoldsFront && !mirrorSelfie
        val mirrorPip = !mainHoldsFront && !mirrorSelfie
        val combined = withContext(Dispatchers.Default) {
            val mainBitmap = if (mirrorMain) BitmapTransform.mirror(main) else main
            val pipBitmap = if (mirrorPip) BitmapTransform.mirror(pip) else pip
            runCatching { DualComposer.compose(mainBitmap, pipBitmap, pipCorner) }
                .getOrNull()
                .also {
                    if (mainBitmap !== main) mainBitmap.recycle()
                    if (pipBitmap !== pip) pipBitmap.recycle()
                }
        }
        main.recycle()
        pip.recycle()
        if (combined == null) {
            publishReady(captureFailed = true)
            return
        }
        // Ownership of the combined bitmap moves to the receiver on success. If the channel is
        // closed/full, log and recycle it instead of leaking an undelivered bitmap.
        val sent = captureChannel.trySend(combined)
        if (sent.isFailure) {
            Log.w(TAG, "dual capture delivery failed: ${sent.exceptionOrNull()}")
            if (!combined.isRecycled) combined.recycle()
        }
        publishReady()
    }

    private fun updateRotation() {
        val rotation = mainPreviewView?.display?.rotation ?: Surface.ROTATION_0
        engine?.updateTargetRotation(rotation)
    }

    /**
     * Decodes at most [COMPOSE_MAX_LONG_EDGE] on the long edge, then applies the capture rotation.
     *
     * Tier 2 originals can be tens of megapixels; decoding them whole would blow the heap during
     * composition. The original JPEG on disk is untouched — it is deleted once decoded.
     */
    private fun CapturedFrame.decodeUpright(): Bitmap? {
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(width, height, COMPOSE_MAX_LONG_EDGE)
        }
        val decoded = runCatching { BitmapFactory.decodeFile(file.absolutePath, options) }.getOrNull()
        file.delete()
        if (decoded == null) return null
        return if (rotationDegrees % 360 == 0) {
            decoded
        } else {
            BitmapTransform.rotate(decoded, rotationDegrees)
        }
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

    override fun onCleared() {
        setupJob?.cancel()
        setupJob = null
        panelJob?.cancel()
        panelJob = null
        _panelBusy.value = false
        captureJob?.cancel()
        captureJob = null
        recyclePending()
        engine?.unbind()
        captureChannel.close()
        while (true) {
            val bitmap = captureChannel.tryReceive().getOrNull() ?: break
            if (!bitmap.isRecycled) bitmap.recycle()
        }
        executor.shutdown()
        super.onCleared()
    }

    private fun recyclePending() {
        val held = pending
        pending = null
        pipSwapped = false
        if (held == null) return
        // Drop the state's reference first: the UI must never draw a recycled bitmap.
        if (_state.value is DualUiState.Ready) publishReady()
        held.takeIf { !it.isRecycled }?.recycle()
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
        private const val TAG = "DualPhotoManager"

        /** Longest edge used when decoding frames for composition. */
        const val COMPOSE_MAX_LONG_EDGE = 2048
    }
}
