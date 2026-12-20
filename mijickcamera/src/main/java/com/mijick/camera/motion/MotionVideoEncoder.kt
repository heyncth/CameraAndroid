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

    /** Cumulative stage timings and encoder identity for one encode() call. */
    private class EncodeStats {
        var jpegDecodeMs = 0L
        var mirrorMs = 0L
        var yuvConvertMs = 0L
        var codecQueueDrainMs = 0L
        var codecDequeueWaitMs = 0L
        var audioEncodeMs = 0L
        var muxMs = 0L
        var verifyMs = 0L
        var videoEncoderName = "none"
        var videoCodecInfoName = "none"
        var audioEncoderName = "none"
        var colorFormat = 0
        var width = 0
        var height = 0
        var frameCount = 0
    }

    /**
     * Encodes [pending] into [outFile]. PTS origin is the earliest of the first video frame
     * and the first audio chunk, so both tracks start at ≥ 0 on one timeline.
     */
    fun encode(pending: MotionPending, outFile: File): Result {
        val startedMs = SystemClock.elapsedRealtime()
        val stats = EncodeStats()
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
            val videoTrack = encodeVideo(videoInput, originNs, stats) ?: run {
                outFile.delete()
                return Result.Failed
            }
            val audioStartMs = SystemClock.elapsedRealtime()
            val audioTrack = if (pending.videoOnly) {
                null
            } else {
                runCatching { encodeAudio(pending, originNs, stats) }.getOrNull()
            }
            stats.audioEncodeMs = SystemClock.elapsedRealtime() - audioStartMs
            val muxStartMs = SystemClock.elapsedRealtime()
            mux(outFile, videoTrack, audioTrack, orientationHint) ?: run {
                outFile.delete()
                return Result.Failed
            }
            stats.muxMs = SystemClock.elapsedRealtime() - muxStartMs
            val verifyStartMs = SystemClock.elapsedRealtime()
            val durationUs = verify(outFile, videoTrack.lastPtsUs)
            stats.verifyMs = SystemClock.elapsedRealtime() - verifyStartMs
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
            val totalMs = SystemClock.elapsedRealtime() - startedMs
            Log.d(TAG, "encode total=${totalMs}ms frames=${videoInput.size}")
            Log.i(
                TAG,
                "encode breakdown: encoder=${stats.videoEncoderName} " +
                    "codecInfo=${stats.videoCodecInfoName} " +
                    "colorFormat=${stats.colorFormat}/${colorFormatName(stats.colorFormat)} " +
                    "size=${stats.width}x${stats.height} frames=${stats.frameCount} " +
                    "bitrate=$VIDEO_BITRATE fps=$FRAME_RATE " +
                    "jpegDecodeMs=${stats.jpegDecodeMs} mirrorMs=${stats.mirrorMs} " +
                    "yuvConvertMs=${stats.yuvConvertMs} " +
                    "codecQueueDrainMs=${stats.codecQueueDrainMs} " +
                    "codecDequeueWaitMs=${stats.codecDequeueWaitMs} " +
                    "audioEncodeMs=${stats.audioEncodeMs} audioEncoder=${stats.audioEncoderName} " +
                    "muxMs=${stats.muxMs} verifyMs=${stats.verifyMs} totalMs=$totalMs",
            )
        }
    }

    /** MP4 orientation hint (clockwise degrees) from the first frame's sensor rotation. */
    private fun orientationHintFor(frame: MotionFrame): Int {
        val normalized = ((frame.rotationDegrees % 360) + 360) % 360
        return ((normalized + 45) / 90 * 90) % 360
    }

    // ------------------------------------------------------------------- video

    private fun encodeVideo(frames: List<MotionFrame>, originNs: Long, stats: EncodeStats): EncodedTrack? {
        val first = decode(frames.first().jpegBytes) ?: return null
        val width = first.width and 1.inv()
        val height = first.height and 1.inv()
        first.recycle()
        if (width <= 0 || height <= 0) return null

        stats.width = width
        stats.height = height
        stats.frameCount = frames.size
        val codec = createVideoCodec(width, height, stats) ?: return null
        val colorFormat = COLOR_FORMAT
        val samples = mutableListOf<Sample>()
        var outputFormat: MediaFormat? = null
        var lastPts: Long? = null
        var inputDone = false
        var index = 0
        var aborted = false
        // Reused across frames: allocating these per frame dominated the encode on the device.
        val pixels = IntArray(width * height)
        val yuv = ByteArray(width * height * 3 / 2)
        var decodeMs = 0L
        var yuvMs = 0L
        var loopPrepMs = 0L
        val startedMs = SystemClock.elapsedRealtime()
        try {
            codec.start()
            val info = MediaCodec.BufferInfo()
            while (true) {
                if (!inputDone) {
                    val inWaitStart = SystemClock.elapsedRealtime()
                    val inIndex = codec.dequeueInputBuffer(TIMEOUT_US)
                    stats.codecDequeueWaitMs += SystemClock.elapsedRealtime() - inWaitStart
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
                                    val decodeStart = SystemClock.elapsedRealtime()
                                    val bitmap = decode(frame.jpegBytes)
                                    val decodeEnd = SystemClock.elapsedRealtime()
                                    val decodeDelta = decodeEnd - decodeStart
                                    decodeMs += decodeDelta
                                    stats.jpegDecodeMs += decodeDelta
                                    if (bitmap == null) {
                                        codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                        inputDone = true
                                        aborted = true
                                    } else {
                                        val mirrorStart = SystemClock.elapsedRealtime()
                                        val prepared = mirrorIfNeeded(bitmap, frame)
                                        val mirrorEnd = SystemClock.elapsedRealtime()
                                        stats.mirrorMs += mirrorEnd - mirrorStart
                                        bitmapToYuv(prepared, colorFormat, width, height, pixels, yuv)
                                        val yuvEnd = SystemClock.elapsedRealtime()
                                        stats.yuvConvertMs += yuvEnd - mirrorEnd
                                        prepared.recycle()
                                        val prepMs = yuvEnd - decodeStart
                                        yuvMs += prepMs
                                        loopPrepMs += prepMs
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
                val outWaitStart = SystemClock.elapsedRealtime()
                val outIndex = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                stats.codecDequeueWaitMs += SystemClock.elapsedRealtime() - outWaitStart
                when (outIndex) {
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
            val elapsed = SystemClock.elapsedRealtime() - startedMs
            stats.codecQueueDrainMs += (elapsed - loopPrepMs).coerceAtLeast(0L)
            Log.d(
                TAG,
                "video frames=${frames.size} decode=${decodeMs}ms yuv=${yuvMs}ms " +
                    "codec=${elapsed - decodeMs - yuvMs}ms",
            )
        }
        if (aborted || samples.isEmpty() || outputFormat == null) return null
        return EncodedTrack(samples, outputFormat, lastPts ?: samples.last().ptsUs)
    }

    private fun createVideoCodec(width: Int, height: Int, stats: EncodeStats): MediaCodec? = runCatching {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, VIDEO_BITRATE)
            setInteger(MediaFormat.KEY_FRAME_RATE, FRAME_RATE)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_COLOR_FORMAT, COLOR_FORMAT)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        stats.colorFormat = COLOR_FORMAT
        stats.videoEncoderName = codec.name
        stats.videoCodecInfoName = runCatching { codec.codecInfo.name }.getOrDefault("?")
        Log.i(
            TAG,
            "video encoder selected: name=${codec.name} codecInfo=${stats.videoCodecInfoName} " +
                "size=${width}x${height} colorFormat=$COLOR_FORMAT/${colorFormatName(COLOR_FORMAT)} " +
                "bitrate=$VIDEO_BITRATE fps=$FRAME_RATE",
        )
        Log.i(
            TAG,
            "video encoder color formats: " +
                runCatching {
                    codec.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
                        .colorFormats.joinToString(prefix = "[", postfix = "]")
                }.getOrDefault("?"),
        )
        codec.apply {
            configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
    }.onFailure { Log.w(TAG, "video codec unavailable", it) }.getOrNull()

    private fun colorFormatName(format: Int): String = when (format) {
        MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar -> "YUV420Planar"
        MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar -> "YUV420SemiPlanar"
        MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface -> "Surface"
        MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible -> "YUV420Flexible"
        else -> "format_$format"
    }

    // ------------------------------------------------------------------- audio

    /**
     * PCM stream is sequential, so audio PTS advances by chunk duration — immune to
     * timestamp gaps. Returns null when there is nothing to encode.
     */
    private fun encodeAudio(pending: MotionPending, originNs: Long, stats: EncodeStats): EncodedTrack? {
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
        stats.audioEncoderName = codec.name
        Log.i(
            TAG,
            "audio encoder selected: name=${codec.name} channels=1 sampleRate=${RollingFrameBuffer.DEFAULT_SAMPLE_RATE} " +
                "bitrate=$AUDIO_BITRATE chunks=${chunks.size}",
        )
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
     * The mirror axis must be chosen in the unrotated (landscape) frame so the rotation hint
     * lands on a left-right flip in the upright frame, matching the still selfie path
     * (rotate first, then mirror along display X): for 90/270 hints that is a Y-axis flip.
     * Recycles [source] when a new bitmap is produced.
     */
    private fun mirrorIfNeeded(source: Bitmap, frame: MotionFrame): Bitmap {
        if (!frame.mirrored) return source
        val normalized = ((frame.rotationDegrees % 360) + 360) % 360
        val matrix = if (normalized == 90 || normalized == 270) {
            Matrix().apply { postScale(1f, -1f) }
        } else {
            Matrix().apply { postScale(-1f, 1f) }
        }
        val flipped = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        if (flipped !== source) {
            source.recycle()
            return flipped
        }
        return source
    }

    /**
     * BT.601 full-range conversion to the codec's 4:2:0 layout (NV12 or I420).
     * Writes into caller-owned [pixels] and [out] buffers, which are reused for every frame.
     * Width and height are forced even by the caller, so chroma pairs always have both pixels.
     */
    private fun bitmapToYuv(
        bitmap: Bitmap,
        colorFormat: Int,
        width: Int,
        height: Int,
        pixels: IntArray,
        out: ByteArray,
    ) {
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val ySize = width * height
        val uvSize = ySize / 4
        val planar = colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
        var yIndex = 0
        var uvIndex = 0
        for (row in 0 until height) {
            val rowStart = row * width
            val evenRow = row and 1 == 0
            var col = 0
            while (col < width) {
                val c0 = pixels[rowStart + col]
                val c1 = pixels[rowStart + col + 1]
                val r0 = (c0 shr 16) and 0xFF
                val g0 = (c0 shr 8) and 0xFF
                val b0 = c0 and 0xFF
                val r1 = (c1 shr 16) and 0xFF
                val g1 = (c1 shr 8) and 0xFF
                val b1 = c1 and 0xFF
                // Y is always inside [16, 235], so no clamp is needed here.
                out[yIndex++] = (((66 * r0 + 129 * g0 + 25 * b0 + 128) shr 8) + 16).toByte()
                out[yIndex++] = (((66 * r1 + 129 * g1 + 25 * b1 + 128) shr 8) + 16).toByte()
                if (evenRow) {
                    val r = (r0 + r1) shr 1
                    val g = (g0 + g1) shr 1
                    val b = (b0 + b1) shr 1
                    val u = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128)
                        .coerceIn(0, 255).toByte()
                    val v = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128)
                        .coerceIn(0, 255).toByte()
                    if (planar) {
                        out[ySize + uvIndex] = u
                        out[ySize + uvSize + uvIndex] = v
                    } else {
                        out[ySize + uvIndex * 2] = u
                        out[ySize + uvIndex * 2 + 1] = v
                    }
                    uvIndex++
                }
                col += 2
            }
        }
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
