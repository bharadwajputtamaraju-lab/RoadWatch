package com.roadwatch.app.media

import android.content.Context
import android.graphics.Bitmap
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import com.roadwatch.app.domain.vision.TrafficVisionRulesEngine

/**
 * Upgraded Phase 2+ On-Device INT8 Object Detector powered by Google MediaPipe Tasks Vision
 * running EfficientDet-Lite2 (448x448 INT8 quantized, 1.96x higher spatial resolution than Lite0).
 *
 * Detects BOTH:
 * 1. Road & Traffic classes: person, bicycle, car, motorcycle, bus, truck, traffic light, stop sign, cell phone
 * 2. Indoor / Home suppression classes: chair, couch, bed, dining table, tv, laptop, keyboard,
 *    refrigerator, microwave, sink, book, potted plant — enabling 1-frame stationary indoor gating!
 */
class OnDeviceTrafficObjectDetector(context: Context) : AutoCloseable {

    companion object {
        const val MODEL_ASSET_PATH = "models/efficientdet_lite2.tflite"
        const val MODEL_DISPLAY_NAME = "EfficientDet-Lite2 (448px INT8 • Local)"

        val ROAD_ALLOWLIST = listOf(
            "person",
            "bicycle",
            "car",
            "motorcycle",
            "bus",
            "truck",
            "traffic light",
            "stop sign",
            "cell phone"
        )

        val INDOOR_ALLOWLIST = listOf(
            "chair",
            "couch",
            "bed",
            "dining table",
            "tv",
            "laptop",
            "keyboard",
            "refrigerator",
            "microwave",
            "sink",
            "book",
            "potted plant"
        )

        private val SCENE_AND_TRAFFIC_ALLOWLIST = ROAD_ALLOWLIST + INDOOR_ALLOWLIST
    }

    private val detector: ObjectDetector? = runCatching {
        val baseOptions = BaseOptions.builder()
            .setModelAssetPath(MODEL_ASSET_PATH)
            .build()

        val options = ObjectDetector.ObjectDetectorOptions.builder()
            .setBaseOptions(baseOptions)
            .setRunningMode(RunningMode.IMAGE)
            .setScoreThreshold(0.32f)
            .setMaxResults(16)
            .setCategoryAllowlist(SCENE_AND_TRAFFIC_ALLOWLIST)
            .build()

        ObjectDetector.createFromOptions(context, options)
    }.getOrNull()

    val isReady: Boolean
        get() = detector != null

    fun detect(bitmap: Bitmap): List<TrafficVisionRulesEngine.DetectedObject> {
        val activeDetector = detector ?: return emptyList()
        if (bitmap.width <= 0 || bitmap.height <= 0) return emptyList()

        return runCatching {
            val mpImage = BitmapImageBuilder(bitmap).build()
            val result = activeDetector.detect(mpImage)
            val w = bitmap.width.toFloat().coerceAtLeast(1f)
            val h = bitmap.height.toFloat().coerceAtLeast(1f)

            result.detections().mapNotNull { det ->
                val topCategory = det.categories().firstOrNull() ?: return@mapNotNull null
                val box = det.boundingBox()
                TrafficVisionRulesEngine.DetectedObject(
                    label = topCategory.categoryName().lowercase(),
                    score = topCategory.score(),
                    box = TrafficVisionRulesEngine.NormBox(
                        left = (box.left / w).coerceIn(0f, 1f),
                        top = (box.top / h).coerceIn(0f, 1f),
                        right = (box.right / w).coerceIn(0f, 1f),
                        bottom = (box.bottom / h).coerceIn(0f, 1f)
                    )
                )
            }
        }.getOrDefault(emptyList())
    }

    override fun close() {
        runCatching { detector?.close() }
    }
}
