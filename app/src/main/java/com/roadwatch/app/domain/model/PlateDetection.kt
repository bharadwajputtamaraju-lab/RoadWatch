package com.roadwatch.app.domain.model

import android.graphics.Rect

enum class PlateFormatType {
    STANDARD_STATE,
    BHARAT_SERIES
}

data class ParsedPlate(
    val formattedPlate: String,
    val compactPlate: String,
    val formatType: PlateFormatType,
    val correctionCount: Int,
    val isKnownStateCode: Boolean,
    val score: Double
)

data class PlateDetection(
    val parsedPlate: ParsedPlate,
    val boundingBox: Rect,
    val frameTimestampUs: Long,
    val compositeScore: Double
)

data class ProcessingProgress(
    val currentFrame: Int,
    val totalFrames: Int,
    val stageMessage: String
)

data class ProcessingResult(
    val incidentId: Long,
    val detectedPlate: String,
    val plateDetected: Boolean,
    val compositeImagePath: String,
    val videoClipPath: String
)
