package com.roadwatch.app.domain.vision

import com.roadwatch.app.domain.model.ViolationType
import kotlin.math.max
import kotlin.math.min

/**
 * Phase 2 — Pure Kotlin On-Device Indian Traffic Violation Rules Engine.
 *
 * Consumes TFLite EfficientDet-Lite0 object detections (motorcycle, person, car, bus, truck,
 * traffic light, cell phone) fused with ML Kit Face bounding boxes, Traffic Light lamp color,
 * and ego speed to detect real violations even in 5 km/h city jams and red-light stops:
 *  - Triple Riding (MV Act Sec. 128 / 194C)
 *  - No Helmet on Two-Wheeler (MV Act Sec. 129 / 194D)
 *  - Mobile Phone While Riding/Driving (MV Act Sec. 184)
 *  - Red Light / Signal Jump (MV Act Sec. 119 / 177 / 184)
 *  - Footpath Riding in India LHT (MV Act Sec. 184)
 */
object TrafficVisionRulesEngine {

    enum class TrafficLightState {
        RED,
        GREEN,
        UNKNOWN
    }

    data class NormBox(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float
    ) {
        val width: Float get() = (right - left).coerceAtLeast(0f)
        val height: Float get() = (bottom - top).coerceAtLeast(0f)
        val centerX: Float get() = (left + right) / 2f
        val centerY: Float get() = (top + bottom) / 2f
        val area: Float get() = width * height
    }

    data class DetectedObject(
        val label: String, // lowercase COCO label: motorcycle, person, car, bus, truck, traffic light, cell phone
        val score: Float,
        val box: NormBox
    )

    data class FrameVisionInput(
        val timestampMs: Long,
        val objects: List<DetectedObject>,
        val faceBoxes: List<NormBox>,
        val trafficLightState: TrafficLightState,
        val egoSpeedKmh: Float,
        val plateDetected: Boolean
    )

    data class VisionViolationHit(
        val violationType: ViolationType,
        val confidencePercent: Int,
        val reasoning: String,
        val timestampMs: Long
    )

