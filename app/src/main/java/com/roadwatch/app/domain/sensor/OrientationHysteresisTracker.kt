package com.roadwatch.app.domain.sensor

import android.view.Surface

/**
 * Maps raw physical device orientation angle (0..359 degrees from OrientationEventListener)
 * into Android Surface rotation constants (ROTATION_0, ROTATION_90, ROTATION_180, ROTATION_270)
 * with +/- 15-degree hysteresis deadzones so road bumps and sharp turns never cause orientation
 * flapping on a windshield mount.
 */
class OrientationHysteresisTracker(
    initialRotation: Int = Surface.ROTATION_0
) {
    companion object {
        private const val HYSTERESIS_DEG = 15
    }

    var currentRotation: Int = initialRotation
        private set

    fun isLandscape(rotation: Int = currentRotation): Boolean =
        rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270

    /**
     * Evaluates a physical sensor angle (0..359, or -1 if device is lying flat/unknown).
     * Returns the new Surface rotation ONLY if orientation meaningfully changed, or null if unchanged.
     */
    fun onOrientationDegrees(degrees: Int): Int? {
        if (degrees < 0) return null
        val norm = ((degrees % 360) + 360) % 360

        // Keep current rotation if still inside its hysteresis band
        if (isWithinBand(norm, centerAngleFor(currentRotation), 45 + HYSTERESIS_DEG)) {
            return null
        }

        // Standard Android mapping:
        // 0° upright -> ROTATION_0 (portrait)
        // 90° rotated clockwise (top edge points right) -> ROTATION_270 (reverse landscape)
        // 180° upside down -> ROTATION_180
        // 270° rotated counter-clockwise (top edge points left, standard dashcam) -> ROTATION_90 (landscape)
        val candidate = when {
            norm >= 315 || norm < 45 -> Surface.ROTATION_0
            norm in 45..134 -> Surface.ROTATION_270
            norm in 135..224 -> Surface.ROTATION_180
            else -> Surface.ROTATION_90
        }

        if (candidate != currentRotation) {
            currentRotation = candidate
            return candidate
        }
        return null
    }

    fun forceRotation(surfaceRotation: Int): Boolean {
        if (surfaceRotation != currentRotation) {
            currentRotation = surfaceRotation
            return true
        }
        return false
    }

    private fun centerAngleFor(rotation: Int): Int = when (rotation) {
        Surface.ROTATION_0 -> 0
        Surface.ROTATION_270 -> 90
        Surface.ROTATION_180 -> 180
        Surface.ROTATION_90 -> 270
        else -> 0
    }

    private fun isWithinBand(angle: Int, center: Int, halfWidth: Int): Boolean {
        var diff = kotlin.math.abs(angle - center)
        if (diff > 180) diff = 360 - diff
        return diff <= halfWidth
    }
}
