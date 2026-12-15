package com.roadwatch.app.domain.telemetry

import android.util.Log
import com.roadwatch.app.BuildConfig
import com.roadwatch.app.domain.model.TelemetrySnapshot
import java.io.File
import java.io.FileWriter
import java.util.Locale

/**
 * Sampled telemetry alongside each video chunk, not exact frame-level measurements.
 * Strict lookup preserves availability and freshness; media synchronization needs device validation.
 */
object TelemetrySidecarStore {

    data class TelemetrySample(
        val offsetMs: Long,
        val epochMs: Long,
        val lat: Double,
        val lng: Double,
        val speedKmh: Float,
        val bearing: Float,
        val hasBearing: Boolean,
        val roadSide: String,
        val gForce: Float,
        val hasSpeed: Boolean = false,
        val speedAgeMillis: Long? = null,
        val speedAccuracyMetersPerSecond: Float? = null,
        val locationAccuracyMeters: Float? = null,
        val lastFixTimestampMillis: Long = 0L,
        val hasLocationFix: Boolean = false,
        val isEstimatedOffline: Boolean = false,
        val fixProvider: String? = null
    )

    fun sidecarFileFor(videoFile: File): File =
        File(videoFile.parentFile, "${videoFile.nameWithoutExtension}.jsonl")

    fun scannedMarkerFor(videoFile: File): File =
        File(videoFile.parentFile, "${videoFile.nameWithoutExtension}.scanned")

    fun appendSample(sidecarFile: File, sample: TelemetrySample) {
        runCatching {
            sidecarFile.parentFile?.mkdirs()
            FileWriter(sidecarFile, true).use { fw ->
                fw.appendLine(serializeLine(sample))
            }
        }.onFailure { if (BuildConfig.INTERNAL_TESTING) Log.e("TelemetrySidecarStore", "Telemetry sample could not be saved; frame metadata will be unavailable.", it) }
    }

    fun readSamples(sidecarFile: File): List<TelemetrySample> {
        if (!sidecarFile.exists()) return emptyList()
        return runCatching {
            sidecarFile.readLines().mapNotNull(::parseLine).sortedBy { it.offsetMs }
        }.onFailure { if (BuildConfig.INTERNAL_TESTING) Log.e("TelemetrySidecarStore", "Telemetry could not be read; refusing to infer frame speed.", it) }
            .getOrDefault(emptyList())
    }

    /**
     * Looks up sampled telemetry at [targetOffsetMs], with conservative provenance checks in strict mode.
     */
    fun lookupAtOffset(
        samples: List<TelemetrySample>,
        targetOffsetMs: Long,
        strict: Boolean = false
    ): TelemetrySnapshot? {
        if (strict) return lookupStrict(samples, targetOffsetMs)
        if (samples.isEmpty()) return null
        if (samples.size == 1 || targetOffsetMs <= samples.first().offsetMs) {
            return samples.first().toSnapshot()
        }
        if (targetOffsetMs >= samples.last().offsetMs) {
            return samples.last().toSnapshot()
        }

        // Find bracketing samples
        var low = 0
        var high = samples.lastIndex
        while (low + 1 < high) {
            val mid = (low + high) ushr 1
            if (samples[mid].offsetMs <= targetOffsetMs) low = mid else high = mid
        }

        val a = samples[low]
        val b = samples[high]
        val span = (b.offsetMs - a.offsetMs).coerceAtLeast(1L)
        val fraction = ((targetOffsetMs - a.offsetMs).toDouble() / span.toDouble()).coerceIn(0.0, 1.0)

        val lat = a.lat + (b.lat - a.lat) * fraction
        val lng = a.lng + (b.lng - a.lng) * fraction
        val speed = (a.speedKmh + (b.speedKmh - a.speedKmh) * fraction).toFloat()
        val epoch = a.epochMs + ((b.epochMs - a.epochMs) * fraction).toLong()
        val nearest = if (fraction < 0.5) a else b

        return TelemetrySnapshot(
            latitude = lat,
            longitude = lng,
            speedKmh = speed,
            bearingDegrees = nearest.bearing,
            hasBearing = nearest.hasBearing,
            roadSideReference = nearest.roadSide,
            address = "GNSS Synced (Lookup address on review)",
            timestampMillis = epoch,
            lastFixTimestampMillis = epoch,
            hasLocationFix = lat != 0.0 || lng != 0.0,
            isEstimatedOffline = false
        )
    }

