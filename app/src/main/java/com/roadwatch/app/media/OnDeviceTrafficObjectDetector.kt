package com.roadwatch.app.media

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import com.roadwatch.app.BuildConfig
import com.roadwatch.app.domain.vision.TrafficVisionRulesEngine
import java.util.concurrent.CancellationException

/**
 * Upgraded Phase 2+ On-Device INT8 Object Detector powered by Google MediaPipe Tasks Vision
 * running EfficientDet-Lite2 (448x448 INT8 quantized, 1.96x higher spatial resolution than Lite0).
 *
 * This detector runs in MediaPipe IMAGE mode: each frame is evaluated independently, so it does not
 * provide track IDs or speed. An arbitrary YOLO TFLite export is not a drop-in replacement; the
 * model must satisfy the MediaPipe task/model contract, metadata and class mapping/allowlist
 * requirements, and the runtime decoder's expected output format.
 *
 * Detects BOTH:
 * 1. Road & Traffic classes: person, bicycle, car, motorcycle, bus, truck, traffic light, stop sign, cell phone
 * 2. Indoor / Home suppression classes: chair, couch, bed, dining table, tv, laptop, keyboard,
 *    refrigerator, microwave, sink, book, potted plant — enabling 1-frame stationary indoor gating!
 */
class OnDeviceTrafficObjectDetector(context: Context) : AutoCloseable {

    sealed class DetectorError(message: String, cause: Exception?) :
        IllegalStateException(message, cause)

    class DetectorUnavailableException(cause: Exception?) : DetectorError(
        "Traffic object detector is unavailable; initialization failed.",
        cause
    )

    class DetectorInferenceException(cause: Exception) : DetectorError(
        "Traffic object detector inference failed.",
        cause
    )

    companion object {
        private const val TAG = "TrafficObjectDetector"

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

    private var initializationFailure: Exception? = null

    private val detector: ObjectDetector? = if (BuildConfig.INTERNAL_TESTING) {
        try {
            createDetector(context)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            initializationFailure = failure
            Log.e(
                TAG,
                "Detector initialization failed (${failure.javaClass.simpleName}): " +
                    (failure.message ?: "no detail"),
                failure
            )
            null
        }
    } else {
        // Keep stable-build fallback behavior unchanged.
        runCatching { createDetector(context) }.getOrNull()
    }

    private fun createDetector(context: Context): ObjectDetector {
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

        return ObjectDetector.createFromOptions(context, options)
    }

    val isReady: Boolean
        get() = detector != null

    fun detect(bitmap: Bitmap): List<TrafficVisionRulesEngine.DetectedObject> {
        val activeDetector = detector ?: if (BuildConfig.INTERNAL_TESTING) {
            throw DetectorUnavailableException(initializationFailure)
        } else {
            return emptyList()
        }

        if (bitmap.width <= 0 || bitmap.height <= 0) {
            if (!BuildConfig.INTERNAL_TESTING) return emptyList()
            val failure = IllegalArgumentException(
                "Bitmap dimensions must be positive; got ${bitmap.width}x${bitmap.height}."
            )
            Log.e(TAG, "Detector inference rejected an invalid bitmap: ${failure.message}", failure)
            throw DetectorInferenceException(failure)
        }

        if (!BuildConfig.INTERNAL_TESTING) {
            return runCatching { detectWith(activeDetector, bitmap) }.getOrDefault(emptyList())
        }

        return try {
            detectWith(activeDetector, bitmap)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: DetectorError) {
            throw failure
        } catch (failure: Exception) {
            Log.e(
                TAG,
                "Detector inference failed (${failure.javaClass.simpleName}): " +
                    (failure.message ?: "no detail"),
                failure
            )
            throw DetectorInferenceException(failure)
        }
    }

    private fun detectWith(
        activeDetector: ObjectDetector,
        bitmap: Bitmap
    ): List<TrafficVisionRulesEngine.DetectedObject> {
        val mpImage = BitmapImageBuilder(bitmap).build()
        val result = activeDetector.detect(mpImage)
        val w = bitmap.width.toFloat().coerceAtLeast(1f)
        val h = bitmap.height.toFloat().coerceAtLeast(1f)

        return result.detections().mapNotNull { det ->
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
    }

    override fun close() {
        if (!BuildConfig.INTERNAL_TESTING) {
            runCatching { detector?.close() }
            return
        }

        try {
            detector?.close()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.e(
                TAG,
                "Detector close failed (${failure.javaClass.simpleName}): " +
                    (failure.message ?: "no detail"),
                failure
            )
        }
    }
}
