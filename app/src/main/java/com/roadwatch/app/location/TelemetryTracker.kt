package com.roadwatch.app.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.roadwatch.app.domain.model.TelemetrySnapshot
import com.roadwatch.app.BuildConfig
import com.roadwatch.app.domain.telemetry.SpeedMeasurement
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.cos
import kotlin.math.sin

/**
 * Battery-First Offline-Resilient Location Tracker:
 * - Power Mode SAFE_ZONE_OFF: Zero active GPS polling while in Home/Office/Trusted Wi-Fi (0 mW!)
 * - Power Mode STANDBY_BALANCED: Low-power balanced updates (12s interval) while parked/waiting
 * - Power Mode DRIVING_ACTIVE: Single Fused High-Accuracy stream (3.5s Eco / 1.5s standard) with
 *   on-demand raw hardware GNSS fallback ONLY when fused satellite fixes drop > 15s (offline roads).
 */
class TelemetryTracker(private val context: Context) {

    enum class GpsPowerMode {
        OFF,
        STANDBY_BALANCED,
        DRIVING_ACTIVE
    }

    private val fusedClient: FusedLocationProviderClient =
        LocationServices.getFusedLocationProviderClient(context)
    private val locationManager: LocationManager =
        context.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _telemetry = MutableStateFlow(TelemetrySnapshot())
    val telemetry: StateFlow<TelemetrySnapshot> = _telemetry.asStateFlow()

    private var clockJob: Job? = null
    private var lastValidLocation: Location? = null
    private var lastValidFixMillis: Long = 0L
    private var lastGeocodedLocation: Location? = null
    private var lastGeocodeTimeMs: Long = 0L
    private var activePowerMode: GpsPowerMode = GpsPowerMode.OFF
    private var isGnssFallbackActive: Boolean = false
    private var ecoModeEnabled: Boolean = true
    private var screenInteractive: Boolean = true

