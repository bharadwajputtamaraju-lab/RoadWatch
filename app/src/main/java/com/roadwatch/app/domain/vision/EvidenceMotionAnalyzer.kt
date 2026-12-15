package com.roadwatch.app.domain.vision

import com.roadwatch.app.domain.model.ViolationType
import java.util.Locale

/**
 * Tracks bounded, image-space observations for exact normalized plate identities.
 *
 * These pixel-space rates are not calibrated measurements: they cannot establish target speed,
 * collision risk, camera motion, or a traffic offence.
 */
class EvidenceMotionAnalyzer {
    data class Observation(
        val plate: String,
        val timestampUs: Long,
        val centerX: Float,
        val width: Float
    )

    /**
     * Rates are changes in normalized frame coordinates/plate width per elapsed second,
     * not real-world motion measurements.
     */
    data class Motion(
        val plate: String,
        val lateralFrameWidthsPerSecond: Float,
        val expansionPerSecond: Float
    )

    private val tracks = LinkedHashMap<String, ArrayDeque<Observation>>()

    /**
     * Adds one valid sample. Plate matching is case-insensitive and ignores whitespace only;
     * punctuation and all other characters remain part of the exact identity.
     */
    fun observe(observation: Observation) {
        val identity = normalizePlate(observation.plate) ?: return
        if (!observation.isValid()) return

        val points = tracks[identity]
        val previous = points?.lastOrNull()
        // A per-plate clock must be strictly increasing. Reject without changing that track.
        if (previous != null && observation.timestampUs <= previous.timestampUs) return

        // Expire only tracks that are older than this sample; late samples cannot age other tracks.
        tracks.entries.removeAll { (_, track) ->
            val lastTimestamp = track.last().timestampUs
            observation.timestampUs >= lastTimestamp &&
                observation.timestampUs - lastTimestamp > MAX_GAP_US
        }

        val activePoints = tracks[identity]
        if (activePoints == null) {
            makeRoomForTrack()
            tracks[identity] = ArrayDeque<Observation>().apply { addLast(observation) }
            return
        }

        val last = activePoints.last()
        if (observation.timestampUs - last.timestampUs > MAX_GAP_US ||
            isDiscontinuous(last, observation)
        ) {
            activePoints.clear()
        }

        activePoints.addLast(observation)
        while (activePoints.size > MAX_OBSERVATIONS_PER_TRACK) {
            activePoints.removeFirst()
        }
    }

    /** Returns rates only after at least three continuous observations for [plate]. */
    fun motionFor(plate: String): Motion? {
        val identity = normalizePlate(plate) ?: return null
        val points = tracks[identity] ?: return null
        if (points.size < MIN_CONTINUOUS_OBSERVATIONS) return null

        val first = points.first()
        val last = points.last()
        val elapsedUs = last.timestampUs - first.timestampUs
        if (elapsedUs <= 0L) return null

        val elapsedSeconds = elapsedUs / MICROS_PER_SECOND
        val firstWidth = first.width.toDouble()
        val lateralRate = (last.centerX.toDouble() - first.centerX.toDouble()) / elapsedSeconds
        val expansionRate = ((last.width.toDouble() - firstWidth) / firstWidth) / elapsedSeconds
        return Motion(
            plate = identity,
            lateralFrameWidthsPerSecond = lateralRate.toFloat(),
            expansionPerSecond = expansionRate.toFloat()
        )
    }

    /**
     * This analyzer deliberately makes no offence-category claim. Even with sufficient
     * observations, callers must review the original evidence and any separately calibrated data.
     */
    fun suggestion(plate: String?): ViolationHeuristicAnalyzer.ViolationSuggestion {
        val hasMotion = plate?.let(::motionFor) != null
        val observation = if (hasMotion) {
            "Continuous same-plate image-space change observed; camera motion is not calibrated. "
        } else {
            "Insufficient continuous same-plate observations. "
        }
        return ViolationHeuristicAnalyzer.ViolationSuggestion(
            violationType = ViolationType.UNREVIEWED,
            confidencePercent = 0,
            reasoning = observation +
                "Target speed, collision risk, wrong-side driving, helmet use, signal compliance, and fault are not established. Review the original video."
        )
    }

    private fun makeRoomForTrack() {
        if (tracks.size >= MAX_TRACKS) {
            // LinkedHashMap preserves insertion order; evict the oldest bounded track.
            tracks.remove(tracks.keys.first())
        }
    }

    private fun isDiscontinuous(previous: Observation, current: Observation): Boolean {
        val centerShift = kotlin.math.abs(current.centerX - previous.centerX)
        val widthRatio = current.width / previous.width
        return centerShift > MAX_CENTER_SHIFT || widthRatio !in MIN_WIDTH_RATIO..MAX_WIDTH_RATIO
    }

    private fun Observation.isValid(): Boolean =
        timestampUs >= 0L &&
            centerX.isFinite() && centerX in 0f..1f &&
            width.isFinite() && width in MIN_PLATE_WIDTH..1f

    private fun normalizePlate(plate: String): String? {
        if (plate.length > MAX_RAW_PLATE_LENGTH) return null
        val normalized = plate.trim()
            .filterNot { it.isWhitespace() }
            .uppercase(Locale.ROOT)
        if (normalized.isEmpty() || normalized.length > MAX_PLATE_LENGTH ||
            normalized.any { Character.isISOControl(it) }
        ) return null
        return normalized
    }

    companion object {
        private const val MIN_CONTINUOUS_OBSERVATIONS = 3
        private const val MAX_OBSERVATIONS_PER_TRACK = 8
        private const val MAX_TRACKS = 16
        private const val MAX_PLATE_LENGTH = 32
        private const val MAX_RAW_PLATE_LENGTH = 64
        private const val MAX_GAP_US = 2_500_000L
        private const val MICROS_PER_SECOND = 1_000_000.0
        private const val MIN_PLATE_WIDTH = 0.005f
        private const val MAX_CENTER_SHIFT = 0.25f
        private const val MIN_WIDTH_RATIO = 0.5f
        private const val MAX_WIDTH_RATIO = 2f
    }
}
