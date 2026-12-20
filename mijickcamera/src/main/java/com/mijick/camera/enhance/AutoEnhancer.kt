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
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Key-photo auto-enhance (docs/auto_enhance.md): LAB CLAHE → bilateral → VIVID color → unsharp.
 * NATURAL always runs; VIVID adds saturation and gamma. Every Mat is released in `finally` and
 * each stage logs elapsed ms to logcat (`AutoEnhancer`) so a full-res bilateralFilter(d=7) over
 * the 1500 ms budget on the Kirin 980 is visible immediately.
 */
internal object AutoEnhancer {
    private const val TAG = "AutoEnhancer"
    private const val CLAHE_TILE = 8.0
    private const val UNSHARP_SIGMA = 2.0

    private val loaded = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadExecutor()

    /**
     * Runs [enhance] on the shared worker and gives up after [timeoutMs]. On timeout the original
     * bitmap path continues: native OpenCV calls are not interruptible, so the worker finishes
     * the frame in the background and its result is discarded.
     */
    fun enhanceWithTimeout(
        bitmap: Bitmap,
        meta: ShotMeta,
        mode: EnhanceMode,
        timeoutMs: Long,
    ): Bitmap? {
        val future = executor.submit<Bitmap?> { enhance(bitmap, meta, mode) }
        return try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            Log.w(TAG, "timed out after ${timeoutMs}ms, delivering original")
            future.cancel(true)
            null
        } catch (t: Throwable) {
            Log.w(TAG, "failed: $t")
            null
        }
    }

    /** Blocking pipeline. Returns null on any failure so the caller keeps the original bitmap. */
    fun enhance(bitmap: Bitmap, meta: ShotMeta, mode: EnhanceMode): Bitmap? {
        if (!ensureLoaded()) return null
        val params = EnhanceParams.pick(meta.iso, meta.lens, mode)
        val mats = mutableListOf<Mat>()
        fun mat(): Mat = Mat().also { mats.add(it) }
        val totalStart = SystemClock.elapsedRealtime()
        var stageStart = totalStart
        var claheMs = 0L
        var bilateralMs = 0L
        var vividMs = 0L
        var unsharpMs = 0L
        return try {
            val rgba = mat()
            Utils.bitmapToMat(bitmap, rgba)
            val src = mat()
            Imgproc.cvtColor(rgba, src, Imgproc.COLOR_RGBA2BGR)
            var current = src

            // 1) CLAHE on the LAB lightness channel.
            val lab = mat()
            Imgproc.cvtColor(current, lab, Imgproc.COLOR_BGR2Lab)
            val channels = mutableListOf<Mat>()
            Core.split(lab, channels)
            mats.addAll(channels)
            Imgproc.createCLAHE(params.claheClip.toDouble(), Size(CLAHE_TILE, CLAHE_TILE))
                .apply(channels[0], channels[0])
            Core.merge(channels, lab)
            val afterClahe = mat()
            Imgproc.cvtColor(lab, afterClahe, Imgproc.COLOR_Lab2BGR)
            current = afterClahe
            claheMs = SystemClock.elapsedRealtime() - stageStart

            // 2) Bilateral denoise (d = 0 skips the stage).
            stageStart = SystemClock.elapsedRealtime()
            if (params.bilateralD > 0) {
                val denoised = mat()
                Imgproc.bilateralFilter(
                    current,
                    denoised,
                    params.bilateralD,
                    params.bilateralSigmaColor.toDouble(),
                    params.bilateralSigmaSpace.toDouble(),
                )
                current = denoised
            }
            bilateralMs = SystemClock.elapsedRealtime() - stageStart

            // 3) VIVID only: S boost with soft knee + gamma on V.
            stageStart = SystemClock.elapsedRealtime()
            if (params.vividSaturationBoost > 0f) {
                current = vividColor(current, params, mats)
            }
            vividMs = SystemClock.elapsedRealtime() - stageStart

            // 4) Unsharp mask.
            stageStart = SystemClock.elapsedRealtime()
            val blurred = mat()
            Imgproc.GaussianBlur(current, blurred, Size(0.0, 0.0), UNSHARP_SIGMA)
            val sharpened = mat()
            Core.addWeighted(
                current,
                1.0 + params.unsharpAmount.toDouble(),
                blurred,
                -params.unsharpAmount.toDouble(),
                0.0,
                sharpened,
            )
            unsharpMs = SystemClock.elapsedRealtime() - stageStart

            val out = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(sharpened, out)
            Log.d(
                TAG,
                "iso=${meta.iso} lens=${meta.lens} mode=$mode " +
                    "clahe=${claheMs}ms bilateral=${bilateralMs}ms vivid=${vividMs}ms " +
                    "unsharp=${unsharpMs}ms total=${SystemClock.elapsedRealtime() - totalStart}ms",
            )
            out
        } catch (t: Throwable) {
            Log.w(TAG, "enhance failed: $t")
            null
        } finally {
            mats.forEach { it.release() }
        }
    }

    /**
     * VIVID color: S' = S * (1 + boost * clamp((255 - S) / 64, 0, 1)) — full boost up to S=191,
     * tapering to zero at 255 so reds and skin never clip — then gamma on V.
     */
    private fun vividColor(src: Mat, params: EnhanceParams, mats: MutableList<Mat>): Mat {
        fun mat(): Mat = Mat().also { mats.add(it) }
        val hsv = mat()
        Imgproc.cvtColor(src, hsv, Imgproc.COLOR_BGR2HSV)
        val channels = mutableListOf<Mat>()
        Core.split(hsv, channels)
        mats.addAll(channels)
        val s = channels[1]
        val v = channels[2]

        val headroom = mat()
        Core.subtract(s, Scalar(255.0), headroom)
        Core.multiply(headroom, Scalar(-1.0), headroom)
        headroom.convertTo(headroom, CvType.CV_32F, 1.0 / 64.0)
        Imgproc.threshold(headroom, headroom, 1.0, 1.0, Imgproc.THRESH_TRUNC)
        val factor = mat()
        Core.multiply(headroom, Scalar(params.vividSaturationBoost.toDouble()), factor)
        Core.add(factor, Scalar(1.0), factor)
        val sFloat = mat()
        s.convertTo(sFloat, CvType.CV_32F)
        Core.multiply(sFloat, factor, sFloat)
        sFloat.convertTo(s, CvType.CV_8UC1)

        val vFloat = mat()
        v.convertTo(vFloat, CvType.CV_32F, 1.0 / 255.0)
        Core.pow(vFloat, params.vividGamma.toDouble(), vFloat)
        vFloat.convertTo(v, CvType.CV_8UC1, 255.0)

        Core.merge(channels, hsv)
        val out = mat()
        Imgproc.cvtColor(hsv, out, Imgproc.COLOR_HSV2BGR)
        return out
    }

    private fun ensureLoaded(): Boolean {
        if (loaded.get()) return true
        val ok = runCatching { OpenCVLoader.initLocal() }.getOrDefault(false)
        if (ok) loaded.set(true) else Log.w(TAG, "OpenCVLoader.initLocal failed")
        return ok
    }
}
