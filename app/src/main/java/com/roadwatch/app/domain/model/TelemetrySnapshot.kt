package com.roadwatch.app.domain.model

data class TelemetrySnapshot(
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    val accuracyMeters: Float = 999f,
    val speedKmh: Float = 0f,
    val bearingDegrees: Float = 0f,
    val hasBearing: Boolean = false,
    val roadSideReference: String = "Left Side (India LHT)",
    val address: String = "Acquiring Satellite GPS...",
    val timestampMillis: Long = System.currentTimeMillis(),
    val lastFixTimestampMillis: Long = 0L,
    val hasLocationFix: Boolean = false,
    val isEstimatedOffline: Boolean = false
)
