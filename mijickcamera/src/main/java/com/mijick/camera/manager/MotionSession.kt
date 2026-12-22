package com.mijick.camera.manager

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Bitmap.CompressFormat
import android.hardware.camera2.CameraCharacteristics
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.core.Camera
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.mijick.camera.core.CameraFilter
import com.mijick.camera.motion.AudioAnchor
import com.mijick.camera.motion.AudioAnchors
import com.mijick.camera.motion.AudioConfidence
import com.mijick.camera.motion.ClockDriftProbe
import com.mijick.camera.motion.MotionCaptureEngine
import com.mijick.camera.motion.MotionFrame
import com.mijick.camera.motion.MotionPending
import com.mijick.camera.motion.PcmChunk
import com.mijick.camera.motion.RollingFrameBuffer
import com.mijick.camera.motion.SessionClockMapper
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * CameraX/Android glue for Motion Snapshot (`docs/motion_snapshot.md` §3, Phase 3).
 *
 * Owns the rolling buffer, the capture engine and the audio recorder. Engine calls are
 * serialized on [lock] (the engine itself is not thread-safe): the analyzer thread feeds
 * frames, the capture callback opens a capture, the poll loop drives the post-roll.
 * The analysis executor is separate from [CameraManager.executor] so a frame compress
 * can never delay the ImageCapture callback behind it.
 */