    /**
     * Strict callers must check hasSpeed, not speedKmh alone. Samples must be sorted by offset.
     * Outside the recorded range, or where provenance/freshness is uncertain, speed is unknown.
     */
    private fun lookupStrict(samples: List<TelemetrySample>, target: Long): TelemetrySnapshot? {
        if (samples.isEmpty()) return null
        val base = lookupAtOffset(samples, target)!!
        fun unknown() = base.copy(
            latitude = 0.0, longitude = 0.0,
            speedKmh = 0f, hasSpeed = false, speedAgeMillis = null,
            speedAccuracyMetersPerSecond = null, locationAccuracyMeters = null,
            lastFixTimestampMillis = 0L, hasLocationFix = false, fixProvider = null
        )
        if (target < samples.first().offsetMs || target > samples.last().offsetMs) return unknown()
        val index = samples.binarySearch { it.offsetMs.compareTo(target) }
        if (index >= 0) {
            val s = samples[index]
            return s.toStrictSnapshot(base)
        }
        val insertion = -index - 1
        val a = samples[insertion - 1]
        val b = samples[insertion]
        val span = b.offsetMs - a.offsetMs
        if (span <= 0L || span > SpeedMeasurement.MAX_INTERPOLATION_GAP_MILLIS) return unknown()
        val aAge = a.speedAgeMillis?.takeIf { it in 0..SpeedMeasurement.MAX_AGE_MILLIS } ?: return unknown()
        val bAge = b.speedAgeMillis?.takeIf { it in 0..SpeedMeasurement.MAX_AGE_MILLIS } ?: return unknown()

        // Locate the actual measurements, not merely the times at which they were sampled.
        val aFix = a.offsetMs - aAge
        val bFix = b.offsetMs - bAge
        if (aFix > target || bFix < aFix ||
            bFix - aFix > SpeedMeasurement.MAX_INTERPOLATION_GAP_MILLIS
        ) return unknown()
        if (target > bFix && aFix != bFix) {
            val latestAge = target - bFix
            if (latestAge > SpeedMeasurement.MAX_AGE_MILLIS) return unknown()
            return b.toStrictSnapshot(base).copy(speedAgeMillis = latestAge)
        }
        val age = target - aFix
        if (age > SpeedMeasurement.MAX_AGE_MILLIS) return unknown()
        val fraction = if (aFix == bFix) 0.0 else (target - aFix).toDouble() / (bFix - aFix)
        val hasSpeed = a.usableSpeed() && b.usableSpeed() &&
            (aFix != bFix || a.speedKmh == b.speedKmh)
        val speed = if (!hasSpeed) 0f else if (aFix == bFix) {
            a.speedKmh
        } else {
            (a.speedKmh + (b.speedKmh - a.speedKmh) * fraction).toFloat()
        }
        val locationAccuracy = maxKnown(a.locationAccuracyMeters, b.locationAccuracyMeters)
        val hasLocation = a.usableLocation() && b.usableLocation() &&
            (aFix != bFix || (a.lat == b.lat && a.lng == b.lng))
        return base.copy(
            latitude = if (hasLocation) a.lat + (b.lat - a.lat) * fraction else 0.0,
            longitude = if (hasLocation) a.lng + (b.lng - a.lng) * fraction else 0.0,
            speedKmh = speed,
            hasSpeed = hasSpeed,
            speedAgeMillis = age,
            speedAccuracyMetersPerSecond = maxKnown(a.speedAccuracyMetersPerSecond, b.speedAccuracyMetersPerSecond),
            locationAccuracyMeters = locationAccuracy,
            accuracyMeters = locationAccuracy ?: 999f,
            lastFixTimestampMillis = a.lastFixTimestampMillis,
            hasLocationFix = hasLocation,
            isEstimatedOffline = a.isEstimatedOffline || b.isEstimatedOffline,
            fixProvider = if (a.fixProvider == b.fixProvider) a.fixProvider else null
        )
    }

    private fun maxKnown(a: Float?, b: Float?): Float? =
        if (a != null && b != null && a.isFinite() && b.isFinite() && a >= 0f && b >= 0f) maxOf(a, b) else null

    private fun TelemetrySample.usableSpeed(): Boolean =
        hasLocationFix && !isEstimatedOffline &&
            SpeedMeasurement.isUsable(hasSpeed, speedKmh, speedAgeMillis)

    private fun TelemetrySample.toStrictSnapshot(base: TelemetrySnapshot): TelemetrySnapshot =
        base.copy(
            speedKmh = if (usableSpeed()) speedKmh else 0f,
            hasSpeed = usableSpeed(),
            speedAgeMillis = speedAgeMillis,
            speedAccuracyMetersPerSecond = speedAccuracyMetersPerSecond,
            locationAccuracyMeters = locationAccuracyMeters,
            accuracyMeters = locationAccuracyMeters ?: 999f,
            lastFixTimestampMillis = lastFixTimestampMillis,
            latitude = if (usableLocation()) lat else 0.0,
            longitude = if (usableLocation()) lng else 0.0,
            hasLocationFix = usableLocation(),
            isEstimatedOffline = isEstimatedOffline,
            fixProvider = fixProvider
        )

    private fun TelemetrySample.usableLocation(): Boolean =
        hasLocationFix && !isEstimatedOffline &&
            speedAgeMillis != null && speedAgeMillis in 0..SpeedMeasurement.MAX_AGE_MILLIS &&
            lat.isFinite() && lat in -90.0..90.0 && lng.isFinite() && lng in -180.0..180.0 &&
            locationAccuracyMeters?.let { it.isFinite() && it in 0f..25f } == true

