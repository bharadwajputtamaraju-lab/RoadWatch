package com.roadwatch.app.domain.telemetry

import com.roadwatch.app.domain.model.TelemetrySnapshot
import java.io.File
import java.io.FileWriter
import java.util.Locale

/**
 * 1 Hz Synchronized Sidecar Telemetry Store (.jsonl alongside every 2-minute ring chunk).
 *
 * Allows extracting exact frame-level GPS coordinates, IST timestamp, speed, heading,
 * and India LHT road-side reference for ANY frame in an 8-hour drive without capturing
 * separate still photos while driving. (~10 KB per 2-minute chunk = ~2.5 MB per 8 hours.)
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
        val gForce: Float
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
        }
    }

    fun readSamples(sidecarFile: File): List<TelemetrySample> {
        if (!sidecarFile.exists()) return emptyList()
        return runCatching {
            sidecarFile.readLines().mapNotNull(::parseLine).sortedBy { it.offsetMs }
        }.getOrDefault(emptyList())
    }

    /**
     * Looks up and linearly interpolates exact GPS coordinates & speed at [targetOffsetMs]
     * inside a recorded video chunk.
     */
    fun lookupAtOffset(samples: List<TelemetrySample>, targetOffsetMs: Long): TelemetrySnapshot? {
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

    fun serializeLine(s: TelemetrySample): String {
        val safeSide = s.roadSide.replace("\"", "'").replace("\n", " ")
        return String.format(
            Locale.US,
            """{"o":%d,"t":%d,"lat":%.6f,"lng":%.6f,"spd":%.2f,"hdg":%.1f,"hb":%b,"g":%.2f,"side":"%s"}""",
            s.offsetMs, s.epochMs, s.lat, s.lng, s.speedKmh, s.bearing, s.hasBearing, s.gForce, safeSide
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
            TelemetrySample(offsetMs, epochMs, lat, lng, speed, bearing, hasBearing, side, gForce)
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
