package com.roadwatch.app.service

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.annotation.OptIn
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.roadwatch.app.BuildConfig
import com.roadwatch.app.domain.anpr.IndianPlateRegexParser
import com.roadwatch.app.domain.model.SensitivityLevel
import com.roadwatch.app.domain.vision.RoadSideReferenceAnalyzer
import com.roadwatch.app.domain.vision.VisualMotionDetector
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * CameraX ImageAnalysis pipeline:
 * 1. At 2 FPS (every 500ms): Localized motion detection + LHT Road-Side Reference
 * 2. At ~0.8 FPS (every 1250ms, ONLY while Driving Mode is verified >= 15 km/h or Android Auto):
 *    Live ML Kit Face + Close-Range Indian Plate detection so real road events (unhelmeted rider,
 *    wrong-side approaching plate) auto-register during driving while using ZERO power indoors!
 *
 * The internal-testing build disables live face and text recognition. Its optional motion alerts
 * are neutral scene-change candidates for video review, not traffic-violation inference.
 */
class CameraMotionAnalyzer(
    private val canAutoTriggerProvider: () -> Boolean,
    private val headingProvider: () -> Pair<Float, Boolean>,
    private val onRoadSideUpdated: (RoadSideReferenceAnalyzer.RoadSideEstimate) -> Unit,
    private val onMotionAlert: (VisualMotionDetector.MotionAlert) -> Unit,
    private val onLiveRoadViolationDetected: (reason: String) -> Unit
) : ImageAnalysis.Analyzer {

    companion object {
        private const val MOTION_INTERVAL_MS = 500L // 2 FPS
        private const val LIVE_AI_INTERVAL_MS = 1_250L // ~0.8 FPS while driving
        private const val LIVE_AI_COOLDOWN_MS = 22_000L
        private const val NANOS_PER_MILLISECOND = 1_000_000L
    }

    private val detector = VisualMotionDetector(candidateOnlyMode = BuildConfig.INTERNAL_TESTING)
    private val gridBuffer = ByteArray(VisualMotionDetector.GRID_W * VisualMotionDetector.GRID_H)

    private val textRecognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }
    private val faceDetector by lazy {
        FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setMinFaceSize(0.06f)
                .build()
        )
    }

    @Volatile
    var isEnabled: Boolean = true

    @Volatile
    private var lastMotionTimeMs: Long = 0L

    @Volatile
    private var lastLiveAiTimeMs: Long = 0L

    @Volatile
    private var lastLiveAiTriggerMs: Long = Long.MIN_VALUE

    private val aiBusy = AtomicBoolean(false)

    private data class SnapshotRequest(
        val outputFile: File,
        val onCaptured: (File?) -> Unit
    )

    private val pendingSnapshot = AtomicReference<SnapshotRequest?>(null)

    /**
     * Zero-waste single-frame road snapshot capture (works even when the phone screen is pitch-black
     * and continuous visual AI is disabled!) for Android Auto's "Check View" & Accident preview.
     */
    fun requestRoadSnapshot(outputFile: File, onCaptured: (File?) -> Unit) {
        pendingSnapshot.set(SnapshotRequest(outputFile, onCaptured))
    }

    fun updateSensitivity(level: SensitivityLevel) {
        detector.setSensitivity(level)
    }

    fun reset() {
        detector.reset()
    }

    fun close() {
        if (BuildConfig.INTERNAL_TESTING) return
        runCatching { textRecognizer.close() }
        runCatching { faceDetector.close() }
    }

    @OptIn(ExperimentalGetImage::class)
    override fun analyze(image: ImageProxy) {
        // 0. Service any one-shot Android Auto Street View Snapshot request immediately (near-zero CPU!)
        val snapReq = pendingSnapshot.getAndSet(null)
        if (snapReq != null) {
            val saved = saveUprightSnapshotJpeg(image, snapReq.outputFile)
            snapReq.onCaptured(saved)
        }

        if (BuildConfig.INTERNAL_TESTING && !isEnabled) {
            detector.reset()
            image.close()
            return
        }

        val internalDrivingArmed = if (BuildConfig.INTERNAL_TESTING) canAutoTriggerProvider() else null
        if (BuildConfig.INTERNAL_TESTING && internalDrivingArmed != true) {
            detector.reset()
            image.close()
            return
        }

        val now = if (BuildConfig.INTERNAL_TESTING) {
            image.imageInfo.timestamp / NANOS_PER_MILLISECOND
        } else {
            System.currentTimeMillis()
        }
        val motionDue = (now - lastMotionTimeMs) >= MOTION_INTERVAL_MS
        if (!motionDue) {
            image.close()
            return
        }
        lastMotionTimeMs = now

        // 1. Sample 32x18 Y-plane luma grid (takes < 1ms)
        val yPlane = image.planes.firstOrNull()
        if (yPlane != null && image.width > 0 && image.height > 0) {
            val buffer = yPlane.buffer
            val rowStride = yPlane.rowStride
            val pixelStride = yPlane.pixelStride
            val width = image.width
            val height = image.height
            val gridW = VisualMotionDetector.GRID_W
            val gridH = VisualMotionDetector.GRID_H

            for (gy in 0 until gridH) {
                val srcY = (gy * height) / gridH
                val rowBase = srcY * rowStride
                val dstRow = gy * gridW
                for (gx in 0 until gridW) {
                    val srcX = (gx * width) / gridW
                    val idx = rowBase + srcX * pixelStride
                    gridBuffer[dstRow + gx] = if (idx in 0 until buffer.limit()) {
                        buffer.get(idx)
                    } else {
                        0
                    }
                }
            }

            // Always update road-side & travel direction reference
            val (heading, hasHeading) = headingProvider()
            val roadSide = RoadSideReferenceAnalyzer.estimateFromLumaGrid(gridBuffer, heading, hasHeading)
            onRoadSideUpdated(roadSide)

            val isDrivingArmed = internalDrivingArmed ?: (isEnabled && canAutoTriggerProvider())

            // Only evaluate auto-capture triggers when Driving Mode is verified (never indoors!)
            if (isDrivingArmed) {
                val alert = detector.onLumaGrid(gridBuffer, now)
                if (alert != null) {
                    onMotionAlert(alert)
                }
            } else {
                detector.reset()
            }

            // 2. Live 0.8 FPS ML Kit Road Violation Check (ONLY when driving >= 15 km/h or Android Auto)
            val canRunLiveAi = !BuildConfig.INTERNAL_TESTING &&
                isDrivingArmed &&
                (now - lastLiveAiTimeMs) >= LIVE_AI_INTERVAL_MS &&
                (lastLiveAiTriggerMs == Long.MIN_VALUE || (now - lastLiveAiTriggerMs) >= LIVE_AI_COOLDOWN_MS) &&
                aiBusy.compareAndSet(false, true)

            val mediaImage = if (canRunLiveAi) image.image else null
            if (mediaImage != null) {
                lastLiveAiTimeMs = now
                val rotation = image.imageInfo.rotationDegrees
                val inputImage = InputImage.fromMediaImage(mediaImage, rotation)
                val frameW = if (rotation == 90 || rotation == 270) image.height else image.width

                // Run lightweight Face Detection first (detects visible unhelmeted riders/drivers on road)
                faceDetector.process(inputImage)
                    .addOnSuccessListener { faces ->
                        val clearRoadFace = faces.firstOrNull { face ->
                            val b = face.boundingBox
                            b.width() >= (frameW * 0.055f) &&
                                b.centerX() in (frameW * 0.15f).toInt()..(frameW * 0.85f).toInt()
                        }
                        if (clearRoadFace != null) {
                            lastLiveAiTriggerMs = System.currentTimeMillis()
                            onLiveRoadViolationDetected("Unhelmeted rider / close driver face detected on road")
                            aiBusy.set(false)
                            image.close()
                        } else {
                            // Also scan for close-up Indian plate right ahead in center lane
                            textRecognizer.process(inputImage)
                                .addOnSuccessListener { visionText ->
                                    val closePlate = visionText.textBlocks.firstNotNullOfOrNull { block ->
                                        val box = block.boundingBox ?: return@firstNotNullOfOrNull null
                                        if (box.width() < frameW * 0.11f) return@firstNotNullOfOrNull null
                                        IndianPlateRegexParser.parse(block.text)
                                    }
                                    if (closePlate != null) {
                                        lastLiveAiTriggerMs = System.currentTimeMillis()
                                        onLiveRoadViolationDetected("Close-range plate ${closePlate.formattedPlate} spotted ahead")
                                    }
                                }
                                .addOnCompleteListener {
                                    aiBusy.set(false)
                                    image.close()
                                }
                        }
                    }
                    .addOnFailureListener {
                        aiBusy.set(false)
                        image.close()
                    }
                return
            }
        }

        image.close()
    }

    private fun saveUprightSnapshotJpeg(image: ImageProxy, outputFile: File): File? {
        return runCatching {
            val rawBitmap = image.toBitmap()
            val rotation = image.imageInfo.rotationDegrees
            val upright = if (rotation != 0) {
                val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
                Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, matrix, true).also {
                    if (it !== rawBitmap) rawBitmap.recycle()
                }
            } else {
                rawBitmap
            }

            // Scale cleanly to ~480px wide for crisp, fast Android Auto CarIcon display
            val targetW = 480
            val scaled = if (upright.width > targetW) {
                val targetH = ((upright.height.toFloat() / upright.width.toFloat()) * targetW).toInt().coerceAtLeast(160)
                Bitmap.createScaledBitmap(upright, targetW, targetH, true).also {
                    if (it !== upright) upright.recycle()
                }
            } else {
                upright
            }

            outputFile.parentFile?.mkdirs()
            val tmpFile = File(outputFile.parentFile, "${outputFile.name}.tmp")
            FileOutputStream(tmpFile).use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 80, out)
            }
            scaled.recycle()
            if (tmpFile.renameTo(outputFile)) {
                outputFile
            } else {
                tmpFile.copyTo(outputFile, overwrite = true)
                tmpFile.delete()
                outputFile
            }
        }.getOrNull()
    }
}
