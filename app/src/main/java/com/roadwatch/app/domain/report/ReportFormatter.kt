package com.roadwatch.app.domain.report

import com.roadwatch.app.domain.model.ViolationType
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Formats WhatsApp traffic violation reports, IST timestamps, and phone numbers for dispatch.
 */
object ReportFormatter {

    val IST_ZONE: ZoneId = ZoneId.of("Asia/Kolkata")

    private val DISPLAY_TIMESTAMP_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm:ss a 'IST'", Locale.US)

    private val BANNER_TIMESTAMP_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm:ss 'IST'", Locale.US)

    fun formatTimestampIst(epochMillis: Long): String {
        return Instant.ofEpochMilli(epochMillis)
            .atZone(IST_ZONE)
            .format(DISPLAY_TIMESTAMP_FORMATTER)
    }

    fun formatBannerTimestampIst(epochMillis: Long): String {
        return Instant.ofEpochMilli(epochMillis)
            .atZone(IST_ZONE)
            .format(BANNER_TIMESTAMP_FORMATTER)
    }

    fun formatCoordinates(latitude: Double, longitude: Double): Pair<String, String> {
        val latStr = String.format(Locale.US, "%.6f", latitude)
        val lngStr = String.format(Locale.US, "%.6f", longitude)
        return latStr to lngStr
    }

    fun formatWhatsAppReport(
        violationType: ViolationType,
        plateNumber: String,
        timestampMillis: Long,
        address: String,
        latitude: Double,
        longitude: Double,
        roadSideReference: String = ""
    ): String {
        val cleanPlate = plateNumber.trim().uppercase(Locale.US).ifBlank { "UNREADABLE" }
        val cleanAddress = address.trim().ifBlank { "Location Unavailable" }
        val formattedTime = formatTimestampIst(timestampMillis)
        val (latStr, lngStr) = formatCoordinates(latitude, longitude)

        return buildString {
            appendLine("*TRAFFIC VIOLATION REPORT*")
            appendLine("• *Violation:* ${violationType.reportLabel}")
            appendLine("• *Vehicle No:* $cleanPlate")
            appendLine("• *Date & Time:* $formattedTime")
            if (roadSideReference.isNotBlank()) {
                appendLine("• *Travel Side & Heading:* ${roadSideReference.trim()}")
            }
            appendLine("• *Location:* $cleanAddress ($latStr, $lngStr)")
            append("• *Map Link:* https://maps.google.com/?q=$latStr,$lngStr")
        }
    }

    /**
     * Converts a phone number such as "+91 90102-03626" into digits-only international format
     * suitable for WhatsApp JID ("919010203626@s.whatsapp.net").
     */
    fun toWhatsAppJid(rawPhoneNumber: String): String? {
        val digits = rawPhoneNumber.filter { it.isDigit() }
        if (digits.length < 10) return null
        val normalized = if (digits.length == 10) "91$digits" else digits
        return "$normalized@s.whatsapp.net"
    }
}
