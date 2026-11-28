package com.mijick.camera.manager

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.util.Range
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.core.Camera
import com.mijick.camera.core.CameraClamps
import com.mijick.camera.core.CameraExposure
import com.mijick.camera.core.CameraHDRMode
import com.mijick.camera.core.CameraManagerAttributes
import com.mijick.camera.core.buildExposureRequest

/**
 * Real Camera2 interop for settings CameraX does not expose: custom exposure duration / ISO,
 * exposure compensation (target bias), frame rate and HDR. Best effort: unsupported devices
 * fail silently, stored attributes stay authoritative.
 */
internal class Camera2Controls {

    private var camera: Camera? = null
    private var lastAttributes: CameraManagerAttributes? = null

    fun attachTo(camera: Camera?) {
        this.camera = camera
        lastAttributes?.let { apply(it) }
    }

    fun apply(attributes: CameraManagerAttributes) {
        lastAttributes = attributes
        val camera = camera ?: return
        setExposure(attributes.cameraExposure)
        setFrameRate(attributes.frameRate)
        setHdr(attributes.hdrMode)
    }

    fun hasFlashUnit(): Boolean =
        runCatching { camera?.cameraInfo?.hasFlashUnit() == true }.getOrDefault(false)

    fun minExposureSeconds(): Double =
        exposureTimeRange()?.let { it.lower / 1_000_000_000.0 } ?: 0.0

    fun maxExposureSeconds(): Double =
        exposureTimeRange()?.let { it.upper / 1_000_000_000.0 } ?: 0.0

    fun minIso(): Float = sensitivityRange()?.lower?.toFloat() ?: 0f

    fun maxIso(): Float = sensitivityRange()?.upper?.toFloat() ?: 0f

    fun minExposureBias(): Float = compensationRange()?.lower?.toFloat() ?: 0f

    fun maxExposureBias(): Float = compensationRange()?.upper?.toFloat() ?: 0f

    fun availableFpsRanges(): List<ClosedRange<Int>> =
        characteristicOf(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.toList().orEmpty().map { it.lower..it.upper }

    private fun exposureTimeRange(): Range<Long>? =
        characteristicOf(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)

    private fun sensitivityRange(): Range<Int>? =
        characteristicOf(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)

    private fun compensationRange(): Range<Int>? =
        characteristicOf(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)

    private fun <T> characteristicOf(key: CameraCharacteristics.Key<T>): T? {
        val camera = camera ?: return null
        return runCatching { Camera2CameraInfo.from(camera.cameraInfo).getCameraCharacteristic(key) }.getOrNull()
    }

    private fun setExposure(exposure: CameraExposure) {
        val request = buildExposureRequest(
            exposure = exposure,
            exposureRangeNs = exposureTimeRange()?.let { it.lower..it.upper },
            sensitivityRange = sensitivityRange()?.let { it.lower..it.upper },
            compensationStep =
                characteristicOf(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)
                    ?.toFloat() ?: 0f,
            compensationRange = compensationRange()?.let { it.lower..it.upper },
        )

        val options = mutableMapOf<CaptureRequest.Key<*>, Any>()
        when (request.autoExposureEnabled) {
            false -> options[CaptureRequest.CONTROL_AE_MODE] = CaptureRequest.CONTROL_AE_MODE_OFF
            true -> options[CaptureRequest.CONTROL_AE_MODE] = CaptureRequest.CONTROL_AE_MODE_ON
            null -> Unit
        }
        request.exposureTimeNs?.let { options[CaptureRequest.SENSOR_EXPOSURE_TIME] = it }
        request.sensitivity?.let { options[CaptureRequest.SENSOR_SENSITIVITY] = it }
        request.compensationIndex
            ?.let { options[CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION] = it }
        setOptions(options)
    }

    private fun setFrameRate(frameRate: Int) {
        val available = availableFpsRanges()
        if (available.isEmpty()) return
        // Only ever emit a range the device listed: a narrowed (effective, effective) request can
        // be one it has never advertised, and Camera2 rejects it without raising.
        val chosen = CameraClamps.fpsRange(frameRate, available) ?: return
        setOptions(
            mapOf(
                CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE to Range(chosen.start, chosen.endInclusive),
            ),
        )
    }

    private fun setHdr(hdrMode: CameraHDRMode) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val value = when (hdrMode) {
            CameraHDRMode.OFF -> 1
            CameraHDRMode.ON -> 2
            CameraHDRMode.AUTO -> return
        }
        try {
            @Suppress("UNCHECKED_CAST")
            val key = CaptureRequest.Key("CONTROL_VIDEO_HDR_MODE", Int::class.javaObjectType)
            setOptions(mapOf(key to value))
        } catch (_: Throwable) {
        }
    }

    private fun setOptions(options: Map<CaptureRequest.Key<*>, Any>) {
        if (options.isEmpty()) return
        val camera = camera ?: return
        runCatching {
            val builder = CaptureRequestOptions.Builder()
            options.forEach { (key, value) ->
                @Suppress("UNCHECKED_CAST")
                builder.setCaptureRequestOption(key as CaptureRequest.Key<Any>, value)
            }
            Camera2CameraControl.from(camera.cameraControl)
                .setCaptureRequestOptions(builder.build())
        }
    }
}