    private val fusedCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.lastLocation?.let(::handleLocationUpdate)
        }
    }

    private val gnssFallbackListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            handleLocationUpdate(location)
        }

        @Deprecated("Deprecated in API 29")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
    }

    fun setScreenInteractive(interactive: Boolean) {
        screenInteractive = interactive
    }

    fun startClock() {
        if (clockJob?.isActive == true) return
        clockJob = scope.launch {
            while (isActive) {
                val now = System.currentTimeMillis()
                updateClockAndDeadReckoning(now)
                // Only tick every 1s while HUD is visible; drop to 5s when screen is off to save wakeups!
                delay(if (screenInteractive) 1_000L else 5_000L)
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun startLocationUpdates(
        ecoLowPower: Boolean = true,
        powerMode: GpsPowerMode = GpsPowerMode.STANDBY_BALANCED
    ) {
        if (powerMode == GpsPowerMode.OFF) {
            stopActiveGpsOnly()
            return
        }

        startClock()
        if (activePowerMode == powerMode && ecoModeEnabled == ecoLowPower) return

        stopActiveGpsOnly()
        ecoModeEnabled = ecoLowPower
        activePowerMode = powerMode

        fusedClient.lastLocation.addOnSuccessListener { lastLoc ->
            if (lastLoc != null) handleLocationUpdate(lastLoc)
        }

        val request = when (powerMode) {
            GpsPowerMode.STANDBY_BALANCED -> {
                LocationRequest.Builder(Priority.PRIORITY_BALANCED_POWER_ACCURACY, 12_000L)
                    .setMinUpdateIntervalMillis(8_000L)
                    .setMinUpdateDistanceMeters(15f)
                    .setWaitForAccurateLocation(false)
                    .build()
            }
            GpsPowerMode.DRIVING_ACTIVE -> {
                val intervalMs = if (ecoLowPower) 3_500L else 1_500L
                val minIntervalMs = if (ecoLowPower) 2_500L else 1_000L
                LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, intervalMs)
                    .setMinUpdateIntervalMillis(minIntervalMs)
                    .setWaitForAccurateLocation(false)
                    .build()
            }
            GpsPowerMode.OFF -> return
        }

        runCatching {
            fusedClient.requestLocationUpdates(request, fusedCallback, Looper.getMainLooper())
        }
    }

    @SuppressLint("MissingPermission")
    private fun enableOfflineGnssFallbackIfNeeded() {
        if (isGnssFallbackActive || activePowerMode != GpsPowerMode.DRIVING_ACTIVE) return
        runCatching {
            if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                locationManager.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    4_000L,
                    10f,
                    gnssFallbackListener,
                    Looper.getMainLooper()
                )
                isGnssFallbackActive = true
            }
        }
    }

    private fun disableOfflineGnssFallback() {
        if (!isGnssFallbackActive) return
        runCatching { locationManager.removeUpdates(gnssFallbackListener) }
        isGnssFallbackActive = false
    }

    private fun stopActiveGpsOnly() {
        if (activePowerMode != GpsPowerMode.OFF) {
            runCatching { fusedClient.removeLocationUpdates(fusedCallback) }
            disableOfflineGnssFallback()
            activePowerMode = GpsPowerMode.OFF
        }
    }

    fun stopLocationUpdates() {
        stopActiveGpsOnly()
        clockJob?.cancel()
        clockJob = null
    }

    fun currentSnapshot(): TelemetrySnapshot {
        val snapshot = _telemetry.value.copy(timestampMillis = System.currentTimeMillis())
        return if (BuildConfig.INTERNAL_TESTING) refreshSpeedAge(snapshot) else snapshot
    }

    private fun refreshSpeedAge(snapshot: TelemetrySnapshot): TelemetrySnapshot {
        val location = lastValidLocation ?: return snapshot.copy(hasSpeed = false, speedAgeMillis = null)
        val age = SpeedMeasurement.ageMillis(location.elapsedRealtimeNanos, SystemClock.elapsedRealtimeNanos())
        val speed = location.speed * 3.6f
        return snapshot.copy(
            hasSpeed = SpeedMeasurement.isUsable(location.hasSpeed(), speed, age),
            speedAgeMillis = age
        )
    }

    fun updateRoadSideReference(reference: String) {
        if (reference.isBlank()) return
        _telemetry.update { it.copy(roadSideReference = reference) }
    }

    suspend fun resolveAddressNow(snapshot: TelemetrySnapshot): TelemetrySnapshot {
        if (!snapshot.hasLocationFix) return snapshot
        val resolved = resolveAddressOnline(snapshot.latitude, snapshot.longitude)
        return if (!resolved.isNullOrBlank()) {
            val tag = if (snapshot.isEstimatedOffline) "$resolved (Est. Offline)" else resolved
            _telemetry.update { it.copy(address = tag) }
            snapshot.copy(address = tag)
        } else {
            snapshot
        }
    }

    suspend fun resolveAddressOnline(lat: Double, lng: Double): String? =
        withContext(Dispatchers.IO) {
            if (lat == 0.0 && lng == 0.0) return@withContext null
            if (!Geocoder.isPresent()) return@withContext null
            val geocoder = Geocoder(context, Locale.getDefault())
            withTimeoutOrNull(2_500L) {
                runCatching {
                    val address = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        suspendCancellableCoroutine<Address?> { cont ->
                            geocoder.getFromLocation(
                                lat,
                                lng,
                                1,
                                object : Geocoder.GeocodeListener {
                                    override fun onGeocode(addresses: MutableList<Address>) {
                                        if (cont.isActive) cont.resume(addresses.firstOrNull())
                                    }

                                    override fun onError(errorMessage: String?) {
                                        if (cont.isActive) cont.resume(null)
                                    }
                                }
                            )
                        }
                    } else {
                        @Suppress("DEPRECATION")
                        geocoder.getFromLocation(lat, lng, 1)?.firstOrNull()
                    }
                    formatAddress(address)
                }.getOrNull()
            }
        }

    private fun updateClockAndDeadReckoning(nowMs: Long) {
        if (BuildConfig.INTERNAL_TESTING) {
            _telemetry.update { refreshSpeedAge(it) }
        }
        val lastLoc = lastValidLocation
        if (lastLoc == null || lastValidFixMillis == 0L) {
            if (screenInteractive) {
                _telemetry.update { it.copy(timestampMillis = nowMs) }
            }
            return
        }

        val staleSec = if (BuildConfig.INTERNAL_TESTING) {
            (SpeedMeasurement.ageMillis(lastLoc.elapsedRealtimeNanos, SystemClock.elapsedRealtimeNanos())
                ?: Long.MAX_VALUE) / 1000L
        } else {
            ((nowMs - lastValidFixMillis) / 1000L).coerceAtLeast(0L)
        }
        if (activePowerMode == GpsPowerMode.DRIVING_ACTIVE && staleSec >= 15L) {
            enableOfflineGnssFallbackIfNeeded()
        }

        if (activePowerMode == GpsPowerMode.DRIVING_ACTIVE &&
            staleSec in 8L..60L &&
            lastLoc.hasSpeed() &&
            lastLoc.speed > 1.5f
        ) {
            val dtSec = staleSec.toDouble().coerceAtMost(45.0)
            val distMeters = lastLoc.speed.toDouble() * dtSec * 0.85
            val bearingRad = Math.toRadians(lastLoc.bearing.toDouble())
            val dLat = (distMeters * cos(bearingRad)) / 111_320.0
            val cosLat = cos(Math.toRadians(lastLoc.latitude)).coerceAtLeast(0.1)
            val dLng = (distMeters * sin(bearingRad)) / (111_320.0 * cosLat)

            _telemetry.update {
                it.copy(
                    latitude = lastLoc.latitude + dLat,
                    longitude = lastLoc.longitude + dLng,
                    address = "Tunnel / No GPS • Est. ${staleSec}s from last fix",
                    timestampMillis = nowMs,
                    isEstimatedOffline = true
                )
            }
        } else if (activePowerMode == GpsPowerMode.DRIVING_ACTIVE && staleSec > 60L) {
            _telemetry.update {
                it.copy(
                    address = "No GPS Signal • Last fix ${staleSec / 60}m ago",
                    timestampMillis = nowMs,
                    isEstimatedOffline = true
                )
            }
        } else if (screenInteractive) {
            _telemetry.update { it.copy(timestampMillis = nowMs) }
        }
    }

    private fun handleLocationUpdate(location: Location) {
        val now = System.currentTimeMillis()
        val age = if (BuildConfig.INTERNAL_TESTING) {
            SpeedMeasurement.ageMillis(location.elapsedRealtimeNanos, SystemClock.elapsedRealtimeNanos())
        } else null
        if (BuildConfig.INTERNAL_TESTING &&
            (age == null || age > SpeedMeasurement.MAX_AGE_MILLIS ||
                (lastValidLocation != null &&
                    location.elapsedRealtimeNanos <= lastValidLocation!!.elapsedRealtimeNanos))
        ) return
        lastValidLocation = Location(location)
        lastValidFixMillis = now

        // If fused GPS returned a fresh fix, turn off redundant raw GNSS listener immediately!
        if (location.provider != LocationManager.GPS_PROVIDER && isGnssFallbackActive) {
            disableOfflineGnssFallback()
        }

        val accuracyM = if (location.hasAccuracy()) location.accuracy else 999f
        val speedKmh = if (BuildConfig.INTERNAL_TESTING) {
            if (SpeedMeasurement.isUsable(location.hasSpeed(), location.speed * 3.6f, age)) {
                location.speed * 3.6f
            } else 0f
        } else if (location.hasSpeed() && accuracyM <= 25f) {
            (location.speed * 3.6f).coerceAtLeast(0f)
        } else {
            0f
        }

        _telemetry.update { current ->
            val fallbackAddr = if (ecoModeEnabled &&
                (current.address.startsWith("Acquiring") || current.address.startsWith("Tunnel") || current.address.startsWith("No GPS"))
            ) {
                "Location Locked"
            } else {
                current.address
            }
            val updated = current.copy(
                latitude = location.latitude,
                longitude = location.longitude,
                accuracyMeters = accuracyM,
                speedKmh = speedKmh,
                bearingDegrees = if (location.hasBearing()) location.bearing else current.bearingDegrees,
                hasBearing = location.hasBearing() || current.hasBearing,
                address = fallbackAddr,
                timestampMillis = now,
                lastFixTimestampMillis = now,
                hasLocationFix = true,
                isEstimatedOffline = false
            )
            if (BuildConfig.INTERNAL_TESTING) updated.copy(
                lastFixTimestampMillis = location.time,
                hasSpeed = SpeedMeasurement.isUsable(location.hasSpeed(), location.speed * 3.6f, age),
                speedAgeMillis = age,
                speedAccuracyMetersPerSecond = if (location.hasSpeedAccuracy() &&
                    location.speedAccuracyMetersPerSecond.isFinite() &&
                    location.speedAccuracyMetersPerSecond >= 0f
                ) location.speedAccuracyMetersPerSecond else null,
                locationAccuracyMeters = if (location.hasAccuracy() && location.accuracy.isFinite() &&
                    location.accuracy >= 0f
                ) location.accuracy else null,
                fixProvider = location.provider
            ) else updated
        }

        if (ecoModeEnabled) return

        val prev = lastGeocodedLocation
        val movedMeters = prev?.distanceTo(location) ?: Float.MAX_VALUE
        if (prev == null || movedMeters >= 40f || (now - lastGeocodeTimeMs) >= 20_000L) {
            lastGeocodedLocation = Location(location)
            lastGeocodeTimeMs = now
            scope.launch {
                val resolved = resolveAddressOnline(location.latitude, location.longitude)
                if (!resolved.isNullOrBlank()) {
                    _telemetry.update { it.copy(address = resolved) }
                }
            }
        }
    }

    private fun formatAddress(address: Address?): String? {
        if (address == null) return null
        val parts = listOfNotNull(
            address.thoroughfare,
            address.subLocality,
            address.locality,
            address.adminArea
        ).map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

        return if (parts.isNotEmpty()) {
            parts.joinToString(", ")
        } else {
            address.getAddressLine(0)
        }
    }
}
