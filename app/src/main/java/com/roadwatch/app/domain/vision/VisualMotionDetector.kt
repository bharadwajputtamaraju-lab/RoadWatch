package com.roadwatch.app.domain.vision

import com.roadwatch.app.domain.model.SensitivityLevel
import kotlin.math.abs

/**
 * Tier 1 — Road-tuned Ego-Motion-Compensated Visual Cut-In & Looming Detector.
 *
 * Key real-world improvements over whole-zone averaging:
 * 1. Subtracts the frame's global median pixel difference (ego-motion compensation) so normal
 *    forward driving flow, tree shadows, and mount vibration are cancelled out.
 * 2. Computes the Top-15% localized peak patch energy inside the road corridor (rows 5..15) so
 *    a motorcycle or car cutting in at 0.6x wide-angle (occupying 8–15% of the frame) is detected
 *    reliably instead of getting diluted across the entire frame.
 * 3. Rejects uniform global exposure flashes (e.g., exiting a tunnel or phone camera auto-exposure).
 */
class VisualMotionDetector(
    private var sensitivity: SensitivityLevel = SensitivityLevel.MEDIUM,
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS
) {
    companion object {
        const val GRID_W = 32
        const val GRID_H = 18
        const val DEFAULT_COOLDOWN_MS = 20_000L
        private const val WARMUP_FRAMES = 3
    }

    data class MotionAlert(
        val localizedPeakDelta: Float,
        val globalMedianDelta: Float,
        val reason: String,
        val timestampMillis: Long
    )

    private var prevGrid: ByteArray? = null
    private var baselineLocalizedPeak: Float = 0f
    private var framesProcessed: Int = 0
    private var consecutiveSpikes: Int = 0
    private var lastAlertTimeMs: Long = Long.MIN_VALUE

    fun setSensitivity(level: SensitivityLevel) {
        sensitivity = level
    }

    fun reset() {
        prevGrid = null
        baselineLocalizedPeak = 0f
        framesProcessed = 0
        consecutiveSpikes = 0
        lastAlertTimeMs = Long.MIN_VALUE
    }

    fun onLumaGrid(grid: ByteArray, timestampMillis: Long): MotionAlert? {
        if (grid.size != GRID_W * GRID_H) return null

        val previous = prevGrid
        prevGrid = grid.copyOf()
        framesProcessed++
        if (previous == null) return null

        // Collect pixel diffs across road corridor (rows 5..15, all 32 cols = 352 cells)
        val roadDiffs = IntArray(11 * GRID_W)
        val centerDiffs = IntArray(11 * 16) // center road corridor cols 8..23
        var roadIdx = 0
        var centerIdx = 0
        var leftSum = 0L
        var rightSum = 0L
        var sideCount = 0

        for (y in 5..15) {
            val rowOffset = y * GRID_W
            for (x in 0 until GRID_W) {
                val cur = grid[rowOffset + x].toInt() and 0xFF
                val old = previous[rowOffset + x].toInt() and 0xFF
                val diff = abs(cur - old)
                roadDiffs[roadIdx++] = diff
                when {
                    x < 8 -> {
                        leftSum += diff
                        sideCount++
                    }
                    x < 24 -> {
                        centerDiffs[centerIdx++] = diff
                    }
                    else -> {
                        rightSum += diff
                    }
                }
            }
        }

        roadDiffs.sort()
        val globalMedian = roadDiffs[roadDiffs.size / 2].toFloat()

        // Ego-motion compensated localized top-15% peak inside the forward road corridor
        centerDiffs.sort()
        val topCount = (centerDiffs.size * 0.15f).toInt().coerceAtLeast(12)
        var topSum = 0L
        for (i in (centerDiffs.size - topCount) until centerDiffs.size) {
            topSum += centerDiffs[i]
        }
        val rawCenterPeak = topSum.toFloat() / topCount.toFloat()
        val localizedPeakDelta = (rawCenterPeak - globalMedian).coerceAtLeast(0f)

        val leftAvg = leftSum.toFloat() / sideCount.coerceAtLeast(1)
        val rightAvg = rightSum.toFloat() / sideCount.coerceAtLeast(1)

        if (framesProcessed <= WARMUP_FRAMES) {
            baselineLocalizedPeak = if (baselineLocalizedPeak == 0f) {
                localizedPeakDelta
            } else {
                baselineLocalizedPeak * 0.65f + localizedPeakDelta * 0.35f
            }
            return null
        }

        // Reject global exposure / tunnel flash where median jumps uniformly across the entire frame
        val isUniformExposureFlash = globalMedian > 35f && localizedPeakDelta < 18f

        val (minLocalizedThreshold, spikeRatio, requiredConsecutive) = when (sensitivity) {
            SensitivityLevel.LOW -> Triple(38f, 2.2f, 2)
            SensitivityLevel.MEDIUM -> Triple(26f, 1.8f, 2)
            SensitivityLevel.HIGH -> Triple(18f, 1.5f, 1)
        }

        val dynamicThreshold = maxOf(minLocalizedThreshold, baselineLocalizedPeak * spikeRatio)
        val inCooldown = lastAlertTimeMs != Long.MIN_VALUE &&
            (timestampMillis - lastAlertTimeMs) < cooldownMs

        if (!isUniformExposureFlash && localizedPeakDelta >= dynamicThreshold && !inCooldown) {
            consecutiveSpikes++
            if (consecutiveSpikes >= requiredConsecutive) {
                lastAlertTimeMs = timestampMillis
                consecutiveSpikes = 0
                val sideBias = abs(leftAvg - rightAvg) > 10f
                val reason = if (sideBias) {
                    "Localized lateral lane cut-in detected"
                } else {
                    "Rapid oncoming/looming vehicle detected"
                }
                return MotionAlert(
                    localizedPeakDelta = localizedPeakDelta,
                    globalMedianDelta = globalMedian,
                    reason = reason,
                    timestampMillis = timestampMillis
                )
            }
        } else {
            consecutiveSpikes = 0
            baselineLocalizedPeak = baselineLocalizedPeak * 0.85f + localizedPeakDelta * 0.15f
        }

        return null
    }
}
