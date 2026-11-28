package com.mijick.camera.manager

import android.content.Context
import android.content.pm.PackageManager
import androidx.annotation.OptIn
import androidx.camera.video.ExperimentalPersistentRecording
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import com.mijick.camera.core.MCameraMedia
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * Video recording port of `CameraManager+VideoOutput.swift`.
 * One output file per clip, audio gated on RECORD_AUDIO, timer on Start/Finalize,
 * media hand-off after the 300ms finalize delay.
 */
internal fun CameraManager.toggleRecording() {
    if (recording != null) stopRecording() else startRecording()
}

@OptIn(ExperimentalPersistentRecording::class)
internal fun CameraManager.startRecording() {
    val context = this.context ?: return
    val videoCapture = this.videoCapture ?: return

    // One file per clip: a fixed name would delete the previous clip while CameraX is still
    // finalizing it, losing it silently.
    val generation = ++recordingGeneration
    val file = File(context.cacheDir, "MijickCamera_$generation.mp4")
    val outputOptions = FileOutputOptions.Builder(file).build()

    val state = attributes.value
    val pending = videoCapture.output.prepareRecording(context, outputOptions)
    val withAudio = if (state.isAudioSourceAvailable && hasAudioPermission(context)) {
        pending.withAudioEnabled()
    } else {
        pending
    }

    // Always persistent: a lens flip unbinds the use cases, and a persistent recording survives that
    // unbind so the MP4 is never split or orphaned.
    val recordingRequest = withAudio.asPersistentRecording()

    val started = recordingRequest.start(executor) { event -> onVideoRecordEvent(generation, event) }
    recording = started
}

internal fun CameraManager.stopRecording() {
    recording?.stop()
    recording = null
    stopTicker()
    update { copy(isRecording = false) }
}

internal fun CameraManager.stopRecordingIfRunning() {
    if (recording == null) return
    recording?.close()
    recording = null
    stopTicker()
    update { copy(isRecording = false, recordingTimeSeconds = 0) }
}

private fun CameraManager.onVideoRecordEvent(generation: Int, event: VideoRecordEvent) {
    when (event) {
        is VideoRecordEvent.Start -> {
            update { copy(isRecording = true, recordingTimeSeconds = 0) }
            startTicker()
        }
        is VideoRecordEvent.Finalize -> {
            // CameraX can finalize without going through stopRecording() (for example an unbind
            // during a failed flip). Clear the handle so it never goes stale, but ignore a late
            // Finalize from an older clip.
            if (generation == recordingGeneration) {
                recording = null
                stopTicker()
                update { copy(isRecording = false) }
            }
            if (event.hasError()) return
            val uri = event.outputResults.outputUri
            if (uri == android.net.Uri.EMPTY) return
            // Same guard on the hand-off: a late Finalize must not replace a clip captured since.
            if (generation != recordingGeneration) return
            scope.launch {
                delay(CameraManager.RECORDING_FINALIZE_DELAY_MS)
                setCapturedMedia(MCameraMedia.of(uri))
            }
        }
        else -> Unit
    }
}

private fun CameraManager.startTicker() {
    tickerJob?.cancel()
    tickerJob = scope.launch {
        while (true) {
            delay(1_000)
            update { copy(recordingTimeSeconds = recordingTimeSeconds + 1) }
        }
    }
}

private fun CameraManager.stopTicker() {
    tickerJob?.cancel()
    tickerJob = null
}

private fun CameraManager.hasAudioPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED
