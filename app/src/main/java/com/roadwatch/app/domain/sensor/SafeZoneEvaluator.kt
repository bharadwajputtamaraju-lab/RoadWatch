package com.roadwatch.app.domain.sensor

import com.roadwatch.app.domain.model.SafeZonePlace
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure Kotlin 100% offline Safe-Zone & Trusted Wi-Fi suppressor.
 *
 * Evaluates both Home and Office boundaries using:
 *  1. Trusted Wi-Fi matching (SSID or router BSSID) — works reliably indoors even when GPS is poor
 *     or location services are temporarily unavailable.
 *  2. Offline Haversine GPS geofencing (default 150m radius) — works completely without internet.
 */
object SafeZoneEvaluator {

    data class SafeZoneResult(
        val isSuppressed: Boolean,
        val activeZoneTitle: String = "",
        val suppressionReason: String = ""
    )

    fun evaluate(
        homeZone: SafeZonePlace,
        officeZone: SafeZonePlace,
        currentLat: Double,
        currentLng: Double,
        hasLocationFix: Boolean,
        currentWifiSsid: String?,
        currentWifiBssid: String?
    ): SafeZoneResult {
        // 1. Trusted Wi-Fi checks first (instant, immune to indoor GPS drift!)
        if (matchesTrustedWifi(homeZone, currentWifiSsid, currentWifiBssid)) {
            val ssidLabel = homeZone.wifiSsid.ifBlank { "Home Wi-Fi" }
            return SafeZoneResult(
                isSuppressed = true,
                activeZoneTitle = "Home",
                suppressionReason = "Paused on Home Wi-Fi ($ssidLabel)"
            )
        }

        if (matchesTrustedWifi(officeZone, currentWifiSsid, currentWifiBssid)) {
            val ssidLabel = officeZone.wifiSsid.ifBlank { "Office Wi-Fi" }
            return SafeZoneResult(
                isSuppressed = true,
                activeZoneTitle = "Office",
                suppressionReason = "Paused on Office Wi-Fi ($ssidLabel)"
            )
        }

        // 2. Offline Haversine GPS Geofence checks (works with zero network!)
        if (hasLocationFix && (currentLat != 0.0 || currentLng != 0.0)) {
            if (homeZone.hasGpsBoundary) {
                val distM = haversineDistanceMeters(
                    currentLat,
                    currentLng,
                    homeZone.latitude,
                    homeZone.longitude
                )
                if (distM <= homeZone.radiusMeters) {
                    return SafeZoneResult(
                        isSuppressed = true,
                        activeZoneTitle = "Home",
                        suppressionReason = "Paused inside Home Safe Zone (${distM.toInt()}m)"
                    )
                }
            }

            if (officeZone.hasGpsBoundary) {
                val distM = haversineDistanceMeters(
                    currentLat,
                    currentLng,
                    officeZone.latitude,
                    officeZone.longitude
                )
                if (distM <= officeZone.radiusMeters) {
                    return SafeZoneResult(
                        isSuppressed = true,
                        activeZoneTitle = "Office",
                        suppressionReason = "Paused inside Office Safe Zone (${distM.toInt()}m)"
                    )
                }
            }
        }

        return SafeZoneResult(isSuppressed = false)
    }

    fun matchesTrustedWifi(
        zone: SafeZonePlace,
        currentSsid: String?,
        currentBssid: String?
    ): Boolean {
        val cleanSsid = currentSsid?.trim()?.removeSurrounding("\"")?.takeIf {
            it.isNotBlank() && !it.equals("<unknown ssid>", ignoreCase = true)
        }
        val cleanBssid = currentBssid?.trim()?.takeIf {
            it.isNotBlank() && it != "02:00:00:00:00:00"
        }

        if (zone.wifiSsid.isNotBlank() && cleanSsid != null &&
            zone.wifiSsid.equals(cleanSsid, ignoreCase = true)
        ) {
            return true
        }
        if (zone.wifiBssid.isNotBlank() && cleanBssid != null &&
            zone.wifiBssid.equals(cleanBssid, ignoreCase = true)
        ) {
            return true
        }
        return false
    }

    fun haversineDistanceMeters(
        lat1: Double,
        lon1: Double,
        lat2: Double,
        lon2: Double
    ): Double {
        val earthRadiusM = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2) * sin(dLon / 2)
        val c = 2 * atan2(sqrt(a), sqrt(1 - a))
        return earthRadiusM * c
    }
}
