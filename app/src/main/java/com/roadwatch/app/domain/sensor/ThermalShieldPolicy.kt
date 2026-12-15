package com.roadwatch.app.domain.sensor

import com.roadwatch.app.domain.model.VideoQualityOption

/**
 * 4-Stage Active Indian-Summer Battery & Thermal Shield (with hysteresis to prevent thrashing):
 * - 38.0°C (AI Shed): Pauses live motion AI & deferred background OCR immediately so CPU/NPU add 0 heat.
 * - 39.0°C (WARM): Forces Eco Screen-Off & steps down to 18 FPS (1080p -> 720p) cleanly at chunk boundary.
 * - 41.5°C (HOT): Steps down to 480p @ 15 FPS (~60% less ISP/encoder heat) cleanly at chunk boundary.
 * - 44.0°C (CRITICAL): Finalizes current chunk & shuts down camera hardware (0 mW) until <= 40.5°C
 *   while keeping ultra-low-power G-sensor Crash SOS (108 / 112) alive.
 */
class ThermalShieldPolicy {

    companion object {
        // Early 38°C AI shedding thresholds (keep recording 100% intact while shedding NPU/ML heat)
        const val AI_SHED_ENTER_C = 38.0f
        const val AI_SHED_EXIT_C = 37.2f

        // Camera stage entry thresholds (rising temperature)
        const val WARM_ENTER_C = 39.0f
        const val HOT_ENTER_C = 41.5f
        const val CRITICAL_ENTER_C = 44.0f

        // Exit hysteresis thresholds (must cool down before stepping back up)
        const val WARM_EXIT_C = 37.5f
        const val HOT_EXIT_C = 39.5f
        const val CRITICAL_EXIT_C = 40.5f
    }

    enum class ThermalStage(
        val label: String,
        val targetFps: Int,
        val forceScreenOff: Boolean,
        val pauseCameraRecording: Boolean
    ) {
        COOL(
            label = "Cool",
            targetFps = 24,
            forceScreenOff = false,
            pauseCameraRecording = false
        ),
        WARM(
            label = "Warm • Eco 18 FPS",
            targetFps = 18,
            forceScreenOff = true,
            pauseCameraRecording = false
        ),
        HOT(
            label = "Hot • 480p 15 FPS Shield",
            targetFps = 15,
            forceScreenOff = true,
            pauseCameraRecording = false
        ),
        CRITICAL_PAUSED(
            label = "Overheat Shield • Camera Off",
            targetFps = 0,
            forceScreenOff = true,
            pauseCameraRecording = true
        )
    }

    data class ThermalDecision(
        val stage: ThermalStage,
        val batteryTempC: Float,
        val effectiveQuality: VideoQualityOption,
        val effectiveTargetFps: Int,
        val pauseCameraHardware: Boolean,
        val forceEcoScreenOff: Boolean,
        val allowLiveAiAndPostOcr: Boolean,
        val allowBackgroundRingScan: Boolean,
        val warningBanner: String?
    )

    private var currentStage: ThermalStage = ThermalStage.COOL
    private var isAiShedActive: Boolean = false

    fun reset() {
        currentStage = ThermalStage.COOL
        isAiShedActive = false
    }

    /**
     * Opt-in internal-testing decision using both battery temperature and OS thermal severity.
     * Unknown readings shed AI and cannot release an existing camera thermal restriction.
     * The legacy [evaluate] method retains its existing behavior.
     */
    fun evaluateProtected(
        snapshot: ResourceProtection.Snapshot,
        requestedQuality: VideoQualityOption,
        ecoFpsCapEnabled: Boolean = true
    ): ThermalDecision {
        val temp = snapshot.batteryTempC?.takeIf { it.isFinite() && it >= -20f && it < 100f }
        val osStatus = snapshot.osThermalStatus?.takeIf { it in 0..6 }
        val unknown = temp == null ||
            (osStatus == null && (snapshot.osThermalStatusRequired || snapshot.osThermalStatus != null))
        val osFloor = when {
            osStatus == null -> Float.NEGATIVE_INFINITY
            osStatus >= 4 -> CRITICAL_ENTER_C
            osStatus >= 3 -> HOT_ENTER_C
            osStatus >= 2 -> WARM_ENTER_C
            osStatus >= 1 -> AI_SHED_ENTER_C
            else -> Float.NEGATIVE_INFINITY
        }
        val unknownFloor = if (unknown) {
            when (currentStage) {
                ThermalStage.CRITICAL_PAUSED -> CRITICAL_EXIT_C + 0.1f
                ThermalStage.HOT -> HOT_EXIT_C + 0.1f
                ThermalStage.WARM -> AI_SHED_ENTER_C
                ThermalStage.COOL -> AI_SHED_ENTER_C
            }
        } else Float.NEGATIVE_INFINITY
        val decision = evaluate(maxOf(temp ?: Float.NEGATIVE_INFINITY, osFloor, unknownFloor), requestedQuality, ecoFpsCapEnabled)
        return decision.copy(
            batteryTempC = temp ?: Float.NaN,
            warningBanner = when {
                unknown -> "Thermal status unavailable — AI paused"
                osFloor > (temp ?: Float.NEGATIVE_INFINITY) -> "OS thermal protection active — ${decision.stage.label}"
                else -> decision.warningBanner
            }
        )
    }

