package com.mijick.camera.enhance

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Key-photo auto-enhance, approved V2 pipeline:
 * AWB (damped Shades-of-Gray + guarded LAB cast shift) → global tone LUT → guided-filter
 * base/detail → chroma-only guided denoise → L sharpen.
 *
 * `ximgproc.guidedFilter` is not in the standard OpenCV Android AAR, so the guided filter is
 * implemented here with `Imgproc.boxFilter`. Base/detail and chroma denoise run on a reduced
 * copy (max side [WORK_MAX]), then the smooth base/chroma is resized back — this keeps float
 * Mat memory and Kirin 980 runtime well below the full 12 MP float path.
 *
 * Every Mat is tracked and released in `finally`; per-stage timings are logged under `AutoEnhancer`.
 */
internal object AutoEnhancer {
    private const val TAG = "AutoEnhancer"
    private const val SAMPLE_MAX = 512
    private const val WORK_MAX = 1536
    private const val NEUTRAL_MIN_L = 45
    private const val NEUTRAL_MAX_CHROMA_SQ = 12 * 12

    private val loaded = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadExecutor()

    /** True while the one worker thread still owns a frame (including a timed-out one). */
    private val busy = AtomicBoolean(false)

    /**
     * Runs [enhance] on the shared worker without blocking the caller and gives up after
     * [timeoutMs]. If the previous frame is still running (native OpenCV calls are not
     * interruptible), this returns null immediately instead of queueing behind it, so the
     * caller delivers the original bitmap. A late worker result is discarded.
     */
    suspend fun enhanceWithTimeout(
        bitmap: Bitmap,
        meta: ShotMeta,
        timeoutMs: Long,
    ): Bitmap? {
        if (!busy.compareAndSet(false, true)) {
            Log.w(TAG, "previous enhance still running, delivering original")
            return null
        }
        val result = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Bitmap?> { continuation ->
                try {
                    executor.execute {
                        val enhanced = try {
                            enhance(bitmap, meta)
                        } finally {
                            busy.set(false)
                        }
                        if (continuation.isActive) continuation.resume(enhanced)
                    }
                } catch (e: RejectedExecutionException) {
                    busy.set(false)
                    if (continuation.isActive) continuation.resume(null)
                }
            }
        }
        if (result == null) {
            Log.w(TAG, "no enhance result within ${timeoutMs}ms (or failed), delivering original")
        }
        return result
    }

    /** Blocking pipeline. Returns null on any failure so the caller keeps the original bitmap. */
    fun enhance(bitmap: Bitmap, meta: ShotMeta): Bitmap? {
        if (!ensureLoaded()) return null
        val params = EnhanceParams.pick(meta.iso, meta.lens, meta.isFront)
        val mats = mutableListOf<Mat>()
        fun mat(): Mat = Mat().also { mats.add(it) }
        val totalStart = SystemClock.elapsedRealtime()
        var stageStart = totalStart
        var awbMs = 0L
        var toneMs = 0L
        var guidedMs = 0L
        var chromaMs = 0L
        var sharpenMs = 0L
        return try {
            // Utils.bitmapToMat yields RGBA for ARGB_8888; keep the whole pipeline in RGB so
            // Utils.matToBitmap (which reads 3-channel as RGB) never swaps red and blue.
            val rgba = mat()
            Utils.bitmapToMat(bitmap, rgba)
            val src = mat()
            Imgproc.cvtColor(rgba, src, Imgproc.COLOR_RGBA2RGB)
            rgba.release()
            mats.remove(rgba)

            // ------------------------------------------------ 1) AWB + LAB cast shift
            stageStart = SystemClock.elapsedRealtime()
            val sample = mat()
            resizeToMax(src, sample, SAMPLE_MAX)
            val gains = computeAwbGains(sample, params, mats)
            val balancedSample = if (EnhanceMath.isIdentityGains(gains)) {
                sample
            } else {
                applyAwb(sample, gains, mats)
            }
            val sampleLab = mat()
            Imgproc.cvtColor(balancedSample, sampleLab, Imgproc.COLOR_RGB2Lab)
            val stats = analyzeLabSample(sampleLab, mats)

            val current = if (EnhanceMath.isIdentityGains(gains)) src else applyAwb(src, gains, mats)
            val lab = mat()
            Imgproc.cvtColor(current, lab, Imgproc.COLOR_RGB2Lab)
            val channels = mutableListOf<Mat>()
            Core.split(lab, channels)
            mats.addAll(channels)
            var castApplied = false
            if (EnhanceMath.shouldApplyLabShift(stats.neutralFraction, params.neutralMinFraction)) {
                val shift = EnhanceMath.labShift(
                    stats.medianA,
                    stats.medianB,
                    params.labShiftStrength,
                    params.labShiftMax,
                )
                Core.add(channels[1], Scalar(shift[0].toDouble()), channels[1])
                Core.add(channels[2], Scalar(shift[1].toDouble()), channels[2])
                castApplied = true
            }
            awbMs = SystemClock.elapsedRealtime() - stageStart

            // ------------------------------------------------------ 2) Global tone
            stageStart = SystemClock.elapsedRealtime()
            val total = stats.hist.sum()
            val low = EnhanceMath.percentile(stats.hist, total, 0.005)
            val high = EnhanceMath.percentile(stats.hist, total, 0.995)
            val median = EnhanceMath.percentile(stats.hist, total, 0.5)
            val lutValues = EnhanceMath.buildToneLut(
                low,
                high,
                median,
                params.toneGammaTarget.toDouble(),
                params.sCurveStrength.toDouble(),
            )
            val lut = mat()
            lut.create(256, 1, CvType.CV_8UC1)
            lut.put(0, 0, ByteArray(256) { lutValues[it].toByte() })
            val tonedL = mat()
            Core.LUT(channels[0], lut, tonedL)
            channels[0] = tonedL
            toneMs = SystemClock.elapsedRealtime() - stageStart

            // Reduce once for the guided stages (base/detail and chroma denoise).
            val lWork = mat()
            resizeToMax(tonedL, lWork, WORK_MAX)
            val lWorkF = mat()
            lWork.convertTo(lWorkF, CvType.CV_32F)

            // ------------------------------------------ 3) Guided base/detail on L
            stageStart = SystemClock.elapsedRealtime()
            val baseWorkF = guidedFilter(lWorkF, lWorkF, params.detailRadius, params.detailEps, mats)
            val baseWork = mat()
            baseWorkF.convertTo(baseWork, CvType.CV_8UC1)
            val baseFull = mat()
            Imgproc.resize(baseWork, baseFull, tonedL.size(), 0.0, 0.0, Imgproc.INTER_LINEAR)
            val detailedL = mat()
            Core.addWeighted(
                tonedL,
                1.0 + params.detailGain.toDouble(),
                baseFull,
                -params.detailGain.toDouble(),
                0.0,
                detailedL,
            )
            channels[0] = detailedL
            guidedMs = SystemClock.elapsedRealtime() - stageStart

            // ------------------------------------------- 4) Chroma-only guided denoise
            stageStart = SystemClock.elapsedRealtime()
            if (params.chromaDenoiseRadius > 0 && params.chromaDenoiseEps > 0f) {
                val aSmall = mat()
                Imgproc.resize(channels[1], aSmall, lWork.size(), 0.0, 0.0, Imgproc.INTER_AREA)
                val bSmall = mat()
                Imgproc.resize(channels[2], bSmall, lWork.size(), 0.0, 0.0, Imgproc.INTER_AREA)
                val aSmallF = mat()
                aSmall.convertTo(aSmallF, CvType.CV_32F)
                val bSmallF = mat()
                bSmall.convertTo(bSmallF, CvType.CV_32F)
                val qaF = guidedFilter(
                    lWorkF, aSmallF, params.chromaDenoiseRadius, params.chromaDenoiseEps, mats,
                )
                val qbF = guidedFilter(
                    lWorkF, bSmallF, params.chromaDenoiseRadius, params.chromaDenoiseEps, mats,
                )
                val qa = mat()
                qaF.convertTo(qa, CvType.CV_8UC1)
                val qb = mat()
                qbF.convertTo(qb, CvType.CV_8UC1)
                val denoisedA = mat()
                Imgproc.resize(qa, denoisedA, channels[1].size(), 0.0, 0.0, Imgproc.INTER_LINEAR)
                val denoisedB = mat()
                Imgproc.resize(qb, denoisedB, channels[2].size(), 0.0, 0.0, Imgproc.INTER_LINEAR)
                channels[1] = denoisedA
                channels[2] = denoisedB
            }
            chromaMs = SystemClock.elapsedRealtime() - stageStart

            // ---------------------------------------------------- 5) L-channel sharpen
            stageStart = SystemClock.elapsedRealtime()
            val blurred = mat()
            Imgproc.GaussianBlur(
                channels[0],
                blurred,
                Size(0.0, 0.0),
                params.sharpSigma.toDouble(),
            )
            val sharpened = mat()
            Core.addWeighted(
                channels[0],
                1.0 + params.unsharpAmount.toDouble(),
                blurred,
                -params.unsharpAmount.toDouble(),
                0.0,
                sharpened,
            )
            channels[0] = sharpened
            sharpenMs = SystemClock.elapsedRealtime() - stageStart

            // ------------------------------------------------------- 6) LAB → RGB
            val mergedLab = mat()
            Core.merge(channels, mergedLab)
            val finalRgb = mat()
            Imgproc.cvtColor(mergedLab, finalRgb, Imgproc.COLOR_Lab2RGB)

            val outRgba = mat()
            Imgproc.cvtColor(finalRgb, outRgba, Imgproc.COLOR_RGB2RGBA)
            val out = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(outRgba, out)
            Log.d(
                TAG,
                "iso=${meta.iso} lens=${meta.lens} front=${meta.isFront} " +
                    "awb=${awbMs}ms cast=$castApplied(neutral=${"%.2f".format(stats.neutralFraction)}) " +
                    "tone=${toneMs}ms guided=${guidedMs}ms chroma=${chromaMs}ms " +
                    "lsharpen=${sharpenMs}ms " +
                    "total=${SystemClock.elapsedRealtime() - totalStart}ms",
            )
            out
        } catch (t: Throwable) {
            Log.w(TAG, "enhance failed: $t")
            null
        } finally {
            mats.forEach { it.release() }
        }
    }

    // -------------------------------------------------------------------- AWB

    /**
     * Shades-of-Gray gains from the 512 px sample. `p = 6` limits sensitivity to saturated
     * objects; gains are damped and clamped so already-colourful scenes are not neutralised.
     */
    private fun computeAwbGains(
        sampleRgb: Mat,
        params: EnhanceParams,
        mats: MutableList<Mat>,
    ): FloatArray {
        val locals = mutableListOf<Mat>()
        fun local(): Mat = Mat().also { locals.add(it) }
        return try {
            val ch = mutableListOf<Mat>()
            Core.split(sampleRgb, ch)
            ch.forEach { locals.add(it) }
            val powMeans = FloatArray(3)
            for (i in 0..2) {
                val f = local()
                ch[i].convertTo(f, CvType.CV_32F, 1.0 / 255.0)
                val p = local()
                Core.pow(f, EnhanceMath.SHADES_OF_GRAY_P, p)
                powMeans[i] = Core.mean(p).`val`[0].toFloat()
            }
            EnhanceMath.shadesOfGrayGains(
                powMeans,
                params.awbStrength,
                EnhanceParams.AWB_MIN_GAIN,
                EnhanceParams.AWB_MAX_GAIN,
            )
        } finally {
            locals.forEach { it.release() }
        }
    }

    /** Applies per-channel gains with 8-bit LUTs and returns a new RGB Mat tracked in [mats]. */
    private fun applyAwb(src: Mat, gains: FloatArray, mats: MutableList<Mat>): Mat {
        val locals = mutableListOf<Mat>()
        fun local(): Mat = Mat().also { locals.add(it) }
        val out = Mat()
        mats.add(out)
        return try {
            val ch = mutableListOf<Mat>()
            Core.split(src, ch)
            ch.forEach { locals.add(it) }
            for (i in ch.indices) {
                val lut = local()
                lut.create(256, 1, CvType.CV_8UC1)
                lut.put(
                    0,
                    0,
                    ByteArray(256) { v ->
                        (v * gains[i]).roundToInt().coerceIn(0, 255).toByte()
                    },
                )
                val applied = local()
                Core.LUT(ch[i], lut, applied)
                ch[i] = applied
            }
            Core.merge(ch, out)
            out
        } finally {
            locals.forEach { it.release() }
        }
    }

    private data class LabStats(
        val neutralFraction: Float,
        val medianA: Float,
        val medianB: Float,
        val hist: IntArray,
    )

    /**
     * One pass over the 512 px LAB sample: L histogram for tone, plus median a/b and fraction of
     * bright low-chroma pixels. The LAB cast shift is skipped unless that fraction reaches 5%.
     */
    private fun analyzeLabSample(lab: Mat, mats: MutableList<Mat>): LabStats {
        val total = lab.rows() * lab.cols()
        val ch = mutableListOf<Mat>()
        Core.split(lab, ch)
        mats.addAll(ch)
        val lArr = ByteArray(total)
        val aArr = ByteArray(total)
        val bArr = ByteArray(total)
        ch[0].get(0, 0, lArr)
        ch[1].get(0, 0, aArr)
        ch[2].get(0, 0, bArr)
        val hist = IntArray(256)
        val aEligible = IntArray(total)
        val bEligible = IntArray(total)
        var eligible = 0
        for (i in 0 until total) {
            val l = lArr[i].toInt() and 0xFF
            hist[l]++
            val av = aArr[i].toInt() and 0xFF
            val bv = bArr[i].toInt() and 0xFF
            if (l < NEUTRAL_MIN_L) continue
            val da = av - 128
            val db = bv - 128
            if (da * da + db * db <= NEUTRAL_MAX_CHROMA_SQ) {
                aEligible[eligible] = av
                bEligible[eligible] = bv
                eligible++
            }
        }
        val fraction = if (total > 0) eligible.toFloat() / total else 0f
        var medianA = 128f
        var medianB = 128f
        if (eligible > 0) {
            java.util.Arrays.sort(aEligible, 0, eligible)
            java.util.Arrays.sort(bEligible, 0, eligible)
            medianA = aEligible[eligible / 2].toFloat()
            medianB = bEligible[eligible / 2].toFloat()
        }
        return LabStats(fraction, medianA, medianB, hist)
    }

    // ---------------------------------------------------------- guided filter

    /**
     * Lightweight guided filter (He et al.) built from `Imgproc.boxFilter` in CV_32F.
     * Returns q = meanA * guide + meanB; all intermediate Mats are released before returning.
     */
    private fun guidedFilter(
        guide: Mat,
        src: Mat,
        radius: Int,
        eps: Float,
        mats: MutableList<Mat>,
    ): Mat {
        val locals = mutableListOf<Mat>()
        fun local(): Mat = Mat().also { locals.add(it) }
        val q = Mat()
        mats.add(q)
        return try {
            val k = Size((2 * radius + 1).toDouble(), (2 * radius + 1).toDouble())
            val meanI = local()
            Imgproc.boxFilter(guide, meanI, -1, k)
            val meanP = local()
            Imgproc.boxFilter(src, meanP, -1, k)

            val guideSq = local()
            Core.multiply(guide, guide, guideSq)
            val corrI = local()
            Imgproc.boxFilter(guideSq, corrI, -1, k)

            val guideSrc = local()
            Core.multiply(guide, src, guideSrc)
            val corrIp = local()
            Imgproc.boxFilter(guideSrc, corrIp, -1, k)

            val tmp = local()
            Core.multiply(meanI, meanI, tmp)
            val varI = local()
            Core.subtract(corrI, tmp, varI)

            val tmp2 = local()
            Core.multiply(meanI, meanP, tmp2)
            val covIp = local()
            Core.subtract(corrIp, tmp2, covIp)

            val denom = local()
            Core.add(varI, Scalar(eps.toDouble()), denom)
            val a = local()
            Core.divide(covIp, denom, a)

            val bTmp = local()
            Core.multiply(a, meanI, bTmp)
            val b = local()
            Core.subtract(meanP, bTmp, b)

            val meanA = local()
            Imgproc.boxFilter(a, meanA, -1, k)
            val meanB = local()
            Imgproc.boxFilter(b, meanB, -1, k)

            Core.multiply(meanA, guide, q)
            Core.add(q, meanB, q)
            q
        } finally {
            locals.forEach { it.release() }
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun resizeToMax(src: Mat, dst: Mat, maxSide: Int) {
        val w = src.cols()
        val h = src.rows()
        val longest = max(w, h)
        if (longest <= maxSide) {
            src.copyTo(dst)
            return
        }
        val scale = maxSide.toFloat() / longest
        val nw = (w * scale).roundToInt().coerceAtLeast(1)
        val nh = (h * scale).roundToInt().coerceAtLeast(1)
        Imgproc.resize(
            src,
            dst,
            Size(nw.toDouble(), nh.toDouble()),
            0.0,
            0.0,
            Imgproc.INTER_AREA,
        )
    }

    private fun ensureLoaded(): Boolean {
        if (loaded.get()) return true
        val ok = runCatching { OpenCVLoader.initLocal() }.getOrDefault(false)
        if (ok) loaded.set(true) else Log.w(TAG, "OpenCVLoader.initLocal failed")
        return ok
    }
}
