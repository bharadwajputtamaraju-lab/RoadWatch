package com.roadwatch.app.domain.model

data class Incident(
    val id: Long = 0L,
    val plateNumber: String,
    val violationType: ViolationType = ViolationType.LANE_CUTTING,
    val status: IncidentStatus = IncidentStatus.DRAFT,
    val triggerSource: TriggerSource = TriggerSource.MANUAL,
    val timestampMillis: Long,
    val latitude: Double,
    val longitude: Double,
    val address: String,
    val speedKmh: Float = 0f,
    val roadSideReference: String = "",
    val compositeImagePath: String,
    val plateCropPath: String = "",
    val faceCropPath: String = "",
    val videoClipPath: String,
    val mediaStoreVideoUri: String = "",
    val mediaStoreImageUri: String = "",
    val sourceFramePath: String = "",
    val plateBoundsNormalized: String = "",
    val faceBoundsNormalized: String = "",
    val aiViolationReason: String = "",
    val aiConfidencePercent: Int = 0,
    val isPriorityAccident: Boolean = false,
    val isProtected: Boolean = false
)
