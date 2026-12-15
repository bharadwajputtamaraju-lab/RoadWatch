package com.roadwatch.app.domain.vision

import com.roadwatch.app.domain.model.ViolationType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TrafficVisionRulesEngineTest {

    @Test
    fun `detects triple riding when 3 persons cluster on a single motorcycle`() {
        val bike = TrafficVisionRulesEngine.DetectedObject(
            label = "motorcycle",
            score = 0.85f,
            box = TrafficVisionRulesEngine.NormBox(0.35f, 0.55f, 0.65f, 0.85f)
        )
        val p1 = TrafficVisionRulesEngine.DetectedObject(
            label = "person",
            score = 0.80f,
            box = TrafficVisionRulesEngine.NormBox(0.38f, 0.35f, 0.48f, 0.75f)
        )
        val p2 = TrafficVisionRulesEngine.DetectedObject(
            label = "person",
            score = 0.78f,
            box = TrafficVisionRulesEngine.NormBox(0.46f, 0.36f, 0.56f, 0.75f)
        )
        val p3 = TrafficVisionRulesEngine.DetectedObject(
            label = "person",
            score = 0.75f,
            box = TrafficVisionRulesEngine.NormBox(0.54f, 0.38f, 0.64f, 0.76f)
        )

        val hit = TrafficVisionRulesEngine.evaluateFrame(
            TrafficVisionRulesEngine.FrameVisionInput(
                timestampMs = 5_000L,
                objects = listOf(bike, p1, p2, p3),
                faceBoxes = emptyList(),
                trafficLightState = TrafficVisionRulesEngine.TrafficLightState.UNKNOWN,
                egoSpeedKmh = 10f,
                plateDetected = true
            )
        )

        assertNotNull(hit)
        assertEquals(ViolationType.TRIPLE_RIDING, hit?.violationType)
    }

    @Test
    fun `detects no helmet when face sits inside motorcycle rider head zone and ignores pedestrians`() {
        val bike = TrafficVisionRulesEngine.DetectedObject(
            label = "motorcycle",
            score = 0.88f,
            box = TrafficVisionRulesEngine.NormBox(0.40f, 0.55f, 0.60f, 0.85f)
        )
        val rider = TrafficVisionRulesEngine.DetectedObject(
            label = "person",
            score = 0.84f,
            box = TrafficVisionRulesEngine.NormBox(0.44f, 0.32f, 0.56f, 0.76f)
        )
        val riderFace = TrafficVisionRulesEngine.NormBox(0.47f, 0.34f, 0.53f, 0.43f)

        val riderHit = TrafficVisionRulesEngine.evaluateFrame(
            TrafficVisionRulesEngine.FrameVisionInput(
                timestampMs = 6_000L,
                objects = listOf(bike, rider),
                faceBoxes = listOf(riderFace),
                trafficLightState = TrafficVisionRulesEngine.TrafficLightState.UNKNOWN,
                egoSpeedKmh = 8f,
                plateDetected = true
            )
        )
        assertNotNull(riderHit)
        assertEquals(ViolationType.NO_HELMET, riderHit?.violationType)

        // Pedestrian on sidewalk with visible face but NO motorcycle -> must NOT trigger NO_HELMET!
        val pedestrianHit = TrafficVisionRulesEngine.evaluateFrame(
            TrafficVisionRulesEngine.FrameVisionInput(
                timestampMs = 7_000L,
                objects = listOf(rider),
                faceBoxes = listOf(riderFace),
                trafficLightState = TrafficVisionRulesEngine.TrafficLightState.UNKNOWN,
                egoSpeedKmh = 8f,
                plateDetected = false
            )
        )
        assertNull(pedestrianHit)
    }

    @Test
    fun `detects red-light signal jump when ego is stopped and vehicle crosses under red signal`() {
        val prev = TrafficVisionRulesEngine.FrameVisionInput(
            timestampMs = 10_000L,
            objects = listOf(
                TrafficVisionRulesEngine.DetectedObject(
                    label = "car",
                    score = 0.82f,
                    box = TrafficVisionRulesEngine.NormBox(0.20f, 0.45f, 0.36f, 0.65f)
                )
            ),
            faceBoxes = emptyList(),
            trafficLightState = TrafficVisionRulesEngine.TrafficLightState.RED,
            egoSpeedKmh = 0f,
            plateDetected = false
        )
        val cur = TrafficVisionRulesEngine.FrameVisionInput(
            timestampMs = 11_000L,
            objects = listOf(
                TrafficVisionRulesEngine.DetectedObject(
                    label = "car",
                    score = 0.85f,
                    box = TrafficVisionRulesEngine.NormBox(0.45f, 0.45f, 0.61f, 0.65f)
                )
            ),
            faceBoxes = emptyList(),
            trafficLightState = TrafficVisionRulesEngine.TrafficLightState.RED,
            egoSpeedKmh = 0f,
            plateDetected = true
        )

        val hit = TrafficVisionRulesEngine.evaluateFrame(cur, prev)
        assertNotNull(hit)
        assertEquals(ViolationType.SIGNAL_JUMP, hit?.violationType)
    }

    @Test
    fun `detects mobile phone use while riding two-wheeler`() {
        val bike = TrafficVisionRulesEngine.DetectedObject(
            label = "motorcycle",
            score = 0.80f,
            box = TrafficVisionRulesEngine.NormBox(0.40f, 0.55f, 0.60f, 0.85f)
        )
        val rider = TrafficVisionRulesEngine.DetectedObject(
            label = "person",
            score = 0.82f,
            box = TrafficVisionRulesEngine.NormBox(0.44f, 0.32f, 0.56f, 0.76f)
        )
        val phone = TrafficVisionRulesEngine.DetectedObject(
            label = "cell phone",
            score = 0.65f,
            box = TrafficVisionRulesEngine.NormBox(0.48f, 0.40f, 0.53f, 0.48f)
        )

        val hit = TrafficVisionRulesEngine.evaluateFrame(
            TrafficVisionRulesEngine.FrameVisionInput(
                timestampMs = 12_000L,
                objects = listOf(bike, rider, phone),
                faceBoxes = emptyList(),
                trafficLightState = TrafficVisionRulesEngine.TrafficLightState.UNKNOWN,
                egoSpeedKmh = 15f,
                plateDetected = true
            )
        )
        assertNotNull(hit)
        assertEquals(ViolationType.MOBILE_PHONE, hit?.violationType)
    }

    @Test
    fun `detects footpath riding on far-left India LHT curb strip during slow traffic`() {
        val curbBike = TrafficVisionRulesEngine.DetectedObject(
            label = "motorcycle",
            score = 0.79f,
            box = TrafficVisionRulesEngine.NormBox(0.03f, 0.52f, 0.17f, 0.78f)
        )

        val hit = TrafficVisionRulesEngine.evaluateFrame(
            TrafficVisionRulesEngine.FrameVisionInput(
                timestampMs = 15_000L,
                objects = listOf(curbBike),
                faceBoxes = emptyList(),
                trafficLightState = TrafficVisionRulesEngine.TrafficLightState.UNKNOWN,
                egoSpeedKmh = 6f,
                plateDetected = true
            )
        )
        assertNotNull(hit)
        assertEquals(ViolationType.FOOTPATH_RIDING, hit?.violationType)
    }
}
