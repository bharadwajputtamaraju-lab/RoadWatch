package com.roadwatch.app.domain.vision

import com.roadwatch.app.domain.model.TriggerSource
import com.roadwatch.app.domain.model.ViolationType
import kotlin.math.abs

/**
 * Tier 2 — Post-capture on-device violation classifier.
 *
 * Analyzes tracked plate bounding-box trajectory across extracted video frames, ego vehicle speed,
 * visible face detections (for two-wheeler rider helmet checks), and capture trigger source
 * to suggest the most likely Indian traffic violation and explain why.
 */
object ViolationHeuristicAnalyzer {

    data class TrackPoint(
        val timestampUs: Long,
        val centerXNorm: Float, // 0..1 across frame width
        val centerYNorm: Float, // 0..1 across frame height
        val widthNorm: Float,   // plate width / frame width
        val heightNorm: Float   // plate height / frame height
    )

    data class ViolationSuggestion(
        val violationType: ViolationType,
        val confidencePercent: Int,
        val reasoning: String
    )

    fun analyze(
        plateTrack: List<TrackPoint>,
        faceDetectedCount: Int,
        egoSpeedKmh: Float,
        triggerSource: TriggerSource
    ): ViolationSuggestion {
        val sorted = plateTrack.sortedBy { it.timestampUs }

        if (sorted.size >= 2) {
            val first = sorted.first()
            val last = sorted.last()
            val dtSec = ((last.timestampUs - first.timestampUs) / 1_000_000f).coerceAtLeast(0.5f)

            val lateralShift = abs(last.centerXNorm - first.centerXNorm)
            val widthGrowthRatio = if (first.widthNorm > 0.005f) {
                (last.widthNorm - first.widthNorm) / first.widthNorm
            } else {
                0f
            }

            // 1. Rapid head-on loom toward center while ego is moving -> Wrong Side Driving
            if (widthGrowthRatio >= 0.45f &&
                lateralShift < 0.16f &&
                egoSpeedKmh >= 12f &&
                last.centerXNorm in 0.25f..0.75f
            ) {
                return ViolationSuggestion(
                    violationType = ViolationType.WRONG_SIDE,
                    confidencePercent = 82,
                    reasoning = "Rapid head-on plate expansion (+${(widthGrowthRatio * 100).toInt()}%) in forward lane at ${egoSpeedKmh.toInt()} km/h."
                )
            }

            // 2. Ego stopped at junction + fast lateral crossing -> Signal Jump
            if (egoSpeedKmh < 4f && lateralShift >= 0.22f) {
                return ViolationSuggestion(
                    violationType = ViolationType.SIGNAL_JUMP,
                    confidencePercent = 76,
                    reasoning = "Vehicle crossed laterally across frame while your vehicle was stationary."
                )
            }

            // 3. Sharp lateral drift or visual cut-in/swerve -> Lane Cutting / Rash Driving
            if (lateralShift >= 0.16f ||
                triggerSource == TriggerSource.AUTO_MOTION_CUT_IN ||
                triggerSource == TriggerSource.AUTO_SWERVE
            ) {
                return ViolationSuggestion(
                    violationType = ViolationType.LANE_CUTTING,
                    confidencePercent = 84,
                    reasoning = "Lateral lane intrusion detected (${(lateralShift * 100).toInt()}% horizontal shift across ${String.format("%.1f", dtSec)}s)."
                )
            }

            // 4. Barely moving vehicle while ego creeps past -> Illegal Parking / Obstruction
            if (egoSpeedKmh in 0f..8f &&
                lateralShift < 0.05f &&
                abs(widthGrowthRatio) < 0.12f &&
                dtSec >= 2.0f &&
                triggerSource == TriggerSource.MANUAL
            ) {
                return ViolationSuggestion(
                    violationType = ViolationType.ILLEGAL_PARKING,
                    confidencePercent = 72,
                    reasoning = "Stationary target vehicle observed continuously for ${String.format("%.1f", dtSec)}s at low speed."
                )
            }
        }

        // 5. Unobstructed face clearly visible with a small/compact plate (classic two-wheeler no-helmet signal)
        val avgPlateWidth = sorted.map { it.widthNorm }.average().takeIf { !it.isNaN() } ?: 0.0
        if (faceDetectedCount > 0 && avgPlateWidth in 0.03..0.14 && triggerSource != TriggerSource.AUTO_IMPACT) {
            return ViolationSuggestion(
                violationType = ViolationType.NO_HELMET,
                confidencePercent = 74,
                reasoning = "Clear unhelmeted face detected in frame alongside compact plate footprint."
            )
        }

        // 6. Trigger-source fallback heuristics
        return when (triggerSource) {
            TriggerSource.AUTO_IMPACT -> ViolationSuggestion(
                violationType = ViolationType.LANE_CUTTING,
                confidencePercent = 86,
                reasoning = "High-G collision/impact signature recorded by hardware accelerometer."
            )
            TriggerSource.AUTO_HARD_BRAKE -> ViolationSuggestion(
                violationType = ViolationType.LANE_CUTTING,
                confidencePercent = 78,
                reasoning = "Emergency hard braking triggered — likely sudden cut-in or rash maneuver ahead."
            )
            TriggerSource.AUTO_SWERVE,
            TriggerSource.AUTO_MOTION_CUT_IN -> ViolationSuggestion(
                violationType = ViolationType.LANE_CUTTING,
                confidencePercent = 80,
                reasoning = "Visual cut-in / evasive swerve maneuver detected in forward threat zone."
            )
            else -> ViolationSuggestion(
                violationType = ViolationType.LANE_CUTTING,
                confidencePercent = 60,
                reasoning = "Manual/imported capture — confirm violation category before dispatching."
            )
        }
    }
}