    fun evaluateFrame(input: FrameVisionInput, previousFrame: FrameVisionInput? = null): VisionViolationHit? {
        val motorcycles = input.objects.filter { it.label == "motorcycle" && it.score >= 0.35f }
        val persons = input.objects.filter { it.label == "person" && it.score >= 0.35f }
        val phones = input.objects.filter { it.label == "cell phone" && it.score >= 0.35f }
        val vehicles = input.objects.filter {
            it.label in setOf("motorcycle", "car", "bus", "truck") && it.score >= 0.38f
        }

        // 1. TRIPLE RIDING (MV Act Sec. 128 / 194C): 3+ distinct persons clustered on 1 motorcycle
        for (bike in motorcycles) {
            val riderZone = expandRiderZone(bike.box)
            val ridersOnBike = persons.filter { person ->
                horizontalOverlapRatio(person.box, riderZone) >= 0.35f &&
                    verticalOverlapRatio(person.box, riderZone) >= 0.25f
            }
            if (ridersOnBike.size >= 3) {
                return VisionViolationHit(
                    violationType = ViolationType.TRIPLE_RIDING,
                    confidencePercent = 88,
                    reasoning = "TFLite AI detected ${ridersOnBike.size} riders clustered on a single two-wheeler (${ViolationType.TRIPLE_RIDING.mvActSection}).",
                    timestampMs = input.timestampMs
                )
            }
        }

        // 2. MOBILE PHONE WHILE RIDING / DRIVING (MV Act Sec. 184)
        if (phones.isNotEmpty() && (motorcycles.isNotEmpty() || input.egoSpeedKmh >= 5f)) {
            for (phone in phones) {
                val nearRiderOrDriver = persons.any { p ->
                    val expanded = NormBox(
                        (p.box.left - 0.05f).coerceAtLeast(0f),
                        (p.box.top - 0.05f).coerceAtLeast(0f),
                        (p.box.right + 0.05f).coerceAtMost(1f),
                        (p.box.bottom + 0.05f).coerceAtMost(1f)
                    )
                    intersects(phone.box, expanded) &&
                        motorcycles.any { bike -> intersects(p.box, expandRiderZone(bike.box)) }
                }
                if (nearRiderOrDriver) {
                    return VisionViolationHit(
                        violationType = ViolationType.MOBILE_PHONE,
                        confidencePercent = 82,
                        reasoning = "TFLite AI detected handheld mobile phone use by two-wheeler rider (${ViolationType.MOBILE_PHONE.mvActSection}).",
                        timestampMs = input.timestampMs
                    )
                }
            }
        }

        // 3. NO HELMET ON TWO-WHEELER (MV Act Sec. 129 / 194D):
        // Face box confirmed inside the upper head region of a person riding a motorcycle!
        // (Completely ignores sidewalk pedestrians not on a motorcycle.)
        if (input.faceBoxes.isNotEmpty() && motorcycles.isNotEmpty()) {
            for (bike in motorcycles) {
                val riderZone = expandRiderZone(bike.box)
                val riders = persons.filter { person ->
                    horizontalOverlapRatio(person.box, riderZone) >= 0.35f &&
                        verticalOverlapRatio(person.box, riderZone) >= 0.25f
                }
                for (rider in riders) {
                    val headZone = NormBox(
                        left = rider.box.left,
                        top = rider.box.top,
                        right = rider.box.right,
                        bottom = rider.box.top + rider.box.height * 0.48f
                    )
                    val unhelmetedFace = input.faceBoxes.any { face ->
                        face.centerX in headZone.left..headZone.right &&
                            face.centerY in headZone.top..headZone.bottom
                    }
                    if (unhelmetedFace) {
                        return VisionViolationHit(
                            violationType = ViolationType.NO_HELMET,
                            confidencePercent = 86,
                            reasoning = "TFLite motorcycle + rider confirmed with visible unhelmeted face (${ViolationType.NO_HELMET.mvActSection}).",
                            timestampMs = input.timestampMs
                        )
                    }
                }
            }
        }

        // 4. RED LIGHT / SIGNAL JUMP (MV Act Sec. 119 / 177 / 184):
        // Red traffic light detected while ego is stopped (< 5 km/h) AND a vehicle moves across ahead
        if (input.trafficLightState == TrafficLightState.RED &&
            input.egoSpeedKmh < 5.0f &&
            previousFrame != null &&
            vehicles.isNotEmpty()
        ) {
            val prevVehicles = previousFrame.objects.filter {
                it.label in setOf("motorcycle", "car", "bus", "truck") && it.score >= 0.38f
            }
            val crossingVehicle = vehicles.firstOrNull { cur ->
                cur.box.centerY in 0.35f..0.85f &&
                    prevVehicles.any { prev ->
                        prev.label == cur.label &&
                            kotlin.math.abs(cur.box.centerX - prev.box.centerX) >= 0.14f
                    }
            }
            if (crossingVehicle != null) {
                return VisionViolationHit(
                    violationType = ViolationType.SIGNAL_JUMP,
                    confidencePercent = 85,
                    reasoning = "Red signal active while ego stopped and ${crossingVehicle.label} crossed intersection (${ViolationType.SIGNAL_JUMP.mvActSection}).",
                    timestampMs = input.timestampMs
                )
            }
        }

        // 5. FOOTPATH RIDING (India LHT far-left curb zone while crawling in traffic)
        if (input.egoSpeedKmh in 0f..18f && motorcycles.isNotEmpty()) {
            val leftCurbBike = motorcycles.firstOrNull { bike ->
                bike.box.centerX <= 0.18f && bike.box.bottom >= 0.48f && bike.box.width >= 0.06f
            }
            if (leftCurbBike != null) {
                return VisionViolationHit(
                    violationType = ViolationType.FOOTPATH_RIDING,
                    confidencePercent = 78,
                    reasoning = "TFLite AI detected two-wheeler riding in far-left footpath/curb strip during traffic (${ViolationType.FOOTPATH_RIDING.mvActSection}).",
                    timestampMs = input.timestampMs
                )
            }
        }

        return null
    }

    private fun expandRiderZone(bike: NormBox): NormBox = NormBox(
        left = (bike.left - bike.width * 0.18f).coerceAtLeast(0f),
        top = (bike.top - bike.height * 0.65f).coerceAtLeast(0f),
        right = (bike.right + bike.width * 0.18f).coerceAtMost(1f),
        bottom = (bike.bottom + bike.height * 0.05f).coerceAtMost(1f)
    )

    private fun intersects(a: NormBox, b: NormBox): Boolean =
        a.left < b.right && a.right > b.left && a.top < b.bottom && a.bottom > b.top

    private fun horizontalOverlapRatio(inner: NormBox, container: NormBox): Float {
        val overlap = (min(inner.right, container.right) - max(inner.left, container.left)).coerceAtLeast(0f)
        return overlap / inner.width.coerceAtLeast(0.001f)
    }

    private fun verticalOverlapRatio(inner: NormBox, container: NormBox): Float {
        val overlap = (min(inner.bottom, container.bottom) - max(inner.top, container.top)).coerceAtLeast(0f)
        return overlap / inner.height.coerceAtLeast(0.001f)
    }
}
