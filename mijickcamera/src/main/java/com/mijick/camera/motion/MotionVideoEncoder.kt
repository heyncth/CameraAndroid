package com.mijick.camera.motion

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.nio.ByteBuffer

/**
 * Motion Snapshot MP4 encoder (`docs/motion_snapshot.md` §P5/P6): encode-then-mux.
 *
 * Both codecs run to completion first and their samples + output formats (csd) are collected,
 * so the muxer starts only with tracks that actually succeeded — video-only when audio is
 * missing, never a muxer without video. Every failure deletes the temp file. Not thread-safe;
 * run on one background executor.
 */
class MotionVideoEncoder {

    private data class Sample(val isVideo: Boolean, val ptsUs: Long, val data: ByteArray)

    private data class EncodedTrack(
        val samples: List<Sample>,
        val format: MediaFormat,
        val lastPtsUs: Long,
    )

    sealed interface Result {
        data class Success(val file: File, val durationUs: Long) : Result
        data object Failed : Result
    }

    /**
     * Encodes [pending] into [outFile]. PTS origin is the earliest of the first video frame
     * and the first audio chunk, so both tracks start at ≥ 0 on one timeline.
     */
    fun encode(pending: MotionPending, outFile: File): Result {
        val startedMs = SystemClock.elapsedRealtime()
        val videoInput = pending.preFrames + pending.postFrames
        if (videoInput.isEmpty()) {
            outFile.delete()
            return Result.Failed
        }
        return try {
            val originNs = minOf(
                videoInput.first().timestampNs,
                pending.preAudio.firstOrNull()?.startSessionNs ?: Long.MAX_VALUE,
                pending.postAudio.firstOrNull()?.startSessionNs ?: Long.MAX_VALUE,
            )
            val orientationHint = orientationHintFor(videoInput.first())
            val videoTrack = encodeVideo(videoInput, originNs) ?: run {
                outFile.delete()
                return Result.Failed
            }
            val audioTrack = if (pending.videoOnly) {
                null
            } else {
                runCatching { encodeAudio(pending, originNs) }.getOrNull()
            }
            mux(outFile, videoTrack, audioTrack, orientationHint) ?: run {
                outFile.delete()
                return Result.Failed
            }
            val durationUs = verify(outFile, videoTrack.lastPtsUs)
            if (durationUs == null) {
                outFile.delete()
                return Result.Failed
            }
            Result.Success(outFile, durationUs)
        } catch (t: Throwable) {
            Log.w(TAG, "motion encode failed", t)
            outFile.delete()
            Result.Failed
        } finally {
            Log.d(
                TAG,
                "encode total=${SystemClock.elapsedRealtime() - startedMs}ms frames=${videoInput.size}",
            )
        }
    }

    /** MP4 orientation hint (clockwise degrees) from the first frame's sensor rotation. */
    private fun orientationHintFor(frame: MotionFrame): Int {
        val normalized = ((frame.rotationDegrees % 360) + 360) % 360
        return ((normalized + 45) / 90 * 90) % 360
    }

    // ------------------------------------------------------------------- video