    fun evaluate(
        batteryTempC: Float,
        requestedQuality: VideoQualityOption,
        ecoFpsCapEnabled: Boolean = true
    ): ThermalDecision {
        isAiShedActive = if (isAiShedActive) {
            batteryTempC > AI_SHED_EXIT_C
        } else {
            batteryTempC >= AI_SHED_ENTER_C
        }

        currentStage = when (currentStage) {
            ThermalStage.COOL -> when {
                batteryTempC >= CRITICAL_ENTER_C -> ThermalStage.CRITICAL_PAUSED
                batteryTempC >= HOT_ENTER_C -> ThermalStage.HOT
                batteryTempC >= WARM_ENTER_C -> ThermalStage.WARM
                else -> ThermalStage.COOL
            }
            ThermalStage.WARM -> when {
                batteryTempC >= CRITICAL_ENTER_C -> ThermalStage.CRITICAL_PAUSED
                batteryTempC >= HOT_ENTER_C -> ThermalStage.HOT
                batteryTempC <= WARM_EXIT_C -> ThermalStage.COOL
                else -> ThermalStage.WARM
            }
            ThermalStage.HOT -> when {
                batteryTempC >= CRITICAL_ENTER_C -> ThermalStage.CRITICAL_PAUSED
                batteryTempC <= WARM_EXIT_C -> ThermalStage.COOL
                batteryTempC <= HOT_EXIT_C -> ThermalStage.WARM
                else -> ThermalStage.HOT
            }
            ThermalStage.CRITICAL_PAUSED -> when {
                batteryTempC <= WARM_EXIT_C -> ThermalStage.COOL
                batteryTempC <= CRITICAL_EXIT_C -> ThermalStage.HOT
                else -> ThermalStage.CRITICAL_PAUSED
            }
        }

        val effectiveQuality = when (currentStage) {
            ThermalStage.HOT, ThermalStage.CRITICAL_PAUSED -> VideoQualityOption.SD_480P
            ThermalStage.WARM -> if (requestedQuality == VideoQualityOption.FHD_1080P) {
                VideoQualityOption.HD_720P
            } else {
                requestedQuality
            }
            ThermalStage.COOL -> requestedQuality
        }

        val effectiveFps = when (currentStage) {
            ThermalStage.COOL -> if (ecoFpsCapEnabled) 20 else 30
            ThermalStage.WARM -> 18
            ThermalStage.HOT -> 15
            ThermalStage.CRITICAL_PAUSED -> 0
        }

        val banner = when (currentStage) {
            ThermalStage.COOL -> if (isAiShedActive) {
                "Warm (${batteryTempC.toInt()}°C) — Live AI paused to stay cool; video recording active"
            } else {
                null
            }
            ThermalStage.WARM -> "Warm (${batteryTempC.toInt()}°C) — Screen dimmed & capped to 18 FPS"
            ThermalStage.HOT -> "Hot Windshield (${batteryTempC.toInt()}°C) — 480p 15 FPS Battery Shield active"
            ThermalStage.CRITICAL_PAUSED -> "Battery Shield (${batteryTempC.toInt()}°C) — Camera paused until < 40.5°C (SOS active)"
        }

        val allowAi = !isAiShedActive && currentStage == ThermalStage.COOL

        return ThermalDecision(
            stage = currentStage,
            batteryTempC = batteryTempC,
            effectiveQuality = effectiveQuality,
            effectiveTargetFps = effectiveFps,
            pauseCameraHardware = currentStage.pauseCameraRecording,
            forceEcoScreenOff = currentStage.forceScreenOff,
            allowLiveAiAndPostOcr = allowAi,
            allowBackgroundRingScan = allowAi,
            warningBanner = banner
        )
    }
}
