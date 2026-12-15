package com.roadwatch.app.service

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.net.Uri
import android.speech.tts.TextToSpeech
import androidx.core.content.ContextCompat
import com.roadwatch.app.domain.model.AppSettings
import com.roadwatch.app.domain.model.TelemetrySnapshot
import java.util.Locale

/**
 * Hands-free Highway Emergency Voice & Dial Assistant:
 * - Speaks crisp highway location + GPS coordinates aloud over Car Bluetooth / speaker
 * - Places emergency calls (108 Ambulance / 112 ERSS / 1033 NHAI) with safe ACTION_DIAL fallback
 * - Hands off exact crash coordinates to Google Maps (geo: URI)
 */
object EmergencyVoiceAssistant {

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var ttsReady: Boolean = false

    @Volatile
    private var pendingUtterance: String? = null

    fun formatHighwayLocationSpeech(
        telemetry: TelemetrySnapshot,
        helpline: String = AppSettings.DEFAULT_EMERGENCY_HELPLINE,
        isSevereCrashCountdown: Boolean = false
    ): String {
        val cleanAddress = telemetry.address
            .takeIf {
                it.isNotBlank() &&
                    !it.startsWith("Acquiring", ignoreCase = true) &&
                    !it.startsWith("Location Locked", ignoreCase = true)
            }

        val coordsPart = if (telemetry.hasLocationFix || telemetry.latitude != 0.0 || telemetry.longitude != 0.0) {
            String.format(
                Locale.US,
                "latitude %.4f, longitude %.4f",
                telemetry.latitude,
                telemetry.longitude
            )
        } else {
            "GPS lock pending"
        }

        val locationClause = if (cleanAddress != null) {
            "Location: $cleanAddress, $coordsPart."
        } else {
            "Location: $coordsPart."
        }

        return if (isSevereCrashCountdown) {
            "Severe impact detected. $locationClause Calling $helpline emergency in 15 seconds. Tap Cancel if you are safe."
        } else {
            "Priority accident clip protected and processing first. $locationClause Tap Call $helpline on Android Auto to alert ambulance."
        }
    }

    fun speak(context: Context, message: String) {
        val appCtx = context.applicationContext
        if (tts == null) {
            pendingUtterance = message
            tts = TextToSpeech(appCtx) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    tts?.let { engine ->
                        engine.language = Locale("en", "IN")
                        engine.setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                    }
                    ttsReady = true
                    pendingUtterance?.let { queued ->
                        pendingUtterance = null
                        tts?.speak(queued, TextToSpeech.QUEUE_FLUSH, null, "roadwatch_sos")
                    }
                }
            }
        } else if (ttsReady) {
            tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, "roadwatch_sos")
        } else {
            pendingUtterance = message
        }
    }

    fun stopSpeaking() {
        runCatching { tts?.stop() }
    }

    fun shutdown() {
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
        ttsReady = false
        pendingUtterance = null
    }

    /**
     * Initiates an emergency phone call. Uses ACTION_CALL only when explicitly enabled AND
     * CALL_PHONE permission is granted; otherwise opens ACTION_DIAL cleanly without crashing.
     */
    fun placeEmergencyCall(
        context: Context,
        phoneNumber: String,
        allowDirectCall: Boolean = false
    ): Boolean {
        val cleaned = phoneNumber.filter { it.isDigit() || it == '+' }.ifBlank {
            AppSettings.DEFAULT_EMERGENCY_HELPLINE
        }
        val uri = Uri.parse("tel:$cleaned")
        val hasCallPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED

        val action = if (allowDirectCall && hasCallPerm) {
            Intent.ACTION_CALL
        } else {
            Intent.ACTION_DIAL
        }

        val intent = Intent(action, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    /**
     * Hands off exact crash coordinates to Google Maps so the user can view or report the crash pin.
     */
    fun openCrashPinInMaps(
        context: Context,
        latitude: Double,
        longitude: Double,
        label: String = "RoadWatch Accident Pin"
    ): Boolean {
        if (latitude == 0.0 && longitude == 0.0) return false
        val encodedLabel = Uri.encode(label)
        val geoUri = Uri.parse("geo:$latitude,$longitude?q=$latitude,$longitude($encodedLabel)")
        val mapsIntent = Intent(Intent.ACTION_VIEW, geoUri).apply {
            setPackage("com.google.android.apps.maps")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            if (mapsIntent.resolveActivity(context.packageManager) != null) {
                context.startActivity(mapsIntent)
            } else {
                val fallback = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://maps.google.com/?q=$latitude,$longitude")
                ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                context.startActivity(fallback)
            }
            true
        }.getOrDefault(false)
    }
}
