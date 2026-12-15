package com.roadwatch.app.domain.vision

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.sqrt

/**
 * Pure-Kotlin 1-Frame Road vs. Indoor / Pocket Scene Classifier & Zoom Target Selector.
 *
 * Prevents RoadWatch from recording indoor desks, living rooms, or dark pockets when stationary
 * even if Wi-Fi/GPS Safe Zones are unavailable, and ensures post-processing zoom ONLY targets
 * verified vehicles (never blank road or empty sky).
 */
object RoadSceneClassifier {

    enum class SceneVerdict {
        ACTIVE_ROAD,
        COVERED_OR_POCKET,
        INDOOR_NON_ROAD,
        AMBIGUOUS_OUTDOOR
    }

    data class SceneEvaluation(
        val verdict: SceneVerdict,
        val shouldPauseStationaryRecording: Boolean,
        val hasZoomableVehicle: Boolean,
        val reason: String
    )

    private val ROAD_VEHICLE_LABELS = setOf("car", "motorcycle", "bus", "truck", "bicycle")
    private val ROAD_SIGNAL_LABELS = setOf("traffic light", "stop sign")
    private val STRONG_INDOOR_LABELS = setOf(
        "couch",
        "bed",
        "tv",
        "laptop",
        "keyboard",
        "dining table",
        "refrigerator",
        "microwave",
        "sink"
    )
    private val SOFT_INDOOR_LABELS = setOf("chair", "book", "potted plant")

    fun evaluateScene(
        objects: List<TrafficVisionRulesEngine.DetectedObject>,
        speedKmh: Float,
        meanLuma: Float = 110f,
        lumaStdDev: Float = 35f
    ): SceneEvaluation {
        val roadVehicles = objects.filter { it.label in ROAD_VEHICLE_LABELS && it.score >= 0.35f }
        val roadSignals = objects.filter { it.label in ROAD_SIGNAL_LABELS && it.score >= 0.35f }
        val hasZoomableVehicle = roadVehicles.any { it.label != "bicycle" && it.box.width >= 0.06f }

        // Moving vehicle speed unconditionally confirms road driving
        if (speedKmh >= 10.0f) {
            return SceneEvaluation(
                verdict = SceneVerdict.ACTIVE_ROAD,
                shouldPauseStationaryRecording = false,
                hasZoomableVehicle = hasZoomableVehicle,
                reason = "Vehicle moving (${speedKmh.toInt()} km/h)"
            )
        }

        // Any detected road vehicle or traffic signal confirms real street view (e.g. stopped at traffic light)
        if (roadVehicles.isNotEmpty() || roadSignals.isNotEmpty()) {
            return SceneEvaluation(
                verdict = SceneVerdict.ACTIVE_ROAD,
                shouldPauseStationaryRecording = false,
                hasZoomableVehicle = hasZoomableVehicle,
                reason = "Road scene verified (${roadVehicles.size} vehicle(s))"
            )
        }

        // Stationary + dark/flat covered lens (phone in pocket or face-down on desk)
        if (speedKmh < 5.0f && meanLuma < 15.0f && lumaStdDev < 9.0f) {
            return SceneEvaluation(
                verdict = SceneVerdict.COVERED_OR_POCKET,
                shouldPauseStationaryRecording = true,
                hasZoomableVehicle = false,
                reason = "Covered lens / pocket detected"
            )
        }

        // Stationary + zero road cues + confident indoor furniture/electronics
        if (speedKmh < 5.0f) {
            val strongIndoor = objects.filter { it.label in STRONG_INDOOR_LABELS && it.score >= 0.38f }
            val softIndoor = objects.filter { it.label in SOFT_INDOOR_LABELS && it.score >= 0.38f }
            if (strongIndoor.isNotEmpty() || softIndoor.size >= 2) {
                val topLabel = (strongIndoor.firstOrNull() ?: softIndoor.first()).label
                return SceneEvaluation(
                    verdict = SceneVerdict.INDOOR_NON_ROAD,
                    shouldPauseStationaryRecording = true,
                    hasZoomableVehicle = false,
                    reason = "Indoor scene detected ($topLabel)"
                )
            }
        }

        return SceneEvaluation(
            verdict = SceneVerdict.AMBIGUOUS_OUTDOOR,
            shouldPauseStationaryRecording = false,
            hasZoomableVehicle = false,
            reason = "Quiet / empty street (no zoom target)"
        )
    }

    /**
     * Ultra-fast 24x14 pixel luminance statistics (< 0.3ms on Android) to detect dark/covered lenses.
     */
    fun computeLumaStats(bitmap: Bitmap): Pair<Float, Float> {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return 0f to 0f

        val cols = 24
        val rows = 14
        val stepX = (w / cols).coerceAtLeast(1)
        val stepY = (h / rows).coerceAtLeast(1)

        var sum = 0.0
        var sumSq = 0.0
        var count = 0

        var y = stepY / 2
        while (y < h) {
            var x = stepX / 2
            while (x < w) {
                val px = bitmap.getPixel(x, y)
                val luma = 0.299 * Color.red(px) + 0.587 * Color.green(px) + 0.114 * Color.blue(px)
                sum += luma
                sumSq += luma * luma
                count++
                x += stepX
            }
            y += stepY
        }

        if (count == 0) return 0f to 0f
        val mean = sum / count
        val variance = ((sumSq / count) - (mean * mean)).coerceAtLeast(0.0)
        return mean.toFloat() to sqrt(variance).toFloat()
    }
}
