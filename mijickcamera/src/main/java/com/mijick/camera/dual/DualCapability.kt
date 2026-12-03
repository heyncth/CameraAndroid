package com.mijick.camera.dual

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build

/**
 * What this device can do with front + back cameras (`docs/dual_photo.md` §5.1).
 *
 * Sequential capture only: both cameras must be present, nothing else. The concurrent tier was
 * dropped — every device with a front and a back camera can capture them one after the other.
 */
sealed interface DualCapability {
    /** One shutter, two sequential captures. */
    data class SequentialOnly(val frontId: String?, val backId: String?) : DualCapability

    /** No front/back pair: the dual screen must not open. */
    data object Unsupported : DualCapability
}

/** Lens facing in a form the pure selectors can use without `android.hardware` types. */
internal enum class LensFacing { FRONT, BACK, OTHER }

/** One physical camera as reported by Camera2. */
internal data class CameraRef(val id: String, val facing: LensFacing)

/**
 * Detects the capture tier and remembers the answer per device, so the probe does not run on every
 * launch.
 */
internal object DualCapabilityDetector {

    private const val PREFS = "mijick_dual_capability"

    /** Bump when the detection rules change, so an app update re-probes every device. */
    private const val CACHE_VERSION = 3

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

    // ------------------------------------------------------------------- IO

    fun detect(context: Context): DualCapability {
        val key = cacheKey()
        memoryCache[key]?.let { return it }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString(key, null)?.let { stored ->
            decode(stored)?.let { restored ->
                memoryCache[key] = restored
                return restored
            }
        }

        val capability = probe(context)
        memoryCache[key] = capability
        prefs.edit().putString(key, encode(capability)).apply()
        return capability
    }

    /** Forgets the cached probe (used by the "Try again" action on the unsupported screen). */
    fun clearCache(context: Context) {
        val key = cacheKey()
        memoryCache.remove(key)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(key).apply()
    }

    private fun probe(context: Context): DualCapability {
        val cameras = physicalCameras(context)
        val front = cameras.firstOrNull { it.facing == LensFacing.FRONT }
        val back = cameras.firstOrNull { it.facing == LensFacing.BACK }
        return decideSequential(
            hasFront = front != null,
            hasBack = back != null,
            frontId = front?.id,
            backId = back?.id,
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

    // ---------------------------------------------------------------- cache

    private fun cacheKey(): String =
        "${Build.MODEL}|${Build.DEVICE}|${Build.VERSION.SDK_INT}|$CACHE_VERSION"

    internal fun encode(capability: DualCapability): String = when (capability) {
        is DualCapability.SequentialOnly ->
            "sequential$SEPARATOR${capability.frontId ?: "-"}$SEPARATOR${capability.backId ?: "-"}"
        DualCapability.Unsupported -> "unsupported"
    }

    internal fun decode(value: String): DualCapability? {
        if (value == "unsupported") return DualCapability.Unsupported
        val parts = value.split(SEPARATOR)
        if (parts.size != 3) return null
        if (parts[0] != "sequential") return null
        val frontId = parts[1].takeIf { it != "-" }
        val backId = parts[2].takeIf { it != "-" }
        return DualCapability.SequentialOnly(frontId, backId)
    }
}
