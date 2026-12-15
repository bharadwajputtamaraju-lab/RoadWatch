package com.roadwatch.app.media

import android.graphics.Bitmap
import android.graphics.Color
import com.roadwatch.app.domain.vision.TrafficVisionRulesEngine
import kotlin.math.roundToInt

/**
 * Classifies whether a detected traffic-light bounding box is currently glowing RED or GREEN
 * by sampling saturated lamp pixels in the upper (red) vs lower (green) lamp zones.
 */
object TrafficLightColorClassifier {

    fun classifyLight(frame: Bitmap, box: TrafficVisionRulesEngine.NormBox): TrafficVisionRulesEngine.TrafficLightState {
        val left = (box.left * frame.width).roundToInt().coerceIn(0, frame.width - 2)
        val top = (box.top * frame.height).roundToInt().coerceIn(0, frame.height - 2)
        val right = (box.right * frame.width).roundToInt().coerceIn(left + 1, frame.width)
        val bottom = (box.bottom * frame.height).roundToInt().coerceIn(top + 1, frame.height)
        val w = right - left
        val h = bottom - top
        if (w < 6 || h < 10) return TrafficVisionRulesEngine.TrafficLightState.UNKNOWN

        val stepX = (w / 10).coerceAtLeast(1)
        val stepY = (h / 18).coerceAtLeast(1)
        val topThirdEnd = top + (h * 0.42f).roundToInt()
        val bottomThirdStart = top + (h * 0.58f).roundToInt()

        var redHits = 0
        var greenHits = 0

        var y = top
        while (y < bottom) {
            var x = left
            while (x < right) {
                val px = frame.getPixel(x, y)
                val r = Color.red(px)
                val g = Color.green(px)
                val b = Color.blue(px)

                if (y <= topThirdEnd && r >= 165 && r > g * 1.45f && r > b * 1.45f) {
                    redHits++
                } else if (y >= bottomThirdStart && g >= 145 && g > r * 1.25f && g > b * 1.1f) {
                    greenHits++
                }
                x += stepX
            }
            y += stepY
        }

        return when {
            redHits >= 3 && redHits >= greenHits * 1.5 -> TrafficVisionRulesEngine.TrafficLightState.RED
            greenHits >= 3 && greenHits >= redHits * 1.5 -> TrafficVisionRulesEngine.TrafficLightState.GREEN
            else -> TrafficVisionRulesEngine.TrafficLightState.UNKNOWN
        }
    }
}
