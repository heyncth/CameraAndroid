package com.mijick.camera.dual

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.lifecycle.ProcessCameraProvider

/**
 * What this device can do with front + back cameras (`docs/dual_photo.md` §5.1).
 *
 * Concurrent is only ever reported when CameraX exposes a front/back pair through
 * `availableConcurrentCameraInfos`; the flag alone is not trusted. A pair that passes this check can
 * still fail to bind, which is why [DualCapabilityDetector.markSequentialOnly] exists.
 */
sealed interface DualCapability {
    /** True simultaneous capture (CameraX non-composition concurrent mode). */
    data class Concurrent(val frontId: String, val backId: String) : DualCapability

    /** One shutter, two sequential captures (the fallback tier). */
    data class SequentialOnly(val frontId: String?, val backId: String?) : DualCapability

    /** No usable front/back pair: the dual screen must not open. */
    data object Unsupported : DualCapability
}

/** Lens facing in a form the pure selectors can use without `android.hardware` types. */
internal enum class LensFacing { FRONT, BACK, OTHER }

/** One physical camera as reported by either Camera2 or CameraX interop. */
internal data class CameraRef(val id: String, val facing: LensFacing)

/**
 * Detects the capture tier and remembers the answer per device, so the probe does not run on every
 * launch. Android 10 and below can never be concurrent: `getConcurrentCameraIds` and
 * `availableConcurrentCameraInfos` need API 30, even when the feature flag is advertised.
 */
internal object DualCapabilityDetector {

    private const val PREFS = "mijick_dual_capability"

    /** Bump when the detection rules change, so an app update re-probes every device. */
    private const val CACHE_VERSION = 2

    /** Camera ids are arbitrary strings; `:` is not a safe separator. */
    private const val SEPARATOR = '\u001F'

    private val memoryCache = mutableMapOf<String, DualCapability>()

    // ------------------------------------------------------------- pure logic

    /** Both cameras present is the only requirement for the sequential tier. */
    fun decideSequential(
        hasFront: Boolean,
        hasBack: Boolean,
        frontId: String? = null,
        backId: String? = null,
    ): DualCapability = if (hasFront && hasBack) {
        DualCapability.SequentialOnly(frontId = frontId, backId = backId)
    } else {
        DualCapability.Unsupported
    }

    /**
     * Picks the best front/back pair out of the combinations the platform reports.
     *
     * Combinations without one of each facing are rejected, which is what filters out the back+back
     * pairs some devices advertise. A combination containing both preferred ids wins, then one
     * containing the preferred back camera, then provider order. `OTHER` facings are never used as a
     * substitute.
     */
    fun selectConcurrentPair(
        combinations: List<List<CameraRef>>,
        preferredFrontId: String? = null,
        preferredBackId: String? = null,
    ): Pair<CameraRef, CameraRef>? {
        val candidates = combinations.mapNotNull { combination ->
            val front = combination.firstOrNull { it.facing == LensFacing.FRONT }
            val back = combination.firstOrNull { it.facing == LensFacing.BACK }
            if (front == null || back == null) null else front to back
        }
        if (candidates.isEmpty()) return null

        val exact = candidates.firstOrNull { (front, back) ->
            preferredFrontId != null && preferredBackId != null &&
                front.id == preferredFrontId && back.id == preferredBackId
        }
        if (exact != null) return exact

        val preferredBack = candidates.firstOrNull { (_, back) -> back.id == preferredBackId }
        return preferredBack ?: candidates.first()
    }

    /**
     * Single decision table for the whole capability state, so the gating rules stay unit tested.
     */
    fun decideCapability(
        hasFront: Boolean,
        hasBack: Boolean,
        frontId: String?,
        backId: String?,
        concurrentApiAvailable: Boolean,
        concurrentPair: Pair<CameraRef, CameraRef>?,
    ): DualCapability = when {
        !hasFront || !hasBack -> DualCapability.Unsupported
        concurrentApiAvailable && concurrentPair != null ->
            DualCapability.Concurrent(
                frontId = concurrentPair.first.id,
                backId = concurrentPair.second.id,
            )
        else -> DualCapability.SequentialOnly(frontId = frontId, backId = backId)
    }

    // ------------------------------------------------------------------- IO

