package com.roadwatch.app.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.roadwatch.app.BuildConfig
import com.roadwatch.app.data.repository.IncidentRepository
import com.roadwatch.app.domain.anpr.IndianPlateRegexParser
import com.roadwatch.app.domain.model.Incident
import com.roadwatch.app.domain.model.IncidentStatus
import com.roadwatch.app.domain.model.ParsedPlate
import com.roadwatch.app.domain.model.PlateDetection
import com.roadwatch.app.domain.model.ProcessingProgress
import com.roadwatch.app.domain.model.ProcessingResult
import com.roadwatch.app.domain.model.TelemetrySnapshot
import com.roadwatch.app.domain.model.TriggerSource
import com.roadwatch.app.domain.model.ViolationType
import com.roadwatch.app.domain.telemetry.TelemetrySidecarStore
import com.roadwatch.app.domain.sensor.ResourceProtection
import com.roadwatch.app.domain.vision.EvidenceMotionAnalyzer
import com.roadwatch.app.domain.vision.TrafficVisionRulesEngine
import com.roadwatch.app.domain.vision.ViolationHeuristicAnalyzer
import com.roadwatch.app.location.TelemetryTracker
import com.roadwatch.app.service.DashcamController
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.min

/**
 * On-device Evidence Grouping & Tier 2 Analysis pipeline:
 * - Extracts frames at 2 FPS via MediaMetadataRetriever
 * - Runs ML Kit Text Recognition (Indian State + BH plates)
 * - Runs ML Kit Face Detection to capture driver/rider face when clearly visible
 * - Runs Tier 2 ViolationHeuristicAnalyzer on tracked plate trajectory to suggest violation type
 * - Builds grouped evidence artifacts: Composite JPEG + Plate Zoom JPEG + Face Crop JPEG + MP4 Video
 */
