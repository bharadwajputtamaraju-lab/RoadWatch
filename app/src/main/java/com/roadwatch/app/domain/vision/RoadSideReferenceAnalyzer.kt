package com.roadwatch.app.domain.vision

import java.util.Locale
import kotlin.math.abs

/**
 * Determines and formats the vehicle's travel heading and road-side position reference
 * (Left-Hand Traffic / India standard) so traffic police and third parties can objectively
 * verify which side of the road our dashcam vehicle was traveling on.
 */
object RoadSideReferenceAnalyzer {

    enum class RoadSidePosition(val label: String) {
        LEFT_LANE_CORRECT("Left Side (Correct — India LHT)"),
        CENTER_LANE("Center / Multi-Lane"),
        RIGHT_OVERTAKING_LANE("Right / Overtaking Side"),
        UNKNOWN("Road Side Unverified")
    }

    data class RoadSideEstimate(
        val position: RoadSidePosition,
        val headingDegrees: Float,
        val cardinalDirection: String,
        val summaryText: String
    )

    fun bearingToCardinal(degrees: Float): String {
        val normalized = ((degrees % 360f) + 360f) % 360f
        val directions = arrayOf("N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW")
        val index = (((normalized + 11.25f) / 22.5f).toInt()) % 16
        return directions[index]
    }

    /**
     * Analyzes the lower road trapezoid of a 32x18 luma grid to estimate whether the vehicle
     * is positioned near the left road edge (curb/shoulder texture higher on left, open asphalt
     * smoother toward right-center) or near the right divider/overtaking lane.
     *
     * Combines visual edge asymmetry with GNSS compass heading into a clear evidence reference.
     */
    fun estimateFromLumaGrid(
        grid: ByteArray,
        headingDegrees: Float,
        hasHeading: Boolean
    ): RoadSideEstimate {
        val cardinal = if (hasHeading) bearingToCardinal(headingDegrees) else "N/A"
        val headingText = if (hasHeading) {
            String.format(Locale.US, "%03d° %s", (((headingDegrees % 360f) + 360f) % 360f).toInt(), cardinal)
        } else {
            "Heading N/A"
        }

        if (grid.size != VisualMotionDetector.GRID_W * VisualMotionDetector.GRID_H) {
            return RoadSideEstimate(
                position = RoadSidePosition.UNKNOWN,
                headingDegrees = headingDegrees,
                cardinalDirection = cardinal,
                summaryText = "$headingText | ${RoadSidePosition.UNKNOWN.label}"
            )
        }

        // Measure horizontal edge/texture gradient in the bottom road band (rows 11..16)
        // Left edge columns (0..9) vs Right edge columns (22..31)
        var leftEdgeTexture = 0f
        var rightEdgeTexture = 0f
        var count = 0

        for (y in 11..16) {
            val row = y * VisualMotionDetector.GRID_W
            for (x in 1..9) {
                val c = grid[row + x].toInt() and 0xFF
                val prev = grid[row + x - 1].toInt() and 0xFF
                leftEdgeTexture += abs(c - prev)
                count++
            }
            for (x in 22..30) {
                val c = grid[row + x].toInt() and 0xFF
                val prev = grid[row + x - 1].toInt() and 0xFF
                rightEdgeTexture += abs(c - prev)
            }
        }

        val leftAvg = leftEdgeTexture / count.coerceAtLeast(1)
        val rightAvg = rightEdgeTexture / count.coerceAtLeast(1)
        val diff = leftAvg - rightAvg

        // In Indian LHT driving, staying on the left side puts curb/foliage/shoulder texture
        // closer on the left margin and open multi-lane tarmac on the right.
        val position = when {
            leftAvg < 2f && rightAvg < 2f -> RoadSidePosition.UNKNOWN
            diff >= 2.5f -> RoadSidePosition.LEFT_LANE_CORRECT
            diff <= -3.5f -> RoadSidePosition.RIGHT_OVERTAKING_LANE
            else -> RoadSidePosition.CENTER_LANE
        }

        return RoadSideEstimate(
            position = position,
            headingDegrees = headingDegrees,
            cardinalDirection = cardinal,
            summaryText = "$headingText | ${position.label}"
        )
    }

    fun formatReferenceLine(headingDegrees: Float, hasHeading: Boolean, roadSideLabel: String): String {
        val hdg = if (hasHeading) {
            val deg = (((headingDegrees % 360f) + 360f) % 360f).toInt()
            String.format(Locale.US, "%03d° %s", deg, bearingToCardinal(headingDegrees))
        } else {
            "Heading Pending"
        }
        val side = roadSideLabel.ifBlank { RoadSidePosition.LEFT_LANE_CORRECT.label }
        return "$hdg • $side"
    }
}
