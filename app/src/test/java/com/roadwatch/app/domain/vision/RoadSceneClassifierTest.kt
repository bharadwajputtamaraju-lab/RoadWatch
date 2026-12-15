package com.roadwatch.app.domain.vision

import com.roadwatch.app.domain.vision.TrafficVisionRulesEngine.DetectedObject
import com.roadwatch.app.domain.vision.TrafficVisionRulesEngine.NormBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadSceneClassifierTest {

    @Test
    fun pausesStationaryRecordingWhenIndoorObjectsDetectedWithoutVehicles() {
        val objects = listOf(
            DetectedObject(label = "laptop", score = 0.72f, box = NormBox(0.2f, 0.3f, 0.6f, 0.7f)),
            DetectedObject(label = "couch", score = 0.64f, box = NormBox(0.05f, 0.4f, 0.9f, 0.95f))
        )

        val result = RoadSceneClassifier.evaluateScene(
            objects = objects,
            speedKmh = 0f,
            meanLuma = 120f,
            lumaStdDev = 42f
        )

        assertEquals(RoadSceneClassifier.SceneVerdict.INDOOR_NON_ROAD, result.verdict)
        assertTrue(result.shouldPauseStationaryRecording)
        assertFalse(result.hasZoomableVehicle)
    }

    @Test
    fun pausesStationaryRecordingWhenLensIsCoveredOrInPocket() {
        val result = RoadSceneClassifier.evaluateScene(
            objects = emptyList(),
            speedKmh = 0f,
            meanLuma = 6f,
            lumaStdDev = 2f
        )

        assertEquals(RoadSceneClassifier.SceneVerdict.COVERED_OR_POCKET, result.verdict)
        assertTrue(result.shouldPauseStationaryRecording)
        assertFalse(result.hasZoomableVehicle)
    }

    @Test
    fun staysActiveWhenStoppedAtTrafficSignalWithRoadCues() {
        val objects = listOf(
            DetectedObject(label = "car", score = 0.85f, box = NormBox(0.25f, 0.4f, 0.65f, 0.82f)),
            DetectedObject(label = "traffic light", score = 0.60f, box = NormBox(0.45f, 0.08f, 0.52f, 0.22f))
        )

        val result = RoadSceneClassifier.evaluateScene(
            objects = objects,
            speedKmh = 0f,
            meanLuma = 130f,
            lumaStdDev = 48f
        )

        assertEquals(RoadSceneClassifier.SceneVerdict.ACTIVE_ROAD, result.verdict)
        assertFalse(result.shouldPauseStationaryRecording)
        assertTrue(result.hasZoomableVehicle)
    }

    @Test
    fun keepsRecordingQuietEmptyStreetWithoutTriggeringZoom() {
        val result = RoadSceneClassifier.evaluateScene(
            objects = emptyList(),
            speedKmh = 0f,
            meanLuma = 118f,
            lumaStdDev = 36f
        )

        assertEquals(RoadSceneClassifier.SceneVerdict.AMBIGUOUS_OUTDOOR, result.verdict)
        assertFalse(result.shouldPauseStationaryRecording)
        assertFalse(result.hasZoomableVehicle)
    }

    @Test
    fun confirmsActiveRoadWhenVehicleIsMovingEvenWithoutObjects() {
        val result = RoadSceneClassifier.evaluateScene(
            objects = emptyList(),
            speedKmh = 18f,
            meanLuma = 105f,
            lumaStdDev = 30f
        )

        assertEquals(RoadSceneClassifier.SceneVerdict.ACTIVE_ROAD, result.verdict)
        assertFalse(result.shouldPauseStationaryRecording)
        assertFalse(result.hasZoomableVehicle)
    }
}