class IncidentProcessor(
    private val context: Context,
    private val compositor: EvidenceCompositor,
    private val photosVaultExporter: PhotosVaultExporter,
    private val telemetryTracker: TelemetryTracker,
    private val incidentRepository: IncidentRepository
) {

    companion object {
        private const val FRAME_INTERVAL_US = 500_000L // 2 FPS
        private const val MAX_FRAMES_TO_SCAN = 120 // Up to 60s at 2 FPS
        const val UNREADABLE_PLATE = "UNREADABLE"
        private val internalAnalysisMutex = Mutex()
    }

    suspend fun saveDeferredIncident(
        videoFile: File,
        telemetry: TelemetrySnapshot,
        triggerSource: TriggerSource,
        isPriorityAccident: Boolean = triggerSource.isAccidentPriority,
        isProtected: Boolean = isPriorityAccident
    ): Long = withContext(Dispatchers.IO) {
        // Export to Photos first and resolve address with a strict 2.5s timeout so cellular dropouts never block saving!
        val mediaStoreVideoUri = photosVaultExporter.exportVideoToPhotos(videoFile)
        val resolvedTelemetry = resolveTelemetrySafely(telemetry)

        val incidentsDir = File(context.filesDir, "incidents").apply { mkdirs() }
        val stamp = System.currentTimeMillis()
        var thumbnailPath = ""

        val retriever = MediaMetadataRetriever()
        try {
            if (!BuildConfig.INTERNAL_TESTING) {
                retriever.setDataSource(videoFile.absolutePath)
                val durationMs = retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()
                    ?.coerceAtLeast(1000L)
                    ?: 1000L
                val frame = retriever.getFrameAtTime(
                    (durationMs * 500L),
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                )
                if (frame != null) {
                    val thumbFile = File(incidentsDir, "thumb_$stamp.jpg")
                    FileOutputStream(thumbFile).use { out ->
                        frame.compress(Bitmap.CompressFormat.JPEG, 82, out)
                    }
                    frame.recycle()
                    thumbnailPath = thumbFile.absolutePath
                }
            }
        } catch (_: Throwable) {
            // Thumbnail is optional
        } finally {
            runCatching { retriever.release() }
        }

        val incident = Incident(
            plateNumber = "",
            violationType = if (BuildConfig.INTERNAL_TESTING) ViolationType.UNREVIEWED else ViolationType.LANE_CUTTING,
            status = IncidentStatus.PENDING_ANALYSIS,
            triggerSource = triggerSource,
            timestampMillis = resolvedTelemetry.timestampMillis,
            latitude = resolvedTelemetry.latitude,
            longitude = resolvedTelemetry.longitude,
            address = resolvedTelemetry.address,
            speedKmh = resolvedTelemetry.speedKmh,
            roadSideReference = resolvedTelemetry.roadSideReference,
            compositeImagePath = thumbnailPath,
            videoClipPath = videoFile.absolutePath,
            mediaStoreVideoUri = mediaStoreVideoUri,
            isPriorityAccident = isPriorityAccident,
            isProtected = isProtected
        )

        incidentRepository.saveIncident(incident)
    }

    suspend fun analyzePendingIncident(
        incidentId: Long,
        onProgress: (ProcessingProgress) -> Unit = {}
    ): ProcessingResult {
        val existing = incidentRepository.getIncident(incidentId)
            ?: throw IllegalStateException("Incident not found.")
        val videoFile = File(existing.videoClipPath)
        if (!videoFile.exists()) {
            throw IllegalStateException("Recorded MP4 clip is no longer on device.")
        }

        // Retroactively resolve street name if the clip was recorded offline
        val baseTelemetry = TelemetrySnapshot(
            latitude = existing.latitude,
            longitude = existing.longitude,
            speedKmh = existing.speedKmh,
            roadSideReference = existing.roadSideReference,
            address = existing.address,
            timestampMillis = existing.timestampMillis,
            hasLocationFix = existing.latitude != 0.0 || existing.longitude != 0.0
        )
        val telemetry = telemetryTracker.resolveAddressNow(baseTelemetry)

        val analysis = runGroupedEvidencePipeline(
            videoFile = videoFile,
            telemetry = telemetry,
            triggerSource = existing.triggerSource,
            onProgress = onProgress
        )

        val updated = existing.copy(
            plateNumber = if (analysis.plateDetected) analysis.detectedPlate else "",
            violationType = analysis.violationSuggestion.violationType,
            status = IncidentStatus.DRAFT,
            address = telemetry.address,
            compositeImagePath = analysis.compositeFile.absolutePath,
            plateCropPath = analysis.plateCropPath,
            faceCropPath = analysis.faceCropPath,
            mediaStoreImageUri = analysis.mediaStoreImageUri,
            sourceFramePath = analysis.sourceFrameFile.absolutePath,
            plateBoundsNormalized = analysis.normalizedPlateBounds,
            faceBoundsNormalized = analysis.normalizedFaceBounds,
            aiViolationReason = analysis.violationSuggestion.reasoning,
            aiConfidencePercent = analysis.violationSuggestion.confidencePercent
        )
        incidentRepository.updateIncident(updated)

        return ProcessingResult(
            incidentId = existing.id,
            detectedPlate = analysis.detectedPlate,
            plateDetected = analysis.plateDetected,
            compositeImagePath = analysis.compositeFile.absolutePath,
            videoClipPath = existing.videoClipPath
        )
    }

    suspend fun processVideoIncident(
        videoFile: File,
        telemetry: TelemetrySnapshot,
        triggerSource: TriggerSource = TriggerSource.MANUAL,
        isPriorityAccident: Boolean = triggerSource.isAccidentPriority,
        isProtected: Boolean = isPriorityAccident,
        onProgress: (ProcessingProgress) -> Unit = {}
    ): ProcessingResult = withContext(Dispatchers.Default) {
        if (BuildConfig.INTERNAL_TESTING) {
            val savedId = saveDeferredIncident(videoFile, telemetry, triggerSource, isPriorityAccident, isProtected)
            var failureLabel = "Analysis time budget reached."
            try {
                return@withContext analyzePendingIncident(savedId, onProgress)
            } catch (cancelled: CancellationException) {
                if (cancelled !is TimeoutCancellationException) throw cancelled
            } catch (failure: Exception) {
                Log.w("IncidentProcessor", "Raw incident saved; analysis pending: ${failure.javaClass.simpleName}")
                failureLabel = if (failure is ResourceProtection.AnalysisDeferredException) {
                    "Analysis deferred: ${failure.reason.name}."
                } else "Analysis failed: ${failure.javaClass.simpleName}."
            }
            val saved = checkNotNull(incidentRepository.getIncident(savedId)) { "Saved incident record unavailable." }
            val reason = "Raw clip saved. $failureLabel Review the pending clip; retry analysis when parked and cool."
            incidentRepository.updateIncident(saved.copy(aiViolationReason = reason))
            onProgress(ProcessingProgress(1, 1, reason))
            return@withContext ProcessingResult(savedId, "", false, saved.compositeImagePath, saved.videoClipPath)
        }
        val mediaStoreVideoUri = photosVaultExporter.exportVideoToPhotos(videoFile)
        val resolvedTelemetry = resolveTelemetrySafely(telemetry)
        val analysis = runGroupedEvidencePipeline(
            videoFile = videoFile,
            telemetry = resolvedTelemetry,
            triggerSource = triggerSource,
            onProgress = onProgress
        )

        val incident = Incident(
            plateNumber = if (analysis.plateDetected) analysis.detectedPlate else "",
            violationType = analysis.violationSuggestion.violationType,
            status = IncidentStatus.DRAFT,
            triggerSource = triggerSource,
            timestampMillis = resolvedTelemetry.timestampMillis,
            latitude = resolvedTelemetry.latitude,
            longitude = resolvedTelemetry.longitude,
            address = resolvedTelemetry.address,
            speedKmh = resolvedTelemetry.speedKmh,
            roadSideReference = resolvedTelemetry.roadSideReference,
            compositeImagePath = analysis.compositeFile.absolutePath,
            plateCropPath = analysis.plateCropPath,
            faceCropPath = analysis.faceCropPath,
            videoClipPath = videoFile.absolutePath,
            mediaStoreVideoUri = mediaStoreVideoUri,
            mediaStoreImageUri = analysis.mediaStoreImageUri,
            sourceFramePath = analysis.sourceFrameFile.absolutePath,
            plateBoundsNormalized = analysis.normalizedPlateBounds,
            faceBoundsNormalized = analysis.normalizedFaceBounds,
            aiViolationReason = analysis.violationSuggestion.reasoning,
            aiConfidencePercent = analysis.violationSuggestion.confidencePercent,
            isPriorityAccident = isPriorityAccident,
            isProtected = isProtected
        )

        val savedId = incidentRepository.saveIncident(incident)

        ProcessingResult(
            incidentId = savedId,
            detectedPlate = analysis.detectedPlate,
            plateDetected = analysis.plateDetected,
            compositeImagePath = analysis.compositeFile.absolutePath,
            videoClipPath = videoFile.absolutePath
        )
    }

    /**
     * Allows a driver reviewing raw drive footage in-app to flag ANY exact moment in a recording:
     * trims [targetOffsetMs - 15s .. targetOffsetMs + 10s], syncs exact GPS/speed/IST timestamp from
     * the chunk's .jsonl sidecar, runs Plate OCR + Face + Watermark, exports to Google Photos, and
     * returns the saved incident ready for Review & WhatsApp dispatch.
     */
    suspend fun extractIncidentFromRawChunk(
        chunkFile: File,
        targetOffsetMs: Long,
        onProgress: (ProcessingProgress) -> Unit = {}
    ): ProcessingResult = withContext(Dispatchers.Default) {
        if (!chunkFile.exists() || chunkFile.length() < 1024L) {
            throw IllegalStateException("Selected recording chunk is empty or no longer available.")
        }
        onProgress(ProcessingProgress(0, 1, "Extracting ±15s clip from drive recording..."))

        val retriever = MediaMetadataRetriever()
        val durationMs = try {
            retriever.setDataSource(chunkFile.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.coerceAtLeast(1_000L) ?: 1_000L
        } catch (_: Throwable) {
            1_000L
        } finally {
            runCatching { retriever.release() }
        }

        val clampedOffset = targetOffsetMs.coerceIn(0L, durationMs)
        val startUs = ((clampedOffset - 15_000L).coerceAtLeast(0L)) * 1000L
        val endUs = ((clampedOffset + 10_000L).coerceAtMost(durationMs)) * 1000L

        val incidentsDir = File(context.filesDir, "incidents").apply { mkdirs() }
        val extractedFile = File(incidentsDir, "manual_extract_${System.currentTimeMillis()}.mp4")
        val trimmedOk = VideoClipTrimmer.trimSubClip(chunkFile, extractedFile, startUs, endUs) ||
            runCatching {
                chunkFile.copyTo(extractedFile, overwrite = true)
                true
            }.getOrDefault(false)

        if (!trimmedOk || !extractedFile.exists() || extractedFile.length() < 1024L) {
            throw IllegalStateException("Could not extract clip from drive recording.")
        }

        val samples = TelemetrySidecarStore.readSamples(TelemetrySidecarStore.sidecarFileFor(chunkFile))
        val syncedTelemetry = if (BuildConfig.INTERNAL_TESTING) {
            TelemetrySidecarStore.lookupAtOffset(samples, clampedOffset, strict = true)
                ?.takeIf { it.hasLocationFix } ?: TelemetrySnapshot(
                    timestampMillis = chunkFile.lastModified().takeIf { it > 0L } ?: System.currentTimeMillis(),
                    address = "Historical location unavailable; incident time is approximate",
                    roadSideReference = "Unverified"
                )
        } else TelemetrySidecarStore.lookupAtOffset(samples, clampedOffset)
            ?: telemetryTracker.currentSnapshot().copy(
                timestampMillis = chunkFile.lastModified().takeIf { it > 0L } ?: System.currentTimeMillis()
            )

        processVideoIncident(
            videoFile = extractedFile,
            telemetry = syncedTelemetry,
            triggerSource = TriggerSource.MANUAL,
            onProgress = onProgress
        )
    }

    private suspend fun resolveTelemetrySafely(telemetry: TelemetrySnapshot): TelemetrySnapshot {
        val resolved = runCatching { telemetryTracker.resolveAddressNow(telemetry) }.getOrDefault(telemetry)
        val safeTime = resolved.timestampMillis.takeIf { it > 1_000_000_000_000L } ?: System.currentTimeMillis()
        val cleanAddr = if (resolved.address.isBlank() || resolved.address.startsWith("Acquiring", true)) {
            if (resolved.latitude != 0.0 || resolved.longitude != 0.0) {
                String.format(java.util.Locale.US, "%.4f, %.4f", resolved.latitude, resolved.longitude)
            } else {
                "Offline GPS Pending"
            }
        } else {
            resolved.address
        }
        return resolved.copy(timestampMillis = safeTime, address = cleanAddr)
    }

    /**
     * Background / Charging Violation Miner for a 2-minute Private Ring Buffer chunk:
     * 1. Reads the synchronized 1 Hz .jsonl telemetry sidecar (exact GPS, speed, heading, gForce)
     * 2. Scans frames at 1 FPS for Indian plates, visible unhelmeted rider/driver faces, and G-spikes
     * 3. Whenever a violation window is found (even in 5 km/h slow city traffic or at a red light!),
     *    losslessly trims a 25-second MP4 sub-clip, looks up exact interpolated GPS from the sidecar,
     *    stamps EXIF GPS + Composite Evidence + Plate/Face crops, and promotes to Google Photos (7d).
     * Returns the number of violation clips promoted from this chunk.
     */
    suspend fun scanRingChunkForViolations(chunkFile: File, allowBackground: Boolean = false): Int = withContext(Dispatchers.Default) {
        if (BuildConfig.INTERNAL_TESTING) {
            return@withContext saveInternalSensorCandidate(chunkFile, allowBackground)
        }
        if (!chunkFile.exists() || chunkFile.length() < 8 * 1024L) return@withContext 0

        val sidecarSamples = TelemetrySidecarStore.readSamples(
            TelemetrySidecarStore.sidecarFileFor(chunkFile)
        )
        val retriever = MediaMetadataRetriever()
        val textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val faceDetector = FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setMinFaceSize(0.05f)
                .build()
        )
        val objectDetector = OnDeviceTrafficObjectDetector(context)

        val candidateHitsMs = mutableListOf<Pair<Long, TriggerSource>>()

        try {
            // 1. Check 1 Hz sidecar for any high-G events recorded during this 2-min chunk
            val gPeak = sidecarSamples.maxByOrNull { it.gForce }
            if (gPeak != null && gPeak.gForce >= 0.55f) {
                candidateHitsMs.add(
                    gPeak.offsetMs to if (gPeak.gForce >= 2.0f) TriggerSource.AUTO_IMPACT else TriggerSource.AUTO_HARD_BRAKE
                )
            }

            // 2. Scan video frames at 1 FPS using Phase-2 TFLite EfficientDet-Lite0 + ML Kit Face + OCR
            retriever.setDataSource(chunkFile.absolutePath)
            val durationMs = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.coerceAtLeast(1_000L)
                ?: return@withContext 0

            var lastVisualHitMs = -30_000L
            var previousVisionInput: TrafficVisionRulesEngine.FrameVisionInput? = null
            var tMs = 500L
            while (tMs <= durationMs) {
                val frame = retriever.getFrameAtTime(tMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                if (frame != null) {
                    try {
                        val egoSpeed = TelemetrySidecarStore.lookupAtOffset(sidecarSamples, tMs)?.speedKmh ?: 0f
                        val detectedObjects = objectDetector.detect(frame)
                        val lightState = classifyFrameTrafficLight(frame, detectedObjects)

                        val img = InputImage.fromBitmap(frame, 0)
                        val faces = runCatching { faceDetector.process(img).await() }.getOrNull().orEmpty()
                        val normFaces = faces.map { f -> toNormBox(f.boundingBox, frame.width, frame.height) }

                        val visionText = runCatching { textRecognizer.process(img).await() }.getOrNull()
                        val plateDet = visionText?.let { findBestPlateInFrame(it, frame, tMs * 1000L) }

                        val currentVisionInput = TrafficVisionRulesEngine.FrameVisionInput(
                            timestampMs = tMs,
                            objects = detectedObjects,
                            faceBoxes = normFaces,
                            trafficLightState = lightState,
                            egoSpeedKmh = egoSpeed,
                            plateDetected = plateDet != null
                        )

                        if (tMs - lastVisualHitMs >= 25_000L) {
                            val tfliteViolation = TrafficVisionRulesEngine.evaluateFrame(
                                input = currentVisionInput,
                                previousFrame = previousVisionInput
                            )
                            val closePlate = plateDet != null && plateDet.boundingBox.width() >= (frame.width * 0.11f)

                            if (tfliteViolation != null) {
                                candidateHitsMs.add(tMs to TriggerSource.AUTO_ROAD_VIOLATION)
                                lastVisualHitMs = tMs
                            } else if (closePlate && detectedObjects.any { it.label == "motorcycle" || it.label == "car" }) {
                                candidateHitsMs.add(tMs to TriggerSource.AUTO_ROAD_VIOLATION)
                                lastVisualHitMs = tMs
                            }
                        }
                        previousVisionInput = currentVisionInput
                    } finally {
                        frame.recycle()
                    }
                }
                tMs += 1_000L
            }

            // Deduplicate hits within 25 seconds of each other and cap to 2 best events per 2-min chunk
            val mergedHits = mutableListOf<Pair<Long, TriggerSource>>()
            for (hit in candidateHitsMs.sortedBy { it.first }) {
                if (mergedHits.none { abs(it.first - hit.first) < 25_000L }) {
                    mergedHits.add(hit)
                }
            }

            val incidentsDir = File(context.filesDir, "incidents").apply { mkdirs() }
            var promotedCount = 0

            for ((hitOffsetMs, trigger) in mergedHits.take(2)) {
                val startUs = ((hitOffsetMs - 15_000L).coerceAtLeast(0L)) * 1000L
                val endUs = ((hitOffsetMs + 10_000L).coerceAtMost(durationMs)) * 1000L
                val trimmedFile = File(incidentsDir, "ring_clip_${System.currentTimeMillis()}_$promotedCount.mp4")

                val trimmedOk = VideoClipTrimmer.trimSubClip(chunkFile, trimmedFile, startUs, endUs) ||
                    (durationMs <= 35_000L && runCatching {
                        chunkFile.copyTo(trimmedFile, overwrite = true)
                        true
                    }.getOrDefault(false))
                if (!trimmedOk) continue

                val syncedTelemetry = TelemetrySidecarStore.lookupAtOffset(sidecarSamples, hitOffsetMs)
                    ?: TelemetrySnapshot(timestampMillis = chunkFile.lastModified())

                processVideoIncident(
                    videoFile = trimmedFile,
                    telemetry = syncedTelemetry,
                    triggerSource = trigger
                )
                promotedCount++
            }
            promotedCount
        } finally {
            runCatching { retriever.release() }
            runCatching { textRecognizer.close() }
            runCatching { faceDetector.close() }
            runCatching { objectDetector.close() }
        }
    }

    private data class BestFaceMatch(
        val box: Rect,
        val timestampUs: Long,
        val score: Double
    )

    private data class BestVehicleMatch(
        val box: Rect,
        val label: String,
        val timestampUs: Long,
        val score: Double
    )

    private data class GroupedEvidenceOutput(
        val detectedPlate: String,
        val plateDetected: Boolean,
        val compositeFile: File,
        val plateCropPath: String,
        val faceCropPath: String,
        val mediaStoreImageUri: String,
        val sourceFrameFile: File,
        val normalizedPlateBounds: String,
        val normalizedFaceBounds: String,
        val violationSuggestion: ViolationHeuristicAnalyzer.ViolationSuggestion
    )

    private suspend fun runGroupedEvidencePipeline(
        videoFile: File,
        telemetry: TelemetrySnapshot,
        triggerSource: TriggerSource,
        onProgress: (ProcessingProgress) -> Unit
    ): GroupedEvidenceOutput = withContext(Dispatchers.Default) {
        if (BuildConfig.INTERNAL_TESTING) {
            return@withContext runInternalEvidencePipeline(videoFile, telemetry, onProgress)
        }
        val textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val faceDetector = FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setMinFaceSize(0.04f)
                .build()
        )
        val objectDetector = OnDeviceTrafficObjectDetector(context)
        val retriever = MediaMetadataRetriever()

        var bestPlateDetection: PlateDetection? = null
        var bestPlateFrame: Bitmap? = null
        var bestFaceMatch: BestFaceMatch? = null
        var bestFaceFrame: Bitmap? = null
        var bestVehicleMatch: BestVehicleMatch? = null
        var bestVehicleFrame: Bitmap? = null
        var fallbackFrame: Bitmap? = null
        var bestTfliteViolation: TrafficVisionRulesEngine.VisionViolationHit? = null
        var previousVisionInput: TrafficVisionRulesEngine.FrameVisionInput? = null
        var zoomedVehicleOcrPasses = 0

        val plateTrack = mutableListOf<ViolationHeuristicAnalyzer.TrackPoint>()
        var totalFaceFramesDetected = 0

        try {
            retriever.setDataSource(videoFile.absolutePath)
            val durationMs = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.coerceAtLeast(500L)
                ?: 1000L

            val durationUs = durationMs * 1000L
            val timestamps = buildFrameTimestamps(durationUs)
            val totalFrames = timestamps.size.coerceAtLeast(1)
            val midIndex = totalFrames / 2

            onProgress(ProcessingProgress(0, totalFrames, "Extracting frames at 2 FPS..."))

            for ((index, timeUs) in timestamps.withIndex()) {
                val frame = retriever.getFrameAtTime(
                    timeUs,
                    MediaMetadataRetriever.OPTION_CLOSEST
                ) ?: continue

                onProgress(
                    ProcessingProgress(
                        currentFrame = index + 1,
                        totalFrames = totalFrames,
                        stageMessage = "Scanning frame ${index + 1}/$totalFrames (Plates + Faces + Motion)..."
                    )
                )

                if (fallbackFrame == null || index == midIndex) {
                    fallbackFrame?.recycle()
                    fallbackFrame = frame.copy(Bitmap.Config.ARGB_8888, false)
                }

                val inputImage = InputImage.fromBitmap(frame, 0)

                // 1. Pass 1: Full-Frame Indian License Plate OCR + EfficientDet-Lite2 448px Vehicle Detection
                val visionText = runCatching { textRecognizer.process(inputImage).await() }.getOrNull()
                var plateDet = visionText?.let { findBestPlateInFrame(it, frame, timeUs) }

                // 2. Driver / Rider Face Detection + EfficientDet-Lite2 Violation & Vehicle Target Detection
                val faces = runCatching { faceDetector.process(inputImage).await() }.getOrNull().orEmpty()
                val detectedObjects = objectDetector.detect(frame)

                // Pass 2: Smart Post-Processing Vehicle Bumper Super-Crop OCR (Zero live camera zoom!)
                // Only runs on frames with a real detected vehicle when full-frame OCR missed distant plate text.
                val roadVehicles = detectedObjects.filter {
                    it.label in setOf("car", "motorcycle", "bus", "truck") &&
                        it.score >= 0.38f &&
                        it.box.width >= 0.06f
                }
                if (plateDet == null && roadVehicles.isNotEmpty() && zoomedVehicleOcrPasses < 18) {
                    val topTargets = roadVehicles
                        .filter { it.box.width in 0.07f..0.52f }
                        .sortedByDescending { v ->
                            val centerBias = 1.0f - (abs(v.box.centerX - 0.5f) * 1.4f).coerceAtMost(0.8f)
                            v.box.area * v.score * centerBias
                        }
                        .take(2)
                    for (veh in topTargets) {
                        if (zoomedVehicleOcrPasses >= 18) break
                        zoomedVehicleOcrPasses++
                        val zoomedPlate = runZoomedVehiclePlatePass(
                            frame = frame,
                            vehicleBox = veh.box,
                            textRecognizer = textRecognizer,
                            frameTimestampUs = timeUs
                        )
                        if (zoomedPlate != null) {
                            plateDet = zoomedPlate
                            break
                        }
                    }
                }

                if (plateDet != null) {
                    val b = plateDet.boundingBox
                    plateTrack.add(
                        ViolationHeuristicAnalyzer.TrackPoint(
                            timestampUs = timeUs,
                            centerXNorm = b.exactCenterX() / frame.width.coerceAtLeast(1),
                            centerYNorm = b.exactCenterY() / frame.height.coerceAtLeast(1),
                            widthNorm = b.width().toFloat() / frame.width.coerceAtLeast(1),
                            heightNorm = b.height().toFloat() / frame.height.coerceAtLeast(1)
                        )
                    )
                }

                val topVehicle = roadVehicles.maxByOrNull { v ->
                    val centerBias = 1.0 - (abs(v.box.centerX - 0.5f) * 1.2).coerceAtMost(0.7)
                    v.box.area.toDouble() * v.score.toDouble() * centerBias
                }
                if (topVehicle != null) {
                    val vRect = normBoxToRect(topVehicle.box, frame.width, frame.height)
                    val vScore = topVehicle.box.area.toDouble() * 100.0 * topVehicle.score.toDouble()
                    if (vRect.width() >= 48 && vRect.height() >= 36 &&
                        (bestVehicleMatch == null || vScore > bestVehicleMatch.score)
                    ) {
                        bestVehicleFrame?.recycle()
                        bestVehicleFrame = frame.copy(Bitmap.Config.ARGB_8888, false)
                        bestVehicleMatch = BestVehicleMatch(
                            box = vRect,
                            label = topVehicle.label,
                            timestampUs = timeUs,
                            score = vScore
                        )
                    }
                }

                val lightState = classifyFrameTrafficLight(frame, detectedObjects)
                val visionInput = TrafficVisionRulesEngine.FrameVisionInput(
                    timestampMs = timeUs / 1000L,
                    objects = detectedObjects,
                    faceBoxes = faces.map { toNormBox(it.boundingBox, frame.width, frame.height) },
                    trafficLightState = lightState,
                    egoSpeedKmh = telemetry.speedKmh,
                    plateDetected = plateDet != null
                )
                val frameViolation = TrafficVisionRulesEngine.evaluateFrame(visionInput, previousVisionInput)
                if (frameViolation != null &&
                    (bestTfliteViolation == null || frameViolation.confidencePercent > bestTfliteViolation.confidencePercent)
                ) {
                    bestTfliteViolation = frameViolation
                }
                previousVisionInput = visionInput

                val frameBestFace = faces
                    .filter { it.boundingBox.width() >= 28 && it.boundingBox.height() >= 28 }
                    .maxByOrNull { face ->
                        val area = (face.boundingBox.width() * face.boundingBox.height()).toDouble()
                        val sharpness = estimateRegionSharpness(frame, face.boundingBox)
                        area * 0.02 + sharpness * 2.0
                    }

                var frameRetainedForPlate = false
                var frameRetainedForFace = false

                if (plateDet != null &&
                    (bestPlateDetection == null || plateDet.compositeScore > bestPlateDetection.compositeScore)
                ) {
                    bestPlateFrame?.recycle()
                    bestPlateFrame = frame.copy(Bitmap.Config.ARGB_8888, false)
                    bestPlateDetection = plateDet
                    frameRetainedForPlate = true
                }

                if (frameBestFace != null) {
                    totalFaceFramesDetected++
                    val box = Rect(frameBestFace.boundingBox)
                    val score = (box.width() * box.height()).toDouble() * 0.02 +
                        estimateRegionSharpness(frame, box) * 2.5
                    if (bestFaceMatch == null || score > bestFaceMatch.score) {
                        bestFaceFrame?.recycle()
                        bestFaceFrame = frame.copy(Bitmap.Config.ARGB_8888, false)
                        bestFaceMatch = BestFaceMatch(box = box, timestampUs = timeUs, score = score)
                        frameRetainedForFace = true
                    }
                }

                if (!frameRetainedForPlate || !frameRetainedForFace) {
                    frame.recycle()
                }
            }

            onProgress(
                ProcessingProgress(
                    currentFrame = totalFrames,
                    totalFrames = totalFrames,
                    stageMessage = "Grouping plate, face & video evidence..."
                )
            )

            // Combine Phase-2 TFLite EfficientDet-Lite0 detection with Tier-2 trajectory analysis
            val heuristicSuggestion = ViolationHeuristicAnalyzer.analyze(
                plateTrack = plateTrack,
                faceDetectedCount = totalFaceFramesDetected,
                egoSpeedKmh = telemetry.speedKmh,
                triggerSource = triggerSource
            )
            val violationSuggestion = bestTfliteViolation?.let { hit ->
                ViolationHeuristicAnalyzer.ViolationSuggestion(
                    violationType = hit.violationType,
                    confidencePercent = hit.confidencePercent,
                    reasoning = hit.reasoning
                )
            } ?: heuristicSuggestion

            val chosenFrame = bestPlateFrame ?: bestVehicleFrame ?: bestFaceFrame ?: fallbackFrame
                ?: throw IllegalStateException("Could not decode any video frames from clip.")

            val incidentsDir = File(context.filesDir, "incidents").apply { mkdirs() }
            val stamp = System.currentTimeMillis()

            val sourceFrameFile = File(incidentsDir, "src_frame_$stamp.jpg")
            FileOutputStream(sourceFrameFile).use { out ->
                chosenFrame.compress(Bitmap.CompressFormat.JPEG, 92, out)
            }

            // Save standalone Plate Zoom crop (if plate detected) OR Smart Vehicle Zoom crop (ONLY when a
            // real vehicle was detected — NEVER zooms empty roads or blank sky!)
            val plateRect = bestPlateDetection?.boundingBox
            val zoomTargetRect = plateRect ?: bestVehicleMatch?.box
            val zoomTargetFrame = if (plateRect != null) bestPlateFrame else bestVehicleFrame
            val zoomBoxLabel = if (plateRect != null) "" else (bestVehicleMatch?.label?.uppercase() ?: "")
            val zoomInsetTitle = if (plateRect != null) "PLATE ZOOM (2.5x)" else "VEHICLE ZOOM (2.2x)"

            var plateCropPath = ""
            if (zoomTargetRect != null && zoomTargetFrame != null) {
                val plateCropFile = File(incidentsDir, "plate_crop_$stamp.jpg")
                val cropBmp = compositor.extractAndSaveCrop(
                    sourceFrame = zoomTargetFrame,
                    box = zoomTargetRect,
                    outputFile = plateCropFile,
                    paddingRatioX = if (plateRect != null) 0.22f else 0.10f,
                    paddingRatioY = if (plateRect != null) 0.30f else 0.10f,
                    zoomFactor = if (plateRect != null) 2.5f else 2.2f
                )
                if (cropBmp != null) {
                    plateCropPath = plateCropFile.absolutePath
                    cropBmp.recycle()
                }
            }

            // Save standalone Driver/Rider Face crop (if visible)
            var faceCropPath = ""
            var faceCropBitmap: Bitmap? = null
            if (bestFaceMatch != null && bestFaceFrame != null) {
                val faceCropFile = File(incidentsDir, "face_crop_$stamp.jpg")
                faceCropBitmap = compositor.extractAndSaveCrop(
                    sourceFrame = bestFaceFrame,
                    box = bestFaceMatch.box,
                    outputFile = faceCropFile,
                    paddingRatioX = 0.35f,
                    paddingRatioY = 0.35f,
                    zoomFactor = 2.2f
                )
                if (faceCropBitmap != null) {
                    faceCropPath = faceCropFile.absolutePath
                }
            }

            // Show face bounding box on main frame if face came from the same frame timestamp as chosenFrame
            val chosenTimestampUs = bestPlateDetection?.frameTimestampUs ?: bestVehicleMatch?.timestampUs
            val faceBoxInMainFrame = if (
                bestFaceMatch != null &&
                (chosenTimestampUs == null || bestFaceMatch.timestampUs == chosenTimestampUs)
            ) {
                bestFaceMatch.box
            } else {
                null
            }

            val detectedPlateText = bestPlateDetection?.parsedPlate?.formattedPlate ?: UNREADABLE_PLATE
            val compositeBitmap = compositor.createCompositeBitmap(
                sourceFrame = chosenFrame,
                plateNumber = detectedPlateText,
                plateBox = zoomTargetRect,
                telemetry = telemetry,
                faceCropBitmap = faceCropBitmap,
                faceBoxInMainFrame = faceBoxInMainFrame,
                targetBoxLabel = zoomBoxLabel,
                zoomInsetTitle = zoomInsetTitle
            )
            faceCropBitmap?.recycle()

            val compositeFile = File(incidentsDir, "evidence_$stamp.jpg")
            val (savedFile, exportedImageUri) = compositor.saveCompositeToFile(
                composite = compositeBitmap,
                outputFile = compositeFile,
                alsoExportToGallery = true,
                telemetry = telemetry,
                plateNumber = detectedPlateText
            )
            compositeBitmap.recycle()

            val normalizedPlateBounds = zoomTargetRect?.let { "${it.left},${it.top},${it.right},${it.bottom}" }.orEmpty()
            val normalizedFaceBounds = faceBoxInMainFrame?.let { "${it.left},${it.top},${it.right},${it.bottom}" }.orEmpty()

            GroupedEvidenceOutput(
                detectedPlate = detectedPlateText,
                plateDetected = bestPlateDetection != null,
                compositeFile = savedFile,
                plateCropPath = plateCropPath,
                faceCropPath = faceCropPath,
                mediaStoreImageUri = exportedImageUri,
                sourceFrameFile = sourceFrameFile,
                normalizedPlateBounds = normalizedPlateBounds,
                normalizedFaceBounds = normalizedFaceBounds,
                violationSuggestion = violationSuggestion
            )
        } finally {
            bestPlateFrame?.recycle()
            bestVehicleFrame?.recycle()
            bestFaceFrame?.recycle()
            fallbackFrame?.recycle()
            runCatching { retriever.release() }
            runCatching { textRecognizer.close() }
            runCatching { faceDetector.close() }
            runCatching { objectDetector.close() }
        }
    }

    /**
     * Pass 2 Post-Processing Super-Zoom OCR:
     * Crops the lower plate/bumper zone of a detected vehicle, upscales 2.4x cleanly, runs ML Kit OCR,
     * and maps any detected Indian plate bounding box back into full-frame pixel coordinates.
     */
    private suspend fun runZoomedVehiclePlatePass(
        frame: Bitmap,
        vehicleBox: TrafficVisionRulesEngine.NormBox,
        textRecognizer: com.google.mlkit.vision.text.TextRecognizer,
        frameTimestampUs: Long
    ): PlateDetection? {
        val rawRect = normBoxToRect(vehicleBox, frame.width, frame.height)
        val roiLeft = (rawRect.left - (rawRect.width() * 0.05f).toInt()).coerceIn(0, frame.width - 2)
        val roiTop = (rawRect.top + (rawRect.height() * 0.22f).toInt()).coerceIn(0, frame.height - 2)
        val roiRight = (rawRect.right + (rawRect.width() * 0.05f).toInt()).coerceIn(roiLeft + 1, frame.width)
        val roiBottom = (rawRect.bottom + (rawRect.height() * 0.06f).toInt()).coerceIn(roiTop + 1, frame.height)
        val roiW = roiRight - roiLeft
        val roiH = roiBottom - roiTop
        if (roiW < 40 || roiH < 24) return null

        val scale = 2.4f
        val targetW = (roiW * scale).toInt().coerceIn(200, 960)
        val targetH = (roiH * scale).toInt().coerceIn(80, 720)
        val actualScaleX = targetW.toFloat() / roiW.toFloat()
        val actualScaleY = targetH.toFloat() / roiH.toFloat()

        val cropped = if (BuildConfig.INTERNAL_TESTING) {
            Bitmap.createBitmap(frame, roiLeft, roiTop, roiW, roiH)
        } else runCatching { Bitmap.createBitmap(frame, roiLeft, roiTop, roiW, roiH) }.getOrNull()
            ?: return null
        val upscaled = if (BuildConfig.INTERNAL_TESTING) {
            try {
                Bitmap.createScaledBitmap(cropped, targetW, targetH, true)
            } catch (error: Throwable) {
                cropped.recycle()
                throw error
            }
        } else runCatching { Bitmap.createScaledBitmap(cropped, targetW, targetH, true) }.getOrNull()
        if (upscaled !== cropped) cropped.recycle()
        if (upscaled == null) return null

        return try {
            val zoomedVisionText = if (BuildConfig.INTERNAL_TESTING) {
                withContext(NonCancellable) {
                    textRecognizer.process(InputImage.fromBitmap(upscaled, 0)).await()
                }.also { currentCoroutineContext().ensureActive() }
            } else runCatching {
                textRecognizer.process(InputImage.fromBitmap(upscaled, 0)).await()
            }.getOrNull() ?: return null
            val det = findBestPlateInFrame(zoomedVisionText, upscaled, frameTimestampUs) ?: return null
            val mappedBox = Rect(
                (roiLeft + (det.boundingBox.left / actualScaleX).toInt()).coerceIn(0, frame.width - 1),
                (roiTop + (det.boundingBox.top / actualScaleY).toInt()).coerceIn(0, frame.height - 1),
                (roiLeft + (det.boundingBox.right / actualScaleX).toInt()).coerceIn(1, frame.width),
                (roiTop + (det.boundingBox.bottom / actualScaleY).toInt()).coerceIn(1, frame.height)
            )
            det.copy(boundingBox = mappedBox)
        } finally {
            upscaled.recycle()
        }
    }

    private fun normBoxToRect(box: TrafficVisionRulesEngine.NormBox, width: Int, height: Int): Rect {
        val left = (box.left * width).toInt().coerceIn(0, width - 2)
        val top = (box.top * height).toInt().coerceIn(0, height - 2)
        val right = (box.right * width).toInt().coerceIn(left + 1, width)
        val bottom = (box.bottom * height).toInt().coerceIn(top + 1, height)
        return Rect(left, top, right, bottom)
    }

    private fun classifyFrameTrafficLight(
        frame: Bitmap,
        objects: List<TrafficVisionRulesEngine.DetectedObject>
    ): TrafficVisionRulesEngine.TrafficLightState {
        val lights = objects.filter { it.label == "traffic light" && it.score >= 0.35f }
        for (light in lights) {
            val state = TrafficLightColorClassifier.classifyLight(frame, light.box)
            if (state == TrafficVisionRulesEngine.TrafficLightState.RED) return state
        }
        return TrafficVisionRulesEngine.TrafficLightState.UNKNOWN
    }

    private fun toNormBox(rect: Rect, width: Int, height: Int): TrafficVisionRulesEngine.NormBox {
        val w = width.coerceAtLeast(1).toFloat()
        val h = height.coerceAtLeast(1).toFloat()
        return TrafficVisionRulesEngine.NormBox(
            left = (rect.left / w).coerceIn(0f, 1f),
            top = (rect.top / h).coerceIn(0f, 1f),
            right = (rect.right / w).coerceIn(0f, 1f),
            bottom = (rect.bottom / h).coerceIn(0f, 1f)
        )
    }

    suspend fun restampCompositeImage(
        incident: Incident,
        updatedPlate: String,
        updatedAddress: String = incident.address
    ): String? = withContext(Dispatchers.Default) {
        val sourceFile = File(incident.sourceFramePath)
        if (!sourceFile.exists()) return@withContext null

        val sourceBitmap = BitmapFactory.decodeFile(sourceFile.absolutePath) ?: return@withContext null
        val faceBitmap = incident.faceCropPath.takeIf { it.isNotBlank() }?.let {
            val f = File(it)
            if (f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null
        }

        try {
            val plateRect = parseRect(incident.plateBoundsNormalized)
            val faceRect = parseRect(incident.faceBoundsNormalized)
            val telemetry = TelemetrySnapshot(
                latitude = if (BuildConfig.INTERNAL_TESTING) 0.0 else incident.latitude,
                longitude = if (BuildConfig.INTERNAL_TESTING) 0.0 else incident.longitude,
                speedKmh = if (BuildConfig.INTERNAL_TESTING) 0f else incident.speedKmh,
                roadSideReference = incident.roadSideReference,
                address = updatedAddress,
                timestampMillis = incident.timestampMillis,
                hasLocationFix = !BuildConfig.INTERNAL_TESTING &&
                    (incident.latitude != 0.0 || incident.longitude != 0.0)
            )
            val composite = compositor.createCompositeBitmap(
                sourceFrame = sourceBitmap,
                plateNumber = updatedPlate.ifBlank { UNREADABLE_PLATE },
                plateBox = plateRect,
                telemetry = telemetry,
                faceCropBitmap = faceBitmap,
                faceBoxInMainFrame = faceRect
            )
            try {
                val outFile = File(
                    File(context.filesDir, "incidents").apply { mkdirs() },
                    "evidence_${incident.id}_${System.currentTimeMillis()}.jpg"
                )
                compositor.saveCompositeToFile(
                    composite = composite,
                    outputFile = outFile,
                    alsoExportToGallery = false,
                    telemetry = telemetry,
                    plateNumber = updatedPlate
                )
                if (incident.compositeImagePath.isNotBlank() &&
                    incident.compositeImagePath != outFile.absolutePath
                ) {
                    runCatching { File(incident.compositeImagePath).delete() }
                }
                outFile.absolutePath
            } finally {
                composite.recycle()
            }
        } finally {
            sourceBitmap.recycle()
            faceBitmap?.recycle()
        }
    }

    private fun requireInternalAnalysisResources(allowBackground: Boolean = false) {
        val state = DashcamController.state.value
        val snapshot = ResourceProtection.read(context)
        val driveActive = state.isServiceRunning || state.isRecordingBuffer ||
            DashcamController.isAndroidAutoConnected
        val reason = if (allowBackground) ResourceProtection.backgroundBlockReason(snapshot, driveActive)
            else ResourceProtection.analysisBlockReason(snapshot)
                ?: if (driveActive) ResourceProtection.BlockReason.DRIVE_ACTIVE else null
        if (reason != null) throw ResourceProtection.AnalysisDeferredException(reason)
    }

    private suspend fun saveInternalSensorCandidate(chunkFile: File, allowBackground: Boolean): Int {
        currentCoroutineContext().ensureActive()
        requireInternalAnalysisResources(allowBackground)
        check(chunkFile.exists() && chunkFile.length() >= 8 * 1024L) { "Recorded chunk is unavailable or incomplete." }
        val samples = TelemetrySidecarStore.readSamples(TelemetrySidecarStore.sidecarFileFor(chunkFile))
        val peak = samples.filter { it.gForce.isFinite() }.maxByOrNull { it.gForce } ?: return 0
        if (peak.gForce < 0.55f) return 0
        val destination = File(File(context.filesDir, "incidents").apply { mkdirs() },
            "sensor_candidate_${chunkFile.name}")
        if (incidentRepository.hasIncidentVideoPath(destination.absolutePath)) return 0
        val startUs = (peak.offsetMs - 15_000L).coerceAtLeast(0L) * 1000L
        val temporary = File(destination.parentFile, "${destination.nameWithoutExtension}.part")
        try {
            check(VideoClipTrimmer.trimSubClip(chunkFile, temporary, startUs, (peak.offsetMs + 10_000L) * 1000L)) {
                "Could not preserve sensor candidate clip."
            }
            currentCoroutineContext().ensureActive()
            requireInternalAnalysisResources(allowBackground)
            check(temporary.renameTo(destination)) { "Could not finalize preserved sensor candidate." }
        } finally {
            if (temporary.exists() && !temporary.delete()) {
                Log.w("IncidentProcessor", "Could not remove incomplete sensor-candidate temporary file.")
            }
            if (!destination.exists()) {
                val sidecar = TelemetrySidecarStore.sidecarFileFor(temporary)
                if (sidecar.exists() && !sidecar.delete()) {
                    Log.w("IncidentProcessor", "Could not remove incomplete sensor-candidate metadata.")
                }
            }
        }
        saveDeferredIncident(
            destination,
            TelemetrySidecarStore.lookupAtOffset(samples, peak.offsetMs, strict = true)
                ?: TelemetrySnapshot(timestampMillis = peak.epochMs),
            TriggerSource.INTERNAL_SENSOR_CANDIDATE
        )
        return 1
    }

    private suspend fun runInternalEvidencePipeline(
        videoFile: File,
        telemetry: TelemetrySnapshot,
        onProgress: (ProcessingProgress) -> Unit
    ): GroupedEvidenceOutput {
        check(internalAnalysisMutex.tryLock()) { "Another evidence analysis is active. Retry after it completes." }
        try {
            return withTimeout(60_000L) {
                requireInternalAnalysisResources()
                val retriever = MediaMetadataRetriever()
                val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                var detector: OnDeviceTrafficObjectDetector? = null
                var chosen: Bitmap? = null
                var bestPlate: PlateDetection? = null
                var chosenTimeUs = 0L
                var zoomPasses = 0
                val motion = EvidenceMotionAnalyzer()
                try {
                    detector = OnDeviceTrafficObjectDetector(context)
                    check(detector.isReady) { "Object model unavailable. Raw clip is saved; repair the model installation before retrying." }
                    retriever.setDataSource(videoFile.absolutePath)
                    val durationUs = (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull() ?: error("Video duration unavailable.")) * 1000L
                    val timestamps = com.roadwatch.app.domain.vision.EvidenceFrameSampler.timestamps(durationUs)
                    for ((index, timeUs) in timestamps.withIndex()) {
                        currentCoroutineContext().ensureActive()
                        requireInternalAnalysisResources()
                        onProgress(ProcessingProgress(index, timestamps.size, "Reviewing sampled plates; no violation verdict..."))
                        val frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                            retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST, 1280, 720)
                        } else {
                            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)?.let { original ->
                                val scale = minOf(1f, 1280f / original.width, 720f / original.height)
                                if (scale < 1f) {
                                    Bitmap.createScaledBitmap(original,
                                        (original.width * scale).toInt().coerceAtLeast(1),
                                        (original.height * scale).toInt().coerceAtLeast(1), true
                                    ).also { if (it !== original) original.recycle() }
                                } else original
                            }
                        } ?: continue
                        try {
                            // ML Kit Tasks do not cancel with the coroutine; retain input and mutex until completion.
                            val text = withContext(NonCancellable) {
                                recognizer.process(InputImage.fromBitmap(frame, 0)).await()
                            }
                            currentCoroutineContext().ensureActive()
                            requireInternalAnalysisResources()
                            var plate = findBestPlateInFrame(text, frame, timeUs)
                            if (plate == null && index % 4 == 0 && zoomPasses < 4) {
                                zoomPasses++
                                val vehicle = detector.detect(frame).filter {
                                    it.label in setOf("car", "motorcycle", "bus", "truck") &&
                                        it.score >= 0.38f && it.box.width in 0.07f..0.52f
                                }.maxByOrNull { it.box.area }
                                if (vehicle != null) {
                                    plate = runZoomedVehiclePlatePass(frame, vehicle.box, recognizer, timeUs)
                                    currentCoroutineContext().ensureActive()
                                    requireInternalAnalysisResources()
                                }
                            }
                            plate?.let {
                                motion.observe(EvidenceMotionAnalyzer.Observation(
                                    it.parsedPlate.compactPlate, timeUs,
                                    it.boundingBox.exactCenterX() / frame.width,
                                    it.boundingBox.width().toFloat() / frame.width
                                ))
                            }
                            val previousBest = bestPlate
                            val candidatePlate = plate
                            if (chosen == null || (candidatePlate != null &&
                                (previousBest == null || candidatePlate.compositeScore > previousBest.compositeScore))
                            ) {
                                chosen?.recycle()
                                chosen = frame.copy(Bitmap.Config.ARGB_8888, false)
                                bestPlate = candidatePlate
                                chosenTimeUs = timeUs
                            }
                        } finally {
                            frame.recycle()
                        }
                    }
                    currentCoroutineContext().ensureActive()
                    requireInternalAnalysisResources()
                    val source = chosen ?: error("No video frames could be decoded. Raw clip remains saved.")
                    val sidecar = TelemetrySidecarStore.readSamples(TelemetrySidecarStore.sidecarFileFor(videoFile))
                    val frameTelemetry = TelemetrySidecarStore.lookupAtOffset(sidecar, chosenTimeUs / 1000L, strict = true)
                        ?.takeIf { it.hasLocationFix } ?: TelemetrySnapshot(
                            timestampMillis = telemetry.timestampMillis,
                            address = "Frame location unavailable; incident time is approximate",
                            roadSideReference = "Unverified"
                        )
                    val directory = File(context.filesDir, "incidents").apply { mkdirs() }
                    val stamp = System.currentTimeMillis()
                    val sourceFile = File(directory, "src_frame_$stamp.jpg")
                    FileOutputStream(sourceFile).use { check(source.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
                    val plateFile = File(directory, "plate_crop_$stamp.jpg")
                    val plateBox = bestPlate?.boundingBox
                    val plateCrop = plateBox?.let { compositor.extractAndSaveCrop(source, it, plateFile) }
                    val cropPath = if (plateCrop != null) plateFile.absolutePath else ""
                    plateCrop?.recycle()
                    val plateText = bestPlate?.parsedPlate?.formattedPlate ?: UNREADABLE_PLATE
                    val composite = compositor.createCompositeBitmap(
                        sourceFrame = source, plateNumber = plateText, plateBox = plateBox, telemetry = frameTelemetry
                    )
                    val saved = try {
                        compositor.saveCompositeToFile(
                            composite, File(directory, "evidence_$stamp.jpg"),
                            alsoExportToGallery = false, telemetry = frameTelemetry, plateNumber = plateText
                        )
                    } finally {
                        composite.recycle()
                    }
                    onProgress(ProcessingProgress(timestamps.size, timestamps.size, "Evidence ready for manual review."))
                    GroupedEvidenceOutput(
                        plateText, bestPlate != null, saved.first, cropPath, "", saved.second,
                        sourceFile, plateBox?.let { "${it.left},${it.top},${it.right},${it.bottom}" }.orEmpty(), "",
                        motion.suggestion(bestPlate?.parsedPlate?.compactPlate)
                    )
                } finally {
                    chosen?.recycle()
                    retriever.release()
                    recognizer.close()
                    detector?.close()
                }
            }
        } finally {
            internalAnalysisMutex.unlock()
        }
    }

    private fun buildFrameTimestamps(durationUs: Long): List<Long> {
        val result = mutableListOf<Long>()
        var currentUs = 0L
        while (currentUs <= durationUs && result.size < MAX_FRAMES_TO_SCAN) {
            result.add(currentUs)
            currentUs += FRAME_INTERVAL_US
        }
        if (result.isEmpty()) result.add(0L)
        return result
    }

    private fun findBestPlateInFrame(
        visionText: Text,
        frame: Bitmap,
        frameTimestampUs: Long
    ): PlateDetection? {
        var best: PlateDetection? = null

        for (block in visionText.textBlocks) {
            val candidates = mutableListOf<Pair<String, Rect?>>()
            for (line in block.lines) {
                candidates.add(line.text to line.boundingBox)
            }
            for (i in 0 until block.lines.size - 1) {
                val l1 = block.lines[i]
                val l2 = block.lines[i + 1]
                candidates.add("${l1.text} ${l2.text}" to unionRects(l1.boundingBox, l2.boundingBox))
            }
            candidates.add(block.text to block.boundingBox)

            for ((rawText, rect) in candidates) {
                if (rect == null || rect.width() < 24 || rect.height() < 10) continue
                val parsed: ParsedPlate = IndianPlateRegexParser.parse(rawText) ?: continue
                val score = scoreDetection(parsed, rect, frame)
                if (best == null || score > best.compositeScore) {
                    best = PlateDetection(
                        parsedPlate = parsed,
                        boundingBox = Rect(rect),
                        frameTimestampUs = frameTimestampUs,
                        compositeScore = score
                    )
                }
            }
        }
        return best
    }

    private fun scoreDetection(parsed: ParsedPlate, box: Rect, frame: Bitmap): Double {
        val frameArea = (frame.width * frame.height).coerceAtLeast(1).toDouble()
        val boxArea = (box.width() * box.height()).toDouble()
        val areaRatio = (boxArea / frameArea).coerceIn(0.0, 0.35)
        val sizeScore = min(45.0, areaRatio * 1200.0)
        val aspect = box.width().toDouble() / box.height().coerceAtLeast(1).toDouble()
        val aspectScore = when {
            aspect in 1.2..6.0 -> 15.0
            aspect in 0.8..8.0 -> 5.0
            else -> -10.0
        }
        val sharpnessScore = estimateRegionSharpness(frame, box) * 0.25
        return parsed.score + sizeScore + aspectScore + sharpnessScore
    }

    private fun estimateRegionSharpness(frame: Bitmap, box: Rect): Double {
        val left = box.left.coerceIn(1, frame.width - 2)
        val top = box.top.coerceIn(1, frame.height - 2)
        val right = box.right.coerceIn(left + 1, frame.width - 1)
        val bottom = box.bottom.coerceIn(top + 1, frame.height - 1)

        val stepX = ((right - left) / 16).coerceAtLeast(1)
        val stepY = ((bottom - top) / 8).coerceAtLeast(1)

        var sumGrad = 0.0
        var count = 0
        var y = top
        while (y < bottom) {
            var x = left
            while (x < right) {
                val c = luminance(frame.getPixel(x, y))
                val cx = luminance(frame.getPixel((x + 1).coerceAtMost(frame.width - 1), y))
                val cy = luminance(frame.getPixel(x, (y + 1).coerceAtMost(frame.height - 1)))
                sumGrad += abs(c - cx) + abs(c - cy)
                count++
                x += stepX
            }
            y += stepY
        }
        return if (count == 0) 0.0 else (sumGrad / count).coerceAtMost(100.0)
    }

    private fun luminance(pixel: Int): Double =
        0.299 * Color.red(pixel) + 0.587 * Color.green(pixel) + 0.114 * Color.blue(pixel)

    private fun unionRects(a: Rect?, b: Rect?): Rect? {
        if (a == null) return b
        if (b == null) return a
        return Rect(min(a.left, b.left), min(a.top, b.top), maxOf(a.right, b.right), maxOf(a.bottom, b.bottom))
    }

    private fun parseRect(encoded: String): Rect? {
        val parts = encoded.split(",").mapNotNull { it.trim().toIntOrNull() }
        if (parts.size != 4) return null
        return Rect(parts[0], parts[1], parts[2], parts[3])
    }
}
