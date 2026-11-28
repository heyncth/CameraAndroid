package com.mijick.camera.dual.engine

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager

/**
 * Reads `SENSOR_INFO_TIMESTAMP_SOURCE` straight from Camera2 by camera id.
 *
 * Called once per camera at bind time: it is an IPC round trip, and the value cannot change while a
 * session is open.
 */
internal fun readTimestampSource(context: Context, cameraId: String?): TimestampSource {
    if (cameraId == null) return TimestampSource.UNKNOWN
    return runCatching {
        val cameraManager = context.getSystemService(CameraManager::class.java)
            ?: return TimestampSource.UNKNOWN
        val value = cameraManager.getCameraCharacteristics(cameraId)
            .get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE)
        if (value == CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME) {
            TimestampSource.REALTIME
        } else {
            TimestampSource.UNKNOWN
        }
    }.getOrDefault(TimestampSource.UNKNOWN)
}
