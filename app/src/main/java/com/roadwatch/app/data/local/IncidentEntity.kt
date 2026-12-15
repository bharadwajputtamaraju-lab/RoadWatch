package com.roadwatch.app.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey
import com.roadwatch.app.domain.model.Incident
import com.roadwatch.app.domain.model.IncidentStatus
import com.roadwatch.app.domain.model.TriggerSource
import com.roadwatch.app.domain.model.ViolationType

@Entity(tableName = "incidents")
data class IncidentEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val plateNumber: String,
    val violationType: String,
    val status: String,
    val triggerSource: String = TriggerSource.MANUAL.name,
    val timestampMillis: Long,
    val latitude: Double,
    val longitude: Double,
    val address: String,
    val speedKmh: Float,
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
) {
    fun toDomain(): Incident = Incident(
        id = id,
        plateNumber = plateNumber,
        violationType = ViolationType.fromDisplayName(violationType),
        status = IncidentStatus.fromName(status),
        triggerSource = TriggerSource.fromName(triggerSource),
        timestampMillis = timestampMillis,
        latitude = latitude,
        longitude = longitude,
        address = address,
        speedKmh = speedKmh,
        roadSideReference = roadSideReference,
        compositeImagePath = compositeImagePath,
        plateCropPath = plateCropPath,
        faceCropPath = faceCropPath,
        videoClipPath = videoClipPath,
        mediaStoreVideoUri = mediaStoreVideoUri,
        mediaStoreImageUri = mediaStoreImageUri,
        sourceFramePath = sourceFramePath,
        plateBoundsNormalized = plateBoundsNormalized,
        faceBoundsNormalized = faceBoundsNormalized,
        aiViolationReason = aiViolationReason,
        aiConfidencePercent = aiConfidencePercent,
        isPriorityAccident = isPriorityAccident,
        isProtected = isProtected
    )

    companion object {
        fun fromDomain(incident: Incident): IncidentEntity = IncidentEntity(
            id = incident.id,
            plateNumber = incident.plateNumber,
            violationType = incident.violationType.displayName,
            status = incident.status.name,
            triggerSource = incident.triggerSource.name,
            timestampMillis = incident.timestampMillis,
            latitude = incident.latitude,
            longitude = incident.longitude,
            address = incident.address,
            speedKmh = incident.speedKmh,
            roadSideReference = incident.roadSideReference,
            compositeImagePath = incident.compositeImagePath,
            plateCropPath = incident.plateCropPath,
            faceCropPath = incident.faceCropPath,
            videoClipPath = incident.videoClipPath,
            mediaStoreVideoUri = incident.mediaStoreVideoUri,
            mediaStoreImageUri = incident.mediaStoreImageUri,
            sourceFramePath = incident.sourceFramePath,
            plateBoundsNormalized = incident.plateBoundsNormalized,
            faceBoundsNormalized = incident.faceBoundsNormalized,
            aiViolationReason = incident.aiViolationReason,
            aiConfidencePercent = incident.aiConfidencePercent,
            isPriorityAccident = incident.isPriorityAccident,
            isProtected = incident.isProtected
        )
    }
}