internal class MotionSession(
    private val shouldMirror: () -> Boolean,
    private val filters: () -> List<CameraFilter>,
) {

    private val buffer = RollingFrameBuffer()
    private val lock = Any()

    private var mapper = SessionClockMapper(realtimeSource = true)
    private var engine = MotionCaptureEngine(buffer, mapper)
    private var probe = ClockDriftProbe()
    private var lastRawTsNs = Long.MIN_VALUE
    private var lastNanoNs = Long.MIN_VALUE
    private var driftLogged = false

    /** `capture_<millis>` of the in-flight capture; null when none. */
    private var activeBaseName: String? = null

    /** BaseNames frozen off to the encode scope; the owning poll loop must not drop them. */
    private val handedOffBaseNames = mutableSetOf<String>()

    private val analysisExecutor = Executors.newSingleThreadExecutor()

    /** Reused across frames on the single analysis thread; reset before every compress. */
    private val jpegOut = ByteArrayOutputStream(JPEG_HINT_BYTES)

    private var audioThread: Thread? = null
    private var audioRecord: AudioRecord? = null
    private val audioRunning = AtomicBoolean(false)
    private var audioSessionSeq = 0

    @Volatile
    private var audioSession = 0

    // ------------------------------------------------------------------ clock

    /** P1: re-measure the bind offset and rebuild the engine on every bind. */
    fun bindClock(camera: Camera?, realtimeSource: Boolean) {
        // Stop audio before clearing the shared buffer so no reader writes into the new session.
        stopAudio()
        synchronized(lock) {
            engine.cancel()
            buffer.reset()
            activeBaseName = null
            mapper = SessionClockMapper(realtimeSource)
            mapper.bind(SystemClock.elapsedRealtimeNanos() - System.nanoTime())
            engine = MotionCaptureEngine(buffer, mapper)
            probe = ClockDriftProbe()
            lastRawTsNs = Long.MIN_VALUE
            lastNanoNs = Long.MIN_VALUE
            driftLogged = false
        }
    }

    fun timestampSourceRealtime(camera: Camera?): Boolean = runCatching {
        val info = camera ?: return true
        Camera2CameraInfo.from(info.cameraInfo)
            .getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE) ==
            CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
    }.getOrDefault(true)

    // ---------------------------------------------------------------- capture

    fun beginCapture(nowWallNs: Long): Int? {
        synchronized(lock) {
            val generation = engine.beginCapture(nowWallNs) ?: return null
            activeBaseName = "capture_${System.currentTimeMillis()}"
            return generation
        }
    }

    fun onJpeg(generation: Int, rawAnchorNs: Long, nowWallNs: Long): Boolean =
        synchronized(lock) { engine.onJpegArrived(generation, rawAnchorNs, nowWallNs) }

    fun poll(generation: Int, nowWallNs: Long): MotionCaptureEngine.Result =
        synchronized(lock) { engine.poll(generation, nowWallNs) }

    fun cancelCapture() {
        synchronized(lock) {
            engine.cancel()
            activeBaseName = null
        }
    }

    /**
     * Lifecycle teardown (rebind/gallery/mode): freezes the post-roll with the frames buffered
     * so far and returns it with its baseName for the caller to encode after this session is
     * gone. Null when nothing is freezable — the engine is then cancelled so a late JPEG still
     * takes the plain-photo path (docs §5).
     */
    fun finishInFlight(): Pair<MotionPending, String>? {
        synchronized(lock) {
            val pending = engine.finishNow(engine.generation)
            val baseName = activeBaseName
            engine.cancel()
            activeBaseName = null
            if (pending == null) return null
            val name = baseName ?: "capture_${System.currentTimeMillis()}"
            handedOffBaseNames += name
            return pending to name
        }
    }

    /**
     * True when [baseName]'s sidecar was handed to the encode scope (not aborted), so the
     * exiting poll loop must keep it in the pending set until the encode settles.
     */
    fun consumeHandoff(baseName: String): Boolean = synchronized(lock) {
        handedOffBaseNames.remove(baseName)
    }

    fun baseName(generation: Int): String? = synchronized(lock) {
        if (engine.generation == generation) activeBaseName else null
    }

    // ---------------------------------------------------------------- analysis

    fun attachAnalysis(analysis: ImageAnalysis) {
        analysis.setAnalyzer(analysisExecutor, ::onAnalysisFrame)
    }

    private fun onAnalysisFrame(image: ImageProxy) {
        val rawTsNs = image.imageInfo.timestamp
        val nowNanoNs = System.nanoTime()
        val mapper = this.mapper
        val sessionNs = mapper.cameraToSession(rawTsNs)

        if (lastRawTsNs != Long.MIN_VALUE && probe.add(rawTsNs - lastRawTsNs, nowNanoNs - lastNanoNs) && !driftLogged) {
            driftLogged = true
            Log.w(TAG, "motion clock drift exceeds probe budget; UNKNOWN camera timestamps untrusted")
        }
        lastRawTsNs = rawTsNs
        lastNanoNs = nowNanoNs

        // Gate before any pixel work: frames the ring would reject cost nothing.
        if (!buffer.wouldAccept(sessionNs)) {
            image.close()
            return
        }
        val rotationDegrees = image.imageInfo.rotationDegrees
        val mirrored = shouldMirror()
        val bitmap = try {
            image.toBitmap()
        } finally {
            image.close()
        }
        val output = BitmapTransform.applyFilters(bitmap, filters())
        jpegOut.reset()
        output.compress(CompressFormat.JPEG, ANALYSIS_JPEG_QUALITY, jpegOut)
        if (output !== bitmap) output.recycle()
        bitmap.recycle()
        // Rotation/mirror ride along as metadata; the encoder applies them once per
        // captured frame instead of on every analysis frame (24 fps budget).
        buffer.insertFrame(
            MotionFrame(jpegOut.toByteArray(), sessionNs, rotationDegrees, mirrored),
        )
    }

    // ------------------------------------------------------------------- audio

    /** Starts the PCM ring reader; false when the mic is unavailable (capture stays video-only). */
    fun startAudio(context: Context): Boolean {
        if (audioRunning.get()) return true
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return false
        }
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL, ENCODING)
        if (minBuf <= 0) return false
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.DEFAULT,
                SAMPLE_RATE,
                CHANNEL,
                ENCODING,
                maxOf(minBuf, CHUNK_BYTES * 2),
            )
        } catch (_: SecurityException) {
            return false
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return false
        }
        val session = ++audioSessionSeq
        audioSession = session
        audioRecord = record
        audioRunning.set(true)
        audioThread = Thread({
            runAudioLoop(record, session)
        }, "motion-audio").apply {
            isDaemon = true
            start()
        }
        return true
    }

    fun stopAudio() {
        if (!audioRunning.getAndSet(false)) return
        runCatching { audioRecord?.stop() }
        val thread = audioThread
        audioThread = null
        audioRecord = null
        thread?.interrupt()
        if (thread != null && thread !== Thread.currentThread()) {
            // Wait for the reader to leave insertPcm before the buffer is reset.
            runCatching { thread.join(AUDIO_STOP_JOIN_MS) }
        }
    }

    private fun runAudioLoop(record: AudioRecord, session: Int) {
        try {
            record.startRecording()
        } catch (_: Throwable) {
            audioRunning.set(false)
            return
        }
        var framesRead = 0L
        var anchor: AudioAnchor? = null
        val startedAtNs = System.nanoTime()
        val chunk = ByteArray(CHUNK_BYTES)
        try {
            while (audioRunning.get() && !Thread.currentThread().isInterrupted) {
                val read = try {
                    record.read(chunk, 0, chunk.size)
                } catch (_: Throwable) {
                    break
                }
                if (read > 0) {
                    val ts = AudioTimestamp()
                    val status = runCatching { record.getTimestamp(ts, AudioTimestamp.TIMEBASE_MONOTONIC) }
                        .getOrDefault(-1)
                    val ok = status == 0 && ts.framePosition > 0
                    val mapped = if (ok) {
                        AudioAnchor(ts.framePosition, ts.nanoTime, SAMPLE_RATE, AudioConfidence.MAPPED)
                    } else if (anchor == null && System.nanoTime() - startedAtNs > ANCHOR_DEADLINE_NS) {
                        // P2 arrival fallback after the getTimestamp deadline; lower trust.
                        AudioAnchors.arrivalFallback(framesRead, System.nanoTime(), SAMPLE_RATE)
                    } else {
                        anchor
                    }
                    if (mapped != null) {
                        anchor = mapped
                        buffer.updateAudioAnchor(mapped)
                    }
                    buffer.insertPcm(PcmChunk(chunk.copyOf(read), framesRead))
                    framesRead += read / 2
                } else if (read < 0) {
                    break
                }
            }
        } finally {
            runCatching { record.stop() }
            runCatching { record.release() }
            if (audioSession == session) audioRunning.set(false)
        }
    }

    // ------------------------------------------------------------------ other

    /** Freezes an in-flight capture, then drops the rings. The frozen sidecar (if any) is
     *  returned for the caller to hand to the encode scope. */
    fun stopAll(): Pair<MotionPending, String>? {
        val frozen = finishInFlight()
        stopAudio()
        synchronized(lock) { buffer.reset() }
        return frozen
    }

    fun release() {
        stopAll()
        analysisExecutor.shutdown()
    }

    companion object {
        private const val TAG = "MotionSession"

        /** q70 at 720p ≈ 60–75 KB/frame → 84 frames (3.5 s × 24 fps) ≈ 6.3 MB < 7.5 MB ring. */
        private const val ANALYSIS_JPEG_QUALITY = 70
        private const val JPEG_HINT_BYTES = 96_000

        private const val SAMPLE_RATE = 48_000
        private const val CHANNEL = AudioFormat.CHANNEL_IN_MONO
        private const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
        private const val CHUNK_SAMPLES = 960 // 20 ms
        private const val CHUNK_BYTES = CHUNK_SAMPLES * 2
        private const val ANCHOR_DEADLINE_NS = 500_000_000L
        private const val AUDIO_STOP_JOIN_MS = 250L
    }
}
