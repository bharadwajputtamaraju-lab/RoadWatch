package com.roadwatch.app.domain.vision

import com.roadwatch.app.domain.model.TriggerSource
import com.roadwatch.app.domain.model.ViolationType
import org.junit.Assert.assertEquals
import org.junit.Test

class ViolationHeuristicAnalyzerTest {

    @Test
    fun `classifies rapid head-on plate expansion while moving as wrong side driving`() {
        val track = listOf(
            ViolationHeuristicAnalyzer.TrackPoint(0L, 0.48f, 0.52f, 0.08f, 0.03f),
            ViolationHeuristicAnalyzer.TrackPoint(1_500_000L, 0.50f, 0.55f, 0.16f, 0.06f)
        )
        val suggestion = ViolationHeuristicAnalyzer.analyze(
            plateTrack = track,
            faceDetectedCount = 0,
            egoSpeedKmh = 35f,
            triggerSource = TriggerSource.AUTO_HARD_BRAKE
        )
        assertEquals(ViolationType.WRONG_SIDE, suggestion.violationType)
    }

    @Test
    fun `classifies fast lateral crossing while ego is stopped as signal jump`() {
        val track = listOf(
            ViolationHeuristicAnalyzer.TrackPoint(0L, 0.20f, 0.50f, 0.10f, 0.04f),
            ViolationHeuristicAnalyzer.TrackPoint(1_000_000L, 0.65f, 0.50f, 0.10f, 0.04f)
        )
        val suggestion = ViolationHeuristicAnalyzer.analyze(
            plateTrack = track,
            faceDetectedCount = 0,
            egoSpeedKmh = 0f,
            triggerSource = TriggerSource.MANUAL
        )
        assertEquals(ViolationType.SIGNAL_JUMP, suggestion.violationType)
    }

    @Test
    fun `classifies sharp lateral intrusion while moving as lane cutting`() {
        val track = listOf(
            ViolationHeuristicAnalyzer.TrackPoint(0L, 0.22f, 0.55f, 0.10f, 0.04f),
            ViolationHeuristicAnalyzer.TrackPoint(1_000_000L, 0.50f, 0.55f, 0.12f, 0.05f)
        )
        val suggestion = ViolationHeuristicAnalyzer.analyze(
            plateTrack = track,
            faceDetectedCount = 0,
            egoSpeedKmh = 42f,
            triggerSource = TriggerSource.AUTO_MOTION_CUT_IN
        )
        assertEquals(ViolationType.LANE_CUTTING, suggestion.violationType)
    }

    @Test
    fun `classifies unobstructed face with compact plate footprint as no helmet`() {
        val track = listOf(
            ViolationHeuristicAnalyzer.TrackPoint(0L, 0.50f, 0.62f, 0.07f, 0.03f)
        )
        val suggestion = ViolationHeuristicAnalyzer.analyze(
            plateTrack = track,
            faceDetectedCount = 3,
            egoSpeedKmh = 25f,
            triggerSource = TriggerSource.MANUAL
        )
        assertEquals(ViolationType.NO_HELMET, suggestion.violationType)
    }
}
