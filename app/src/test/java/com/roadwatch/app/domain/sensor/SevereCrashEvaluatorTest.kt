package com.roadwatch.app.domain.sensor

import com.roadwatch.app.domain.model.AppSettings
import com.roadwatch.app.domain.model.TelemetrySnapshot
import com.roadwatch.app.domain.model.ThemeMode
import com.roadwatch.app.domain.model.TriggerSource
import com.roadwatch.app.service.EmergencyVoiceAssistant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class SevereCrashEvaluatorTest {

    @Test
    fun severeImpactTriggersCountdownWhileMinorBumpDoesNot() {
        assertEquals(
            SevereCrashEvaluator.CrashSeverity.SEVERE_CRASH_COUNTDOWN,
            SevereCrashEvaluator.classifyImpact(TriggerSource.AUTO_IMPACT, peakGForce = 3.4f, currentSpeedKmh = 60f)
        )
        assertEquals(
            SevereCrashEvaluator.CrashSeverity.MINOR_IMPACT,
            SevereCrashEvaluator.classifyImpact(TriggerSource.AUTO_IMPACT, peakGForce = 2.2f, currentSpeedKmh = 40f)
        )
        assertEquals(
            SevereCrashEvaluator.CrashSeverity.NONE,
            SevereCrashEvaluator.classifyImpact(TriggerSource.AUTO_HARD_BRAKE, peakGForce = 0.8f, currentSpeedKmh = 30f)
        )
    }

    @Test
    fun protectedPriorityAccidentClipsAreNeverAutoDeleted() {
        val now = 1_750_000_000_000L
        val tenDaysAgo = now - TimeUnit.DAYS.toMillis(10)

        assertFalse(
            SevereCrashEvaluator.shouldAutoDeleteClip(
                timestampMillis = tenDaysAgo,
                nowMillis = now,
                retentionDays = 7,
                isProtected = true
            )
        )
        assertTrue(
            SevereCrashEvaluator.shouldAutoDeleteClip(
                timestampMillis = tenDaysAgo,
                nowMillis = now,
                retentionDays = 7,
                isProtected = false
            )
        )
    }

    @Test
    fun legacySunriseSunsetThemeFallsBackCleanlyToSystemAndDefaultRingIs4Gb() {
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromName("SUNRISE_SUNSET"))
        assertEquals(4, AppSettings.DEFAULT_RING_BUFFER_GB)
        assertTrue(TriggerSource.ACCIDENT_EMERGENCY.isAccidentPriority)
        assertTrue(TriggerSource.AUTO_SEVERE_CRASH.isAccidentPriority)
        assertFalse(TriggerSource.MANUAL.isAccidentPriority)
    }

    @Test
    fun emergencySpeechIncludesHighwayLocationAndHelpline() {
        val snap = TelemetrySnapshot(
            latitude = 17.5321,
            longitude = 78.2644,
            speedKmh = 88f,
            address = "NH-65 near Patancheru, Telangana",
            hasLocationFix = true
        )
        val speech = EmergencyVoiceAssistant.formatHighwayLocationSpeech(
            telemetry = snap,
            helpline = "108",
            isSevereCrashCountdown = false
        )
        assertTrue(speech.contains("NH-65 near Patancheru"))
        assertTrue(speech.contains("17.5321"))
        assertTrue(speech.contains("108"))

        val crashSpeech = EmergencyVoiceAssistant.formatHighwayLocationSpeech(
            telemetry = snap,
            helpline = "112",
            isSevereCrashCountdown = true
        )
        assertTrue(crashSpeech.contains("Severe impact detected"))
        assertTrue(crashSpeech.contains("15 seconds"))
        assertTrue(crashSpeech.contains("112"))
    }
}