    fun detect(context: Context, provider: ProcessCameraProvider): DualCapability {
        val key = cacheKey()
        memoryCache[key]?.let { return it }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString(key, null)?.let { stored ->
            decode(stored)?.let { restored ->
                memoryCache[key] = restored
                return restored
            }
        }

        val capability = probe(context, provider)
        memoryCache[key] = capability
        prefs.edit().putString(key, encode(capability)).apply()
        return capability
    }

    /**
     * Called by the capture engine when a concurrent bind fails even though detection said it would
     * work. Downgrades the cached answer so the next launch does not repeat the failed probe.
     */
    fun markSequentialOnly(context: Context, capability: DualCapability.SequentialOnly) {
        val key = cacheKey()
        memoryCache[key] = capability
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(key, encode(capability))
            .apply()
    }

    /** Forgets the cached probe (used by the "Try again" action on the unsupported screen). */
    fun clearCache(context: Context) {
        val key = cacheKey()
        memoryCache.remove(key)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(key).apply()
    }

    private fun probe(context: Context, provider: ProcessCameraProvider): DualCapability {
        val cameras = physicalCameras(context)
        val front = cameras.firstOrNull { it.facing == LensFacing.FRONT }
        val back = cameras.firstOrNull { it.facing == LensFacing.BACK }

        val concurrentApiAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_CONCURRENT)

        val pair = if (concurrentApiAvailable) {
            runCatching { concurrentPairs(provider) }
                .getOrDefault(emptyList())
                .let { combinations ->
                    selectConcurrentPair(
                        combinations = combinations,
                        preferredFrontId = front?.id,
                        preferredBackId = back?.id,
                    )
                }
        } else {
            null
        }

        return decideCapability(
            hasFront = front != null,
            hasBack = back != null,
            frontId = front?.id,
            backId = back?.id,
            concurrentApiAvailable = concurrentApiAvailable,
            concurrentPair = pair,
        )
    }

    private fun physicalCameras(context: Context): List<CameraRef> {
        val cameraManager = context.getSystemService(CameraManager::class.java) ?: return emptyList()
        val ids = runCatching { cameraManager.cameraIdList }.getOrDefault(emptyArray())
        return ids.mapNotNull { id ->
            val facing = runCatching {
                cameraManager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.LENS_FACING)
            }.getOrNull()
            val lensFacing = when (facing) {
                CameraCharacteristics.LENS_FACING_FRONT -> LensFacing.FRONT
                CameraCharacteristics.LENS_FACING_BACK -> LensFacing.BACK
                else -> LensFacing.OTHER
            }
            CameraRef(id, lensFacing)
        }
    }

    /** CameraX exposes the pairs it can actually bind, which is why this is preferred over Camera2. */
    private fun concurrentPairs(provider: ProcessCameraProvider): List<List<CameraRef>> =
        provider.availableConcurrentCameraInfos.map { combination ->
            combination.map { info ->
                val cameraId = Camera2CameraInfo.from(info).cameraId
                val facing = when (info.lensFacing) {
                    androidx.camera.core.CameraSelector.LENS_FACING_FRONT -> LensFacing.FRONT
                    androidx.camera.core.CameraSelector.LENS_FACING_BACK -> LensFacing.BACK
                    else -> LensFacing.OTHER
                }
                CameraRef(cameraId, facing)
            }
        }

    // ---------------------------------------------------------------- cache

    private fun cacheKey(): String =
        "${Build.MODEL}|${Build.DEVICE}|${Build.VERSION.SDK_INT}|$CACHE_VERSION"

    internal fun encode(capability: DualCapability): String = when (capability) {
        is DualCapability.Concurrent ->
            "concurrent$SEPARATOR${capability.frontId}$SEPARATOR${capability.backId}"
        is DualCapability.SequentialOnly ->
            "sequential$SEPARATOR${capability.frontId ?: "-"}$SEPARATOR${capability.backId ?: "-"}"
        DualCapability.Unsupported -> "unsupported"
    }

    internal fun decode(value: String): DualCapability? {
        if (value == "unsupported") return DualCapability.Unsupported
        val parts = value.split(SEPARATOR)
        if (parts.size != 3) return null
        val frontId = parts[1].takeIf { it != "-" }
        val backId = parts[2].takeIf { it != "-" }
        return when (parts[0]) {
            "concurrent" -> {
                val front = frontId ?: return null
                val back = backId ?: return null
                DualCapability.Concurrent(front, back)
            }
            "sequential" -> DualCapability.SequentialOnly(frontId, backId)
            else -> null
        }
    }
}
