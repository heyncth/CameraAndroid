package com.mijick.camera.core

/** Formats recorded duration as `m:ss` (e.g. 65 -> "1:05"), mirroring MijickTimer's `MTime.toString()`. */
object RecordingTime {
    fun format(totalSeconds: Int): String {
        val seconds = totalSeconds.coerceAtLeast(0)
        val minutes = seconds / 60
        val rest = seconds % 60
        return "%d:%02d".format(minutes, rest)
    }
}
