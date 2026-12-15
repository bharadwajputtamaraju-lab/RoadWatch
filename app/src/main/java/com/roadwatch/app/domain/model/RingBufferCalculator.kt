package com.roadwatch.app.domain.model

import java.util.Locale

/**
 * Estimates continuous ring-buffer recording duration and storage needed for long road trips
 * (including 8-hour highway drives) across 480p SD, 720p HD, and 1080p Full HD.
 */
object RingBufferCalculator {

    val SUPPORTED_RING_GB_OPTIONS = listOf(1, 2, 4, 8, 16)

    // Typical CameraX hardware H.264 + AAC bitrates (Megabits per second)
    fun estimatedBitrateMbps(quality: VideoQualityOption): Double = when (quality) {
        VideoQualityOption.SD_480P -> 1.8
        VideoQualityOption.HD_720P -> 4.0
        VideoQualityOption.FHD_1080P -> 8.0
    }

    /**
     * Gigabytes consumed per hour of continuous recording (including tiny 1 Hz telemetry sidecar).
     */
    fun gbPerHour(quality: VideoQualityOption): Double {
        val mbps = estimatedBitrateMbps(quality)
        // Mbps / 8 = MB/s -> * 3600 / 1024 = GB/hr
        return (mbps / 8.0) * 3600.0 / 1024.0
    }

    /**
     * Continuous driving hours stored inside [ringSizeGb] before the oldest chunk rolls over.
     */
    fun estimatedHoursForRing(quality: VideoQualityOption, ringSizeGb: Int): Double {
        val rate = gbPerHour(quality)
        if (rate <= 0.0 || ringSizeGb <= 0) return 0.0
        return ringSizeGb.toDouble() / rate
    }

    /**
     * Total storage (GB) required to hold an uninterrupted [driveHours]-hour drive without rollover.
     */
    fun storageNeededGb(quality: VideoQualityOption, driveHours: Double): Double =
        gbPerHour(quality) * driveHours

    fun formatDurationSummary(quality: VideoQualityOption, ringSizeGb: Int): String {
        val hours = estimatedHoursForRing(quality, ringSizeGb)
        return if (hours < 1.0) {
            val mins = (hours * 60.0).toInt().coerceAtLeast(1)
            "~$mins min continuous"
        } else {
            String.format(Locale.US, "~%.1f hrs continuous", hours)
        }
    }

    fun formatEightHourCallout(quality: VideoQualityOption, ringSizeGb: Int): String {
        val needed8h = storageNeededGb(quality, 8.0)
        val coveredHrs = estimatedHoursForRing(quality, ringSizeGb)
        return if (coveredHrs >= 8.0) {
            String.format(
                Locale.US,
                "Covers a full 8-hr drive at %s (~%.1f GB needed).",
                quality.shortLabel,
                needed8h
            )
        } else {
            String.format(
                Locale.US,
                "8-hr uninterrupted drive at %s needs ~%.1f GB. Your %d GB ring holds %s — enable Charging Background Scan to recycle & save violations continuously.",
                quality.shortLabel,
                needed8h,
                ringSizeGb,
                formatDurationSummary(quality, ringSizeGb)
            )
        }
    }
}
