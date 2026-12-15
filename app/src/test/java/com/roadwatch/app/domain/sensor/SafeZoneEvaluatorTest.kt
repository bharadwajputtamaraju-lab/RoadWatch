package com.roadwatch.app.domain.sensor

import com.roadwatch.app.domain.model.SafeZonePlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafeZoneEvaluatorTest {

    private val home = SafeZonePlace(
        latitude = 17.469005,
        longitude = 78.336396,
        radiusMeters = 150f,
        label = "Gachibowli Home",
        wifiSsid = "ACT_307_5G",
        wifiBssid = "AA:BB:CC:11:22:33"
    )

    private val office = SafeZonePlace(
        latitude = 17.440081,
        longitude = 78.348915,
        radiusMeters = 150f,
        label = "HITEC City Office",
        wifiSsid = "Corp_Secure_WiFi"
    )

    @Test
    fun `suppresses recording on trusted Home or Office Wi-Fi even when GPS has no fix`() {
        val homeWifiRes = SafeZoneEvaluator.evaluate(
            homeZone = home,
            officeZone = office,
            currentLat = 0.0,
            currentLng = 0.0,
            hasLocationFix = false,
            currentWifiSsid = "\"ACT_307_5G\"",
            currentWifiBssid = null
        )
        assertTrue(homeWifiRes.isSuppressed)
        assertEquals("Home", homeWifiRes.activeZoneTitle)

        // Matches by BSSID even if Android hides SSID when location toggle is off
        val bssidFallback = SafeZoneEvaluator.evaluate(
            homeZone = home,
            officeZone = office,
            currentLat = 0.0,
            currentLng = 0.0,
            hasLocationFix = false,
            currentWifiSsid = "<unknown ssid>",
            currentWifiBssid = "AA:BB:CC:11:22:33"
        )
        assertTrue(bssidFallback.isSuppressed)
        assertEquals("Home", bssidFallback.activeZoneTitle)

        val officeWifiRes = SafeZoneEvaluator.evaluate(
            homeZone = home,
            officeZone = office,
            currentLat = 0.0,
            currentLng = 0.0,
            hasLocationFix = false,
            currentWifiSsid = "Corp_Secure_WiFi",
            currentWifiBssid = null
        )
        assertTrue(officeWifiRes.isSuppressed)
        assertEquals("Office", officeWifiRes.activeZoneTitle)
    }

    @Test
    fun `suppresses recording inside Home or Office offline GPS geofence without Wi-Fi`() {
        // ~45 meters away from saved Home pin
        val insideHome = SafeZoneEvaluator.evaluate(
            homeZone = home,
            officeZone = office,
            currentLat = 17.469300,
            currentLng = 78.336500,
            hasLocationFix = true,
            currentWifiSsid = null,
            currentWifiBssid = null
        )
        assertTrue(insideHome.isSuppressed)
        assertEquals("Home", insideHome.activeZoneTitle)

        // ~3 km away on open highway -> NOT suppressed
        val onRoad = SafeZoneEvaluator.evaluate(
            homeZone = home,
            officeZone = office,
            currentLat = 17.495000,
            currentLng = 78.360000,
            hasLocationFix = true,
            currentWifiSsid = null,
            currentWifiBssid = null
        )
        assertFalse(onRoad.isSuppressed)
    }
}
