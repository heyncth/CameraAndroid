package com.mijick.camera.manager

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.util.Log
import android.util.Range
import android.util.Size
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mijick.camera.core.CameraClamps
import com.mijick.camera.core.CameraExposure
import com.mijick.camera.core.CameraFilter
import com.mijick.camera.core.CameraFlashMode
import com.mijick.camera.core.CameraLightMode
import com.mijick.camera.core.CameraManagerAttributes
import com.mijick.camera.core.CameraOutputType
import com.mijick.camera.core.CameraPosition
import com.mijick.camera.core.CameraResolution
import com.mijick.camera.core.DeviceOrientation
import com.mijick.camera.core.GalleryMediaSource
import com.mijick.camera.core.MCameraError
import com.mijick.camera.core.MCameraMedia
import com.mijick.camera.core.ZoomPresets
import com.mijick.camera.core.canRetainRecording
import com.mijick.camera.core.next
import com.mijick.camera.enhance.ShotMeta
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs

/**
 * Android port of MijickCamera's CameraManager.
 * Owns CameraX binding, capture state and the public attributes flow.
 */
class CameraManager internal constructor() : ViewModel() {

    private val _attributes = MutableStateFlow(CameraManagerAttributes())
    val attributes: StateFlow<CameraManagerAttributes> = _attributes.asStateFlow()

    /**
     * Motion Snapshot delivery: photo first, encoded MP4 sidecar later. Buffered so a result that
     * arrives while the host is stopped (rotation/background) is delivered when collection resumes;
     * [receiveAsFlow] keeps a single owner, so a result is never replayed to a second collector.
     */
    private val motionChannel = Channel<MotionDelivery>(Channel.BUFFERED)
    internal val motionDeliveries: Flow<MotionDelivery> = motionChannel.receiveAsFlow()

    /** Sends a motion delivery, logging and recycling an undelivered photo bitmap on failure. */
    internal fun sendMotionDelivery(delivery: MotionDelivery): Boolean {
        val result = motionChannel.trySend(delivery)
        if (result.isFailure) {
            Log.w(TAG, "motion delivery dropped: ${result.exceptionOrNull()}")
            if (delivery is MotionDelivery.Photo) {
                delivery.bitmap.takeIf { !it.isRecycled }?.recycle()
            }
        }
        return result.isSuccess
    }

    internal var context: Context? = null
    private var lifecycleOwner: LifecycleOwner? = null
    private var provider: ProcessCameraProvider? = null
    private var preview: Preview? = null

    /** Aspect the current [preview] use case was built for; flips on Photo↔Video rebinds. */
    private var previewIsWide = false
    internal var previewView: PreviewView? = null
    internal var imageCapture: ImageCapture? = null
    internal var videoCapture: VideoCapture<Recorder>? = null
    internal var imageAnalysis: ImageAnalysis? = null
    internal var camera: Camera? = null
    private var boundOrientation: DeviceOrientation? = null

    /** Motion Snapshot glue: rolling rings, capture engine, audio reader (docs/motion_snapshot.md). */
    internal val motion = MotionSession(
        shouldMirror = { shouldMirrorOutput() },
        filters = { _attributes.value.cameraFilters },
    )

    /** Physical lenses per position (`cameraId` + relative focal length), widest first. */
    private var lensesByPosition: Map<CameraPosition, List<Lens>> = emptyMap()
    private var defaultLensIds: Map<CameraPosition, String> = emptyMap()

    /** Lens currently bound; `null` until the first bind or after a position change. */
    private var boundLensId: String? = null

    /** Latest completed CaptureResult (ISO/exposure); snapshotted per shutter in [shotMeta]. */
    private val lastShotResult = AtomicReference<CaptureResult?>(null)

    internal val controls = Camera2Controls()