    fun serializeLine(s: TelemetrySample): String {
        val safeSide = s.roadSide.replace("\"", "'").replace("\n", " ")
        val legacy = String.format(
            Locale.US,
            """{"o":%d,"t":%d,"lat":%.6f,"lng":%.6f,"spd":%.2f,"hdg":%.1f,"hb":%b,"g":%.2f,"side":"%s"}""",
            s.offsetMs, s.epochMs, s.lat, s.lng, s.speedKmh, s.bearing, s.hasBearing, s.gForce, safeSide
        )
        // Keep the existing writer's bytes unchanged until callers explicitly provide metadata.
        if (!s.hasSpeed && s.speedAgeMillis == null && s.speedAccuracyMetersPerSecond == null &&
            s.locationAccuracyMeters == null && s.lastFixTimestampMillis == 0L &&
            !s.hasLocationFix && !s.isEstimatedOffline && s.fixProvider == null
        ) return legacy
        val safeProvider = s.fixProvider?.replace("\\", "")?.replace("\"", "'")
            ?.replace("\n", " ")?.replace("\r", " ")
        fun number(value: Float?): String =
            if (value != null && value.isFinite() && value >= 0f) value.toString() else "null"
        return String.format(
            Locale.US,
            """%s,"sv":%b,"sa":%s,"sacc":%s,"lacc":%s,"ft":%d,"lf":%b,"est":%b,"provider":%s}""",
            legacy.dropLast(1),
            s.hasSpeed, s.speedAgeMillis?.toString() ?: "null", number(s.speedAccuracyMetersPerSecond),
            number(s.locationAccuracyMeters), s.lastFixTimestampMillis, s.hasLocationFix, s.isEstimatedOffline,
            safeProvider?.let { "\"$it\"" } ?: "null"
        )
    }

    fun parseLine(line: String): TelemetrySample? {
        val trimmed = line.trim()
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null
        return runCatching {
            val offsetMs = extractLong(trimmed, "\"o\":") ?: return null
            val epochMs = extractLong(trimmed, "\"t\":") ?: return null
            val lat = extractDouble(trimmed, "\"lat\":") ?: 0.0
            val lng = extractDouble(trimmed, "\"lng\":") ?: 0.0
            val speed = extractDouble(trimmed, "\"spd\":")?.toFloat() ?: 0f
            val bearing = extractDouble(trimmed, "\"hdg\":")?.toFloat() ?: 0f
            val hasBearing = trimmed.contains("\"hb\":true")
            val gForce = extractDouble(trimmed, "\"g\":")?.toFloat() ?: 0f
            val side = extractString(trimmed, "\"side\":\"") ?: "Left Side (India LHT)"
            TelemetrySample(
                offsetMs, epochMs, lat, lng, speed, bearing, hasBearing, side, gForce,
                hasSpeed = extractToken(trimmed, "\"sv\":") == "true",
                speedAgeMillis = extractLong(trimmed, "\"sa\":"),
                speedAccuracyMetersPerSecond = extractNonnegativeFloat(trimmed, "\"sacc\":"),
                locationAccuracyMeters = extractNonnegativeFloat(trimmed, "\"lacc\":"),
                lastFixTimestampMillis = extractLong(trimmed, "\"ft\":") ?: 0L,
                hasLocationFix = extractToken(trimmed, "\"lf\":") == "true",
                isEstimatedOffline = extractToken(trimmed, "\"est\":") == "true",
                fixProvider = extractString(trimmed, "\"provider\":\"")
            )
        }.getOrNull()
    }

    private fun TelemetrySample.toSnapshot(): TelemetrySnapshot = TelemetrySnapshot(
        latitude = lat,
        longitude = lng,
        speedKmh = speedKmh,
        bearingDegrees = bearing,
        hasBearing = hasBearing,
        roadSideReference = roadSide,
        address = "GNSS Synced (Lookup address on review)",
        timestampMillis = epochMs,
        lastFixTimestampMillis = epochMs,
        hasLocationFix = lat != 0.0 || lng != 0.0
    )

    private fun extractLong(json: String, key: String): Long? =
        extractToken(json, key)?.toLongOrNull()

    private fun extractDouble(json: String, key: String): Double? =
        extractToken(json, key)?.toDoubleOrNull()

    private fun extractNonnegativeFloat(json: String, key: String): Float? =
        extractToken(json, key)?.toFloatOrNull()?.takeIf { it.isFinite() && it >= 0f }

    private fun extractToken(json: String, key: String): String? {
        val start = json.indexOf(key)
        if (start < 0) return null
        val valStart = start + key.length
        var end = valStart
        while (end < json.length && json[end] != ',' && json[end] != '}') end++
        return json.substring(valStart, end).trim()
    }

    private fun extractString(json: String, key: String): String? {
        val start = json.indexOf(key)
        if (start < 0) return null
        val valStart = start + key.length
        val end = json.indexOf('"', valStart)
        if (end < 0) return null
        return json.substring(valStart, end)
    }
}
