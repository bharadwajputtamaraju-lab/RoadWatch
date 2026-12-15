package com.roadwatch.app.media

import java.io.File
import java.io.IOException

object InternalScanFailureStore {
    const val RETRY_DELAY_MS = 15 * 60 * 1_000L

    fun markerFor(chunk: File): File =
        File(chunk.parentFile, "${chunk.nameWithoutExtension}.scan-failed")

    fun canAttempt(chunk: File, nowMillis: Long): Boolean {
        val marker = markerFor(chunk)
        if (!marker.exists()) return true
        val age = nowMillis - marker.lastModified()
        return age < 0L || age >= RETRY_DELAY_MS
    }

    fun recordFailure(chunk: File, nowMillis: Long) {
        val marker = markerFor(chunk)
        marker.writeText("analysis_failed\n")
        if (!marker.setLastModified(nowMillis)) throw IOException("Could not timestamp scan failure state.")
    }

    fun clear(chunk: File) {
        val marker = markerFor(chunk)
        if (marker.exists() && !marker.delete()) throw IOException("Could not clear scan failure state.")
    }
}