    /** Newest session CaptureResult; [shotMeta] snapshots it at shutter time. */
    private val shotResultCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult,
        ) {
            lastShotResult.set(result)
        }
    }

    internal val executor: ExecutorService = Executors.newSingleThreadExecutor()

    /** Monotonic id of the newest photo capture; a late enhance result cannot replace it. */
    internal val photoGeneration = AtomicInteger(0)

    /** Initial config applies once per ViewModel instance, not on every Activity recreation. */
    private var configured = false
    internal val gallery: GalleryManager = GalleryManager(
        scope = viewModelScope,
        contextProvider = { context },
        isRecording = { _attributes.value.isRecording },
        openSession = { cancel() },
        resumeSession = { resumeSession() },
    )
    internal val scope = viewModelScope
    internal var recording: androidx.camera.video.Recording? = null
    internal var tickerJob: Job? = null

    /** In-flight bind. Cancelled by [cancel] and before a new [setup], so late binds cannot steal the provider. */
    private var setupJob: Job? = null

    /** Invalidates a setup that resumed after [cancel] or a newer [setup]. */
    private val bindGeneration = AtomicInteger(0)

    /** Identifies the current clip so a late Finalize from an older clip cannot clear a newer one. */
    internal var recordingGeneration: Int = 0

    private var stateObserver: androidx.lifecycle.Observer<CameraState>? = null

    /** The camera whose [CameraState] the observer is registered on; `camera` changes on rebuild. */
    private var observedCamera: Camera? = null

    val isSessionRunning: Boolean get() = provider != null && camera != null

    /** iOS `hasFlash`: the bound lens has a flash unit (kept in state so the top bar is reactive). */
    val hasFlash: Boolean get() = _attributes.value.isFlashAvailable

    /** iOS `hasLight`: CameraX models torch availability through the flash unit. */
    val hasLight: Boolean get() = hasFlash

    /** iOS `isOrientationLocked` */
    val isOrientationLocked: Boolean
        get() = _attributes.value.orientationLocked || _attributes.value.userBlockedScreenRotation

    // ------------------------------------------------------------------ setup

    /** Binds CameraX use cases. Requires CAMERA permission already granted by the UI. */
    fun setup(context: Context, lifecycleOwner: LifecycleOwner) {
        if (!hasPermission(context, android.Manifest.permission.CAMERA)) {
            updateError(MCameraError.CAMERA_PERMISSIONS_NOT_GRANTED)
            return
        }
        this.context = context.applicationContext
        this.lifecycleOwner = lifecycleOwner
        setupJob?.cancel()
        val generation = bindGeneration.incrementAndGet()
        setupJob = viewModelScope.launch {
            val provider = try {
                awaitProvider(context)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (isActive && generation == bindGeneration.get()) {
                    updateError(MCameraError.CANNOT_SETUP_CAMERA)
                }
                return@launch
            }
            if (!isActive || generation != bindGeneration.get()) return@launch
            this@CameraManager.provider = provider
            collectLenses(provider)
            refreshZoomPresets()
            if (!isActive || generation != bindGeneration.get()) return@launch
            if (!bindUseCases(provider, lifecycleOwner)) return@launch
            updateError(null)
            update { copy(isSessionRunning = true) }
            controls.attachTo(camera)
        }
    }

    fun cancel() {
        setupJob?.cancel()
        setupJob = null
        bindGeneration.incrementAndGet()
        detachCameraStateObserver()
        stopRecordingIfRunning()
        motion.stopAll()?.let { handoffMotionEncode(it) }
        val provider = provider ?: return
        runCatching { provider.unbindAll() }
        this.provider = null
        this.camera = null
        this.imageCapture = null
        this.videoCapture = null
        this.imageAnalysis = null
        update { copy(isSessionRunning = false, isRecording = false, recordingTimeSeconds = 0, isCapturing = false) }
    }

    /** Cancels the session and waits for an in-flight bind to finish unwinding. */
    suspend fun cancelAndJoin() {
        val job = setupJob
        cancel()
        job?.join()
    }

    internal fun configureGallery(
        source: GalleryMediaSource?,
        allowShare: Boolean = true,
        allowDelete: Boolean = true,
        requestPermissionOnOpen: Boolean = true,
    ) {
        gallery.configure(source, allowShare, allowDelete, requestPermissionOnOpen)
    }

    /** Re-binds the camera after the gallery closes, restoring attributes untouched by the gallery. */
    internal fun resumeSession() {
        // Dual owns its own session: a single-camera rebind here would fight the live dual engine.
        if (_attributes.value.outputType == CameraOutputType.DUAL) return
        val context = context ?: return
        val owner = lifecycleOwner ?: return
        viewModelScope.launch { setup(context, owner) }
    }

    override fun onCleared() {
        cancel()
        motion.release()
        motionChannel.close()
        while (true) {
            val delivery = motionChannel.tryReceive().getOrNull() ?: break
            if (delivery is MotionDelivery.Photo) {
                delivery.bitmap.takeIf { !it.isRecycled }?.recycle()
            }
        }
        executor.shutdown()
        super.onCleared()
    }

    /** Attaches the PreviewView hosting the live surface; re-attaches after recomposition. */
    fun attachPreviewView(view: PreviewView?) {
        previewView = view
        preview?.setSurfaceProvider(view?.surfaceProvider)
    }

    // ------------------------------------------------------------- use cases

    /** Returns false when the bind failed; the caller must not report a running session then. */
    private fun bindUseCases(provider: ProcessCameraProvider, owner: LifecycleOwner): Boolean {
        val state = _attributes.value
        if (context == null) return false

        // A rebind freezes any in-flight Motion Snapshot capture for post-rebind encoding
        // (docs §5); anything not freezable aborts to the plain-photo path.
        motion.finishInFlight()?.let { handoffMotionEncode(it) }

        val motionBind = state.outputType == CameraOutputType.PHOTO && state.isMotionEnabled
        // VideoCapture binds only in Video mode: in Photo mode its 16:9 stream changes the HAL
        // pipeline FOV (preview looks zoomed) and shrinks still JPEGs to 640x480 on some phones.
        val videoBind = state.outputType == CameraOutputType.VIDEO
        val useCasesReady = preview != null && imageCapture != null && videoCapture != null
        val retainRecording = canRetainRecording(recording != null, useCasesReady)

        // Detach before unbindAll(): the old camera emits CLOSED on unbind, which would otherwise
        // stop the clip we are trying to keep alive.
        detachCameraStateObserver()
        provider.unbindAll()

        if (!retainRecording) {
            // ResolutionSelector is immutable after build: rebuild the preview when Photo↔Video
            // flips the requested aspect so Video's 16:9 stream matches the recorded frame.
            if (preview == null || previewIsWide != videoBind) {
                preview = Preview.Builder()
                    .setResolutionSelector(ResolutionSelectors.previewResolutionSelector(videoBind))
                    .build()
                previewIsWide = videoBind
            }
            preview?.also {
                it.setSurfaceProvider(previewView?.surfaceProvider)
            }

            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setResolutionSelector(ResolutionSelectors.imageResolutionSelector(state.resolution))
                .setTargetRotation(previewView?.display?.rotation ?: 0)
                .apply {
                    // Feeds lastShotResult so takePicture() can snapshot ISO/exposure at shutter.
                    Camera2Interop.Extender<ImageCapture>(this)
                        .setSessionCaptureCallback(shotResultCallback)
                }
                .build()
                .also { it.flashMode = flashModeFor(state.flashMode) }

            if (motionBind) {
                // Motion ON: analysis supplies the rolling frames; Video mode rebinds without it
                // via setOutputType/setMotionEnabled.
                imageAnalysis = ImageAnalysis.Builder()
                    .setResolutionSelector(ResolutionSelectors.analysisResolutionSelector())
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setTargetRotation(previewView?.display?.rotation ?: 0)
                    .apply {
                        // Motion VFR: AE may pick any fps in [14, 30] for the whole session.
                        Camera2Interop.Extender<ImageAnalysis>(this)
                            .setCaptureRequestOption(
                                CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                                Range(MOTION_FPS_MIN, MOTION_FPS_MAX),
                            )
                    }
                    .build()
            } else {
                imageAnalysis = null
            }

            videoCapture = if (videoBind) {
                VideoCapture.withOutput(
                    Recorder.Builder()
                        .setQualitySelector(QualitySelector.from(Quality.HIGHEST))
                        .build()
                )
            } else {
                null
            }
        }

        // The retain path reuses the live Preview + VideoCapture so the persistent recording keeps
        // writing into the same output file; only the lens selector changes.
        val previewUseCase = preview ?: return false
        val imageCaptureUseCase = imageCapture ?: return false
        previewUseCase.setSurfaceProvider(previewView?.surfaceProvider)

        val selector = CameraSelectors.forPosition(state.cameraPosition, state.zoomLensId)
        val useCases = buildList {
            add(previewUseCase)
            add(imageCaptureUseCase)
            if (motionBind) add(imageAnalysis ?: return false)
            if (videoBind || retainRecording) add(videoCapture ?: return false)
        }
        camera = try {
            provider.bindToLifecycle(owner, selector, *useCases.toTypedArray())
        } catch (e: SecurityException) {
            updateError(MCameraError.CAMERA_PERMISSIONS_NOT_GRANTED)
            return false
        } catch (e: Exception) {
            updateError(MCameraError.CANNOT_SETUP_CAMERA)
            return false
        }
        Log.i(
            TAG,
            "preview bound as ${state.outputType}: " +
                previewUseCase.resolutionInfo?.resolution +
                (videoCapture?.resolutionInfo?.let { ", video $it" } ?: ""),
        )
        if (motionBind) {
            val realtime = motion.timestampSourceRealtime(camera)
            motion.bindClock(camera, realtime)
            val analysis = imageAnalysis
            if (analysis != null) motion.attachAnalysis(analysis)
            context?.let { motion.startAudio(it) }
        } else {
            // Motion off / Video / Dual: stop audio and drop stale rolling frames + PCM.
            motion.stopAll()?.let { handoffMotionEncode(it) }
        }
        boundOrientation = state.deviceOrientation
        boundLensId = state.zoomLensId ?: defaultLensIds[state.cameraPosition]
        val flashAvailable = runCatching { camera?.cameraInfo?.hasFlashUnit() == true }
            .getOrDefault(false)
        update { copy(isFlashAvailable = flashAvailable) }
        observeCameraState(owner)
        applyCamera2Settings()
        return true
    }

    /** iOS `AVCaptureSessionWasInterrupted`: torch off and recording reset when the camera closes. */
    private fun observeCameraState(owner: LifecycleOwner) {
        detachCameraStateObserver()
        val camera = camera ?: return
        // A freshly bound camera reports CLOSED until it opens. Treating that initial value as an
        // interruption closed the persistent recording while the new lens was configuring its
        // encoder, which made CameraX's Recorder assert ("onConfigured() in a STOPPING state").
        // Only a camera that has actually been open and then closed is an interruption.
        var hasOpened = false
        val observer = androidx.lifecycle.Observer<CameraState> { cameraState ->
            if (cameraState.type != CameraState.Type.CLOSED) {
                hasOpened = true
                return@Observer
            }
            if (!hasOpened) return@Observer
            hasOpened = false
            stopRecordingIfRunning()
            runCatching { camera.cameraControl.enableTorch(false) }
            update { copy(lightMode = CameraLightMode.OFF) }
        }
        stateObserver = observer
        observedCamera = camera
        runCatching { camera.cameraInfo.cameraState.observe(owner, observer) }
    }

    /** Removes the observer from the camera it was actually attached to (which may be the old one). */
    private fun detachCameraStateObserver() {
        val observer = stateObserver
        val observed = observedCamera
        stateObserver = null
        observedCamera = null
        if (observer == null || observed == null) return
        runCatching { observed.cameraInfo.cameraState.removeObserver(observer) }
    }

    private fun applyCamera2Settings() {
        controls.attachTo(camera)
        controls.apply(_attributes.value)
    }

    private fun rebind(): Boolean {
        val owner = lifecycleOwner ?: return false
        val provider = provider ?: return false
        return bindUseCases(provider, owner)
    }

    // ------------------------------------------------------------- setters

    fun setOutputType(outputType: CameraOutputType) {
        if (outputType == _attributes.value.outputType) return
        if (outputType == CameraOutputType.VIDEO) {
            clearCapturedMedia()
            // Audio denial only matters once the user asks for a video; over the photo screen it
            // would read as a fatal camera failure.
            val context = context
            if (attributes.value.isAudioSourceAvailable && context != null &&
                !hasPermission(context, android.Manifest.permission.RECORD_AUDIO)
            ) {
                updateError(MCameraError.MICROPHONE_PERMISSIONS_NOT_GRANTED)
            }
        }
        // Motion Snapshot is Photo-mode only: leaving Photo forces it off and rebinds so the
        // analysis stream is released (docs §1).
        val dropMotion = outputType != CameraOutputType.PHOTO && _attributes.value.isMotionEnabled
        // VideoCapture is bound only in Video mode, so crossing that boundary needs a rebind.
        val videoChanged = (_attributes.value.outputType == CameraOutputType.VIDEO) !=
            (outputType == CameraOutputType.VIDEO)
        val wasDual = _attributes.value.outputType == CameraOutputType.DUAL
        update {
            copy(
                outputType = outputType,
                isMotionEnabled = if (outputType == CameraOutputType.PHOTO) this.isMotionEnabled else false,
            )
        }
        // Entering or leaving Dual is owned by MCamera's sequential hand-off: never rebind a
        // single-camera session here while the dual engine is releasing or binding.
        if (outputType != CameraOutputType.DUAL && !wasDual && (dropMotion || videoChanged)) rebind()
    }

    /** Motion Snapshot toggle (docs/motion_snapshot.md); only meaningful in Photo mode. */
    fun setMotionEnabled(enabled: Boolean) {
        val state = _attributes.value
        if (state.isMotionEnabled == enabled) return
        if (enabled && state.outputType != CameraOutputType.PHOTO) return
        update { copy(isMotionEnabled = enabled) }
        rebind()
    }

    /**
     * ISO/exposure/lens snapshot for the shutter moment: the last completed CaptureResult plus
     * the zoom factor as it stands when [takePicture] is invoked, never a later preview frame.
     * A missing result (first shot after bind) falls back to the mid ISO band.
     */
    internal fun shotMeta(): ShotMeta {
        val result = lastShotResult.get()
        val iso = result?.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0
        return ShotMeta(
            iso = if (iso > 0) iso else ShotMeta.FALLBACK_ISO,
            exposureNs = result?.get(CaptureResult.SENSOR_EXPOSURE_TIME),
            lens = ShotMeta.classifyLens(_attributes.value.zoomFactor),
            isFront = _attributes.value.cameraPosition == CameraPosition.FRONT,
        )
    }

    /** Flips the lens; during a recording the persistent clip is retained instead of being split. */
    fun setCameraPosition() {
        if (_attributes.value.isFlipping) return
        viewModelScope.launch {
            update { copy(isFlipping = true) }
            val previousState = _attributes.value
            val previousPosition = previousState.cameraPosition
            val previousBoundLensId = boundLensId
            // Lens ids belong to a position, so the zoom selection is dropped before rebinding.
            boundLensId = null
            update { copy(cameraPosition = previousPosition.next(), zoomFactor = 1f, zoomLensId = null) }
            refreshZoomPresets()
            // FR-008: if the new lens cannot be bound, fall back to the lens we came from.
            if (!rebind()) {
                boundLensId = previousBoundLensId
                update {
                    copy(
                        cameraPosition = previousPosition,
                        zoomFactor = previousState.zoomFactor,
                        zoomLensId = previousState.zoomLensId,
                    )
                }
                refreshZoomPresets()
                if (rebind()) updateError(null)
            }
            delay(FLIP_ANIMATION_DURATION_MS)
            update { copy(isFlipping = false) }
        }
    }

    /** Pinch path: same semantics as tapping/sliding a preset. */
    fun setCameraZoomFactor(factor: Float) = setZoomFactor(factor)

    private var zoomJob: Job? = null

    /**
     * Applies an absolute zoom factor expressed against the main lens (`1f` = main lens, `0.5f` =
     * ultra-wide). A factor that maps to another physical lens rebinds that lens; anything else is
     * a digital ratio on the lens already bound.
     */
    fun setZoomFactor(factor: Float) {
        val state = _attributes.value
        val target = clampZoom(factor)
        val lens = chooseLens(state.cameraPosition, target)

        // Rebinding mid-recording would interrupt the encoder, so the clip keeps its lens and only
        // its digital ratio moves — unless the rebind itself can retain the recording (VideoCapture
        // still bound), in which case the lens switch goes through (0.5x while recording).
        val useCasesReady = preview != null && imageCapture != null && videoCapture != null
        val retainRecording = canRetainRecording(recording != null, useCasesReady)
        if (lens != null && lens.id != boundLensId && (retainRecording || !state.isRecording)) {
            val previousLensId = boundLensId
            val previousFactor = state.zoomFactor
            boundLensId = lens.id
            update { copy(zoomLensId = lens.id) }
            if (!rebind()) {
                boundLensId = previousLensId
                update { copy(zoomLensId = previousLensId, zoomFactor = previousFactor) }
                if (rebind()) updateError(null)
                return
            }
        }

        update { copy(zoomFactor = target) }
        animateZoomTo(zoomRatioFor(target))
    }

    /**
     * Zoom while the pinch is still down: the ratio moves immediately and the lens switch is left
     * to [setZoomFactor], which runs once when the gesture ends. Rebinding and restarting the ramp
     * on every pointer event tears the session down faster than the gesture can be read.
     */
    fun liveZoom(factor: Float) {
        val target = clampZoom(factor)
        zoomJob?.cancel()
        update { copy(zoomFactor = target) }
        runCatching { camera?.cameraControl?.setZoomRatio(zoomRatioFor(target)) }
    }

    private fun clampZoom(factor: Float): Float {
        val presets = _attributes.value.zoomPresets.ifEmpty { listOf(1f) }
        return factor.coerceIn(ZoomPresets.minFactor(presets), CameraClamps.MAX_ZOOM)
    }

    private fun zoomRatioFor(target: Float): Float {
        val lensFactor = lensFactorFor(_attributes.value.cameraPosition, boundLensId)
        val zoom = runCatching { camera?.cameraInfo?.zoomState?.value }.getOrNull()
        val minZoom = zoom?.minZoomRatio ?: 1f
        val maxZoom = zoom?.maxZoomRatio ?: CameraClamps.MAX_ZOOM
        return CameraClamps.zoom(target / lensFactor, minZoom, maxZoom)
    }

    /**
     * CameraX has no zoom animation, so the ratio is stepped over ~250 ms. Each new request cancels
     * the previous ramp, which also makes slider drags follow the finger smoothly.
     */
    private fun animateZoomTo(ratio: Float) {
        zoomJob?.cancel()
        val camera = camera ?: return
        zoomJob = viewModelScope.launch {
            val start = runCatching { camera.cameraInfo.zoomState.value?.zoomRatio }.getOrNull()
            if (start == null || abs(start - ratio) < ZOOM_ANIMATION_MIN_DELTA) {
                runCatching { camera.cameraControl.setZoomRatio(ratio) }
                return@launch
            }
            for (step in 1..ZOOM_ANIMATION_STEPS) {
                val t = step.toFloat() / ZOOM_ANIMATION_STEPS
                val eased = t * t * (3f - 2f * t)
                runCatching { camera.cameraControl.setZoomRatio(start + (ratio - start) * eased) }
                if (step < ZOOM_ANIMATION_STEPS) delay(ZOOM_ANIMATION_STEP_MS)
            }
        }
    }

    // ------------------------------------------------------------- lenses

    /**
     * Enumerates the physical lenses of each position once per session. `DEFAULT_BACK_CAMERA`
     * always resolves to the main lens, so presets below 1x need the per-lens focal lengths and
     * `cameraId`s rather than a facing-only selector.
     */
    private fun collectLenses(provider: ProcessCameraProvider) {
        val infos = runCatching { provider.availableCameraInfos }.getOrDefault(emptyList())
        val byPosition = mutableMapOf<CameraPosition, List<Lens>>()
        val defaults = mutableMapOf<CameraPosition, String>()

        for (position in CameraPosition.values()) {
            val facing = if (position == CameraPosition.BACK) {
                CameraCharacteristics.LENS_FACING_BACK
            } else {
                CameraCharacteristics.LENS_FACING_FRONT
            }
            val lenses = infos.mapNotNull { info ->
                val cameraInfo = runCatching { Camera2CameraInfo.from(info) }.getOrNull() ?: return@mapNotNull null
                val lensFacing = runCatching {
                    cameraInfo.getCameraCharacteristic(CameraCharacteristics.LENS_FACING)
                }.getOrNull()
                if (lensFacing != facing) return@mapNotNull null
                val focal = runCatching {
                    cameraInfo.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                        ?.firstOrNull()
                }.getOrNull() ?: return@mapNotNull null
                // Depth/mono auxiliaries share the facing flag but cannot take a photo; treating
                // one as a zoom preset would bind a sensor with a gray preview.
                if (!supportsPhotoCapture(cameraInfo)) return@mapNotNull null
                Lens(id = cameraInfo.cameraId, focalLength = focal)
            }.sortedBy { it.focalLength }
            if (lenses.isEmpty()) continue

            val defaultId = runCatching {
                CameraSelectors.forPosition(position).filter(infos).firstOrNull()
                    ?.let { Camera2CameraInfo.from(it).cameraId }
            }.getOrNull()
            val baseFocal = lenses.firstOrNull { it.id == defaultId }?.focalLength
                ?: lenses.maxOf { it.focalLength }
            val normalized = lenses.map {
                it.copy(relativeFactor = ZoomPresets.normalize(it.focalLength / baseFocal))
            }
            // Near-identical lenses collapse onto one entry, keeping the default lens.
            val ordered = listOfNotNull(normalized.firstOrNull { it.id == defaultId }) +
                normalized.filter { it.id != defaultId }
            val kept = mutableListOf<Lens>()
            for (lens in ordered) {
                if (kept.none { abs(it.relativeFactor - lens.relativeFactor) < 0.05f }) kept += lens
            }
            byPosition[position] = kept
            defaultId?.let { defaults[position] = it }
        }

        lensesByPosition = byPosition
        defaultLensIds = defaults
    }

    /** A lens is only offered as a preset when it can actually produce a full-size JPEG. */
    private fun supportsPhotoCapture(cameraInfo: Camera2CameraInfo): Boolean {
        val sizes = runCatching {
            cameraInfo.getCameraCharacteristic(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?.getOutputSizes(ImageFormat.JPEG)
                ?.toList()
        }.getOrNull() ?: return false
        return sizes.any { it.width.toLong() * it.height >= MIN_LENS_PIXELS }
    }

    private fun refreshZoomPresets() {
        val state = _attributes.value
        val factors = lensesByPosition[state.cameraPosition].orEmpty().map { it.relativeFactor }
        update { copy(zoomPresets = ZoomPresets.build(factors, CameraClamps.MAX_ZOOM)) }
    }

    /**
     * Closest lens to [target], so `0.5x` really binds the ultra-wide and `1x` really goes back to
     * the main lens. (A `<= target` rule sent `1x` to the 0.76x secondary lens, which has no flash
     * unit and silently removed the top-bar flash and torch controls.)
     */
    private fun chooseLens(position: CameraPosition, target: Float): Lens? {
        val lenses = lensesByPosition[position].orEmpty()
        if (lenses.isEmpty()) return null
        return lenses.minByOrNull { abs(it.relativeFactor - target) }
    }

    private fun lensFactorFor(position: CameraPosition, lensId: String?): Float =
        lensesByPosition[position]?.firstOrNull { it.id == lensId }?.relativeFactor ?: 1f

    @SuppressLint("MissingPermission")
    fun setFlashMode(flashMode: CameraFlashMode) {
        update { copy(flashMode = flashMode) }
        imageCapture?.flashMode = flashModeFor(flashMode)
    }

    @SuppressLint("MissingPermission")
    fun setLightMode() {
        if (_attributes.value.isFlipping) return
        val camera = camera ?: return
        val hasUnit = controls.hasFlashUnit()
        if (!hasUnit) return
        val enable = _attributes.value.lightMode != CameraLightMode.ON
        runCatching { camera.cameraControl.enableTorch(enable) }
        update { copy(lightMode = if (enable) CameraLightMode.ON else CameraLightMode.OFF) }
    }

    fun setGridVisibility(visible: Boolean) {
        update { copy(isGridVisible = visible) }
    }

    fun setMirrorOutput(mirrorOutput: Boolean) {
        if (_attributes.value.isFlipping) return
        update { copy(mirrorOutput = mirrorOutput) }
    }

    fun setCameraFilters(filters: List<CameraFilter>) {
        update { copy(cameraFilters = filters) }
    }

    fun setResolution(resolution: CameraResolution) {
        if (resolution == _attributes.value.resolution) return
        update { copy(resolution = resolution) }
        rebind()
    }

    fun setFrameRate(frameRate: Int) {
        // Keep the stored rate inside a range the device actually advertises. Without a device
        // range (no camera yet) fall back to the generic bounds.
        val chosen = CameraClamps.fpsRange(frameRate, controls.availableFpsRanges())
        val clamped = if (chosen != null) {
            frameRate.coerceIn(chosen.start, chosen.endInclusive)
        } else {
            CameraClamps.frameRate(frameRate, MIN_FRAME_RATE, MAX_FRAME_RATE)
        }
        update { copy(frameRate = clamped) }
        applyCamera2Settings()
    }

    fun setExposure(exposure: CameraExposure) {
        val state = _attributes.value
        val targetBias = CameraClamps.exposureTargetBias(
            exposure.targetBias,
            controls.minExposureBias(),
            controls.maxExposureBias(),
        )
        val duration = CameraClamps.exposureDuration(
            exposure.durationSeconds,
            controls.minExposureSeconds(),
            controls.maxExposureSeconds(),
        )
        val iso = CameraClamps.iso(exposure.iso, controls.minIso(), controls.maxIso())
        update { copy(cameraExposure = exposure.copy(targetBias = targetBias, durationSeconds = duration, iso = iso)) }
        applyCamera2Settings()
    }

    fun setDeviceOrientation(orientation: DeviceOrientation) {
        if (boundOrientation == orientation) return
        update { copy(deviceOrientation = orientation) }
        boundOrientation = orientation
        val rotation = ResolutionSelectors.surfaceRotation(orientation)
        runCatching { imageCapture?.setTargetRotation(rotation) }
        runCatching { videoCapture?.setTargetRotation(rotation) }
        runCatching { imageAnalysis?.setTargetRotation(rotation) }
    }

    /** iOS `setCameraFocus(at:)`: focus + exposure point of interest from a preview tap. */
    fun setCameraFocus(x: Float, y: Float) {
        if (_attributes.value.isFlipping) return
        val camera = camera ?: return
        val previewView = previewView ?: return
        val point = previewView.meteringPointFactory.createPoint(x, y)
        val action = androidx.camera.core.FocusMeteringAction.Builder(point).build()
        runCatching { camera.cameraControl.startFocusAndMetering(action) }
    }

    /**
     * Applies the fluent initial configuration once per ViewModel instance. Activity recreation
     * calls this again with a fresh config; live state (mode, zoom, flash, motion, grid, filters)
     * must not be overwritten.
     */
    internal fun configure(initial: CameraManagerAttributes) {
        if (configured) return
        configured = true
        _attributes.update {
            initial.copy(
                capturedMedia = it.capturedMedia,
                error = it.error,
                isSessionRunning = it.isSessionRunning,
                isRecording = it.isRecording,
                recordingTimeSeconds = it.recordingTimeSeconds,
                isFlipping = it.isFlipping,
                isCapturing = it.isCapturing,
                capturePulse = it.capturePulse,
            )
        }
    }

    fun setCapturedMedia(media: MCameraMedia?) {
        if (media != null) updateError(null)
        update { copy(capturedMedia = media) }
    }

    fun clearCapturedMedia() {
        update { copy(capturedMedia = null) }
    }

    fun updateError(error: MCameraError?) {
        if (_attributes.value.error == error) return
        update { copy(error = error) }
    }

    // ------------------------------------------------------------ capture

    /** Mirrors iOS: `mirrored = mirrorOutput ? position != .front : position == .front` */
    fun shouldMirrorOutput(): Boolean {
        val state = _attributes.value
        return if (state.mirrorOutput) state.cameraPosition != CameraPosition.FRONT
        else state.cameraPosition == CameraPosition.FRONT
    }

    fun captureOutput() {
        when (_attributes.value.outputType) {
            CameraOutputType.PHOTO -> takePicture()
            CameraOutputType.VIDEO -> toggleRecording()
            // DUAL is driven by DualPhotoManager; this manager is unbound in that mode.
            CameraOutputType.DUAL -> Unit
        }
    }

    private fun flashModeFor(flashMode: CameraFlashMode): Int = when (flashMode) {
        CameraFlashMode.OFF -> ImageCapture.FLASH_MODE_OFF
        CameraFlashMode.ON -> ImageCapture.FLASH_MODE_ON
        CameraFlashMode.AUTO -> ImageCapture.FLASH_MODE_AUTO
    }

    // -------------------------------------------------------------- helpers

    internal fun update(transform: CameraManagerAttributes.() -> CameraManagerAttributes) {
        _attributes.update { it.transform() }
    }

    private fun hasPermission(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private suspend fun awaitProvider(context: Context): ProcessCameraProvider =
        suspendCancellableCoroutine { continuation ->
            val future = ProcessCameraProvider.getInstance(context)
            future.addListener(
                { runCatching { continuation.resume(future.get()) }.onFailure { continuation.resumeWithException(it) } },
                ContextCompat.getMainExecutor(context),
            )
        }

    companion object {
        private const val TAG = "CameraManager"
        const val FLIP_ANIMATION_DURATION_MS = 470L
        const val MIN_FRAME_RATE = 5
        const val MAX_FRAME_RATE = 240
        const val RECORDING_FINALIZE_DELAY_MS = 300L

        /** Motion VFR AE range: up to 30 fps in good light, down to 14 fps in low light. */
        private const val MOTION_FPS_MIN = 14
        private const val MOTION_FPS_MAX = 30

        /** 1080p in pixels: the floor a lens must reach to be a usable zoom preset. */
        private const val MIN_LENS_PIXELS = 1920L * 1080L

        /** Zoom ramp: 18 steps of 14 ms ≈ 250 ms, with smoothstep easing. */
        private const val ZOOM_ANIMATION_STEPS = 18
        private const val ZOOM_ANIMATION_STEP_MS = 14L
        private const val ZOOM_ANIMATION_MIN_DELTA = 0.01f
    }
}