    private fun encodeVideo(frames: List<MotionFrame>, originNs: Long): EncodedTrack? {
        val first = decode(frames.first().jpegBytes) ?: return null
        val width = first.width and 1.inv()
        val height = first.height and 1.inv()
        first.recycle()
        if (width <= 0 || height <= 0) return null

        val codec = createVideoCodec(width, height) ?: return null
        val colorFormat = COLOR_FORMAT
        val samples = mutableListOf<Sample>()
        var outputFormat: MediaFormat? = null
        var lastPts: Long? = null
        var inputDone = false
        var index = 0
        var aborted = false
        try {
            codec.start()
            val info = MediaCodec.BufferInfo()
            while (true) {
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (inIndex >= 0) {
                        if (index >= frames.size) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val frame = frames[index]
                            when (val pts = MotionPts.next(lastPts, (frame.timestampNs - originNs) / 1000)) {
                                MotionPts.Result.Abort -> {
                                    codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputDone = true
                                    aborted = true
                                }
                                is MotionPts.Result.Accept -> {
                                    val bitmap = decode(frame.jpegBytes)
                                    if (bitmap == null) {
                                        codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                        inputDone = true
                                        aborted = true
                                    } else {
                                        val prepared = mirrorIfNeeded(bitmap, frame)
                                        val yuv = bitmapToYuv(prepared, colorFormat, width, height)
                                        prepared.recycle()
                                        codec.getInputBuffer(inIndex)?.apply {
                                            clear()
                                            put(yuv)
                                        }
                                        codec.queueInputBuffer(inIndex, 0, yuv.size, pts.ptsUs, 0)
                                        lastPts = pts.ptsUs
                                        index++
                                    }
                                }
                            }
                        }
                    }
                }
                when (val outIndex = codec.dequeueOutputBuffer(info, TIMEOUT_US)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED ->
                        outputFormat = codec.outputFormat
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    else -> {
                        if (outIndex >= 0) {
                            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                                outputFormat = codec.outputFormat
                            } else if (info.size > 0 && outputFormat == null) {
                                outputFormat = codec.outputFormat
                            }
                            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                val out = codec.getOutputBuffer(outIndex)
                                val bytes = ByteArray(info.size)
                                out?.apply {
                                    position(info.offset)
                                    get(bytes)
                                }
                                samples += Sample(true, info.presentationTimeUs, bytes)
                            }
                            val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            codec.releaseOutputBuffer(outIndex, false)
                            if (eos) break
                        }
                    }
                }
            }
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
        if (aborted || samples.isEmpty() || outputFormat == null) return null
        return EncodedTrack(samples, outputFormat, lastPts ?: samples.last().ptsUs)
    }

    private fun createVideoCodec(width: Int, height: Int): MediaCodec? = runCatching {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, VIDEO_BITRATE)
            setInteger(MediaFormat.KEY_FRAME_RATE, FRAME_RATE)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_COLOR_FORMAT, COLOR_FORMAT)
        }
        MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
            configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
    }.onFailure { Log.w(TAG, "video codec unavailable", it) }.getOrNull()

    // ------------------------------------------------------------------- audio

    /**
     * PCM stream is sequential, so audio PTS advances by chunk duration — immune to
     * timestamp gaps. Returns null when there is nothing to encode.
     */
    private fun encodeAudio(pending: MotionPending, originNs: Long): EncodedTrack? {
        val chunks = pending.preAudio + pending.postAudio
        if (chunks.isEmpty()) return null
        val format = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            RollingFrameBuffer.DEFAULT_SAMPLE_RATE,
            1,
        ).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val samples = mutableListOf<Sample>()
        var outputFormat: MediaFormat? = null
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var index = 0
            var ptsUs = (chunks.first().startSessionNs - originNs).coerceAtLeast(0L) / 1000
            while (true) {
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (inIndex >= 0) {
                        if (index >= chunks.size) {
                            codec.queueInputBuffer(inIndex, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val data = chunks[index].data
                            codec.getInputBuffer(inIndex)?.apply {
                                clear()
                                put(data)
                            }
                            codec.queueInputBuffer(inIndex, 0, data.size, ptsUs, 0)
                            ptsUs += data.size.toLong() * 1_000_000L /
                                (2 * RollingFrameBuffer.DEFAULT_SAMPLE_RATE)
                            index++
                        }
                    }
                }
                when (val outIndex = codec.dequeueOutputBuffer(info, TIMEOUT_US)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> outputFormat = codec.outputFormat
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    else -> {
                        if (outIndex >= 0) {
                            if (outputFormat == null) outputFormat = codec.outputFormat
                            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                val out = codec.getOutputBuffer(outIndex)
                                val bytes = ByteArray(info.size)
                                out?.apply {
                                    position(info.offset)
                                    get(bytes)
                                }
                                samples += Sample(false, info.presentationTimeUs, bytes)
                            }
                            val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            codec.releaseOutputBuffer(outIndex, false)
                            if (eos) break
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "audio encode failed; continuing video-only", t)
            return null
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
        if (samples.isEmpty() || outputFormat == null) return null
        return EncodedTrack(samples, outputFormat, samples.last().ptsUs)
    }

    // -------------------------------------------------------------------- mux

    private fun mux(
        outFile: File,
        video: EncodedTrack,
        audio: EncodedTrack?,
        orientationHint: Int,
    ): File? = try {
        val muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var started = false
        try {
            runCatching { muxer.setOrientationHint(orientationHint) }
            val videoTrack = muxer.addTrack(video.format)
            val audioTrack = audio?.let { muxer.addTrack(it.format) } ?: -1
            muxer.start()
            started = true
            val merged = (video.samples + (audio?.samples ?: emptyList()))
                .sortedWith(compareBy({ it.ptsUs }, { !it.isVideo }))
            var lastVideoUs = -1L
            var lastAudioUs = -1L
            for (sample in merged) {
                val trackIndex: Int
                val lastUs: Long
                if (sample.isVideo) {
                    if (sample.ptsUs <= lastVideoUs) continue
                    lastVideoUs = sample.ptsUs
                    trackIndex = videoTrack
                } else {
                    if (sample.ptsUs <= lastAudioUs) continue
                    lastAudioUs = sample.ptsUs
                    trackIndex = audioTrack
                }
                if (trackIndex < 0) continue
                muxer.writeSampleData(
                    trackIndex,
                    ByteBuffer.wrap(sample.data),
                    MediaCodec.BufferInfo().apply {
                        offset = 0
                        size = sample.data.size
                        presentationTimeUs = sample.ptsUs
                        flags = MediaCodec.BUFFER_FLAG_KEY_FRAME
                    },
                )
            }
        } finally {
            if (started) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
        outFile
    } catch (t: Throwable) {
        Log.w(TAG, "mux failed", t)
        null
    }

    // --------------------------------------------------------------- verify

    /** P5 read-back: duration plausible vs encoded span, else null (file deleted by caller). */
    private fun verify(file: File, expectedSpanUs: Long): Long? = try {
        val retriever = MediaMetadataRetriever()
        retriever.setDataSource(file.absolutePath)
        val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toLongOrNull() ?: 0L
        retriever.release()
        when {
            durationMs <= 0 -> null
            expectedSpanUs > 0 && durationMs * 1_000 < expectedSpanUs * 75 / 100 -> {
                Log.w(TAG, "motion mp4 too short: ${durationMs}ms vs span ${expectedSpanUs}µs")
                null
            }
            else -> durationMs * 1_000
        }
    } catch (t: Throwable) {
        Log.w(TAG, "motion mp4 verify failed", t)
        null
    }

    // ------------------------------------------------------------- pixel copy

    private fun decode(jpeg: ByteArray): Bitmap? = runCatching {
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
    }.getOrNull()

    /**
     * Front-camera frames are stored unmirrored and flipped here; rotation is not done per
     * pixel — it rides in the MP4 orientation hint (`MediaMuxer.setOrientationHint`).
     * Recycles [source] when a new bitmap is produced.
     */
    private fun mirrorIfNeeded(source: Bitmap, frame: MotionFrame): Bitmap {
        if (!frame.mirrored) return source
        val matrix = Matrix().apply { postScale(-1f, 1f) }
        val flipped = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        if (flipped !== source) {
            source.recycle()
            return flipped
        }
        return source
    }

    /** BT.601 full-range conversion to the codec's 4:2:0 layout (NV12 or I420). */
    private fun bitmapToYuv(bitmap: Bitmap, colorFormat: Int, width: Int, height: Int): ByteArray {
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val ySize = width * height
        val uvSize = ySize / 4
        val out = ByteArray(ySize + uvSize * 2)
        var yIndex = 0
        val planar = colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
        for (row in 0 until height) {
            for (col in 0 until width) {
                val c = pixels[row * width + col]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                out[yIndex++] = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16)
                    .coerceIn(0, 255).toByte()
                if (row % 2 == 0 && col % 2 == 0) {
                    val u = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).coerceIn(0, 255).toByte()
                    val v = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).coerceIn(0, 255).toByte()
                    val uv = (row / 2) * (width / 2) + (col / 2)
                    if (planar) {
                        out[ySize + uv] = u
                        out[ySize + uvSize + uv] = v
                    } else {
                        out[ySize + uv * 2] = u
                        out[ySize + uv * 2 + 1] = v
                    }
                }
            }
        }
        return out
    }

    companion object {
        private const val TAG = "MotionEncoder"
        private const val TIMEOUT_US = 10_000L
        private const val VIDEO_BITRATE = 4_000_000
        private const val AUDIO_BITRATE = 96_000
        private const val FRAME_RATE = 30
        private const val COLOR_FORMAT = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
    }
}
