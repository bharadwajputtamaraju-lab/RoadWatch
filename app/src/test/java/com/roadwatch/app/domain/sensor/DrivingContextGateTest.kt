package com.roadwatch.app.domain.sensor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DrivingContextGateTest {

    @Test
    fun `unconditionally pauses inside Home or Office Safe Zone even if Bluetooth or manual was set`() {
        val gate = DrivingContextGate()
        gate.setCarBluetoothConnected(true)
        gate.setSafeZoneStatus(true, "Paused on Home Wi-Fi (ACT_307_5G)")

        val state = gate.evaluate(1_000L)
        assertFalse(state.isDrivingArmed)
        assertEquals(DrivingContextGate.DrivingReason.SAFE_ZONE_PAUSED, state.reason)
        assertFalse(gate.canAutoTriggerIncident(1_000L))
    }

    @Test
    fun `rejects single indoor GPS multipath speed bounce and inaccurate readings`() {
        val gate = DrivingContextGate()

        // Poor indoor accuracy (45m) reporting bogus 22 km/h -> ignored!
        assertFalse(gate.onSpeedSample(22f, 1_000L, accuracyMeters = 45f).isDrivingArmed)
        assertFalse(gate.onSpeedSample(24f, 3_000L, accuracyMeters = 40f).isDrivingArmed)
        assertFalse(gate.onSpeedSample(21f, 5_000L, accuracyMeters = 35f).isDrivingArmed)

        // Single accurate 1-second bounce -> NOT enough to arm!
        assertFalse(gate.onSpeedSample(18f, 6_000L, accuracyMeters = 10f).isDrivingArmed)
        assertFalse(gate.onSpeedSample(0f, 8_000L, accuracyMeters = 10f).isDrivingArmed)
    }

    @Test
    fun `arms on 3 consecutive accurate road speed samples and holds 15 minutes at traffic signals`() {
        val gate = DrivingContextGate()

        assertFalse(gate.onSpeedSample(18f, 10_000L, accuracyMeters = 8f).isDrivingArmed)
        assertFalse(gate.onSpeedSample(20f, 12_000L, accuracyMeters = 8f).isDrivingArmed)
        val driving = gate.onSpeedSample(22f, 14_000L, accuracyMeters = 8f)
        assertTrue(driving.isDrivingArmed)
        assertEquals(DrivingContextGate.DrivingReason.SPEED_OVER_THRESHOLD, driving.reason)

        // Sitting at a 10-minute red light / Silk Board jam -> STILL ARMED!
        val tenMinLater = 14_000L + 10 * 60_000L
        val atSignal = gate.onSpeedSample(0f, tenMinLater, accuracyMeters = 10f)
        assertTrue(atSignal.isDrivingArmed)
        assertEquals(DrivingContextGate.DrivingReason.SIGNAL_OR_JAM_HOLD, atSignal.reason)

        // Stationary for 16 minutes -> disarms cleanly
        val sixteenMinLater = 14_000L + 16 * 60_000L
        assertFalse(gate.onSpeedSample(0f, sixteenMinLater, accuracyMeters = 10f).isDrivingArmed)
    }

    @Test
    fun `disarms immediately when human walking steps are detected after parking`() {
        val gate = DrivingContextGate()
        gate.onSpeedSample(22f, 10_000L, accuracyMeters = 8f)
        gate.onSpeedSample(24f, 12_000L, accuracyMeters = 8f)
        gate.onSpeedSample(25f, 14_000L, accuracyMeters = 8f)
        gate.onSpeedSample(0f, 40_000L, accuracyMeters = 8f)
        assertTrue(gate.evaluate(40_000L).isDrivingArmed)

        for (i in 0 until 12) {
            gate.onWalkingStep(41_000L + i * 1_000L)
        }
        assertFalse(gate.evaluate(53_000L).isDrivingArmed)
    }

    @Test
    fun `arms on Car Bluetooth or Android Auto outside Safe Zones`() {
        val gate = DrivingContextGate()

        gate.setCarBluetoothConnected(true)
        assertTrue(gate.canAutoTriggerIncident(1_000L))
        assertEquals(DrivingContextGate.DrivingReason.CAR_BLUETOOTH, gate.evaluate(1_000L).reason)

        gate.setCarBluetoothConnected(false)
        assertFalse(gate.canAutoTriggerIncident(2_000L))

        gate.setAndroidAutoConnected(true)
        assertEquals(DrivingContextGate.DrivingReason.ANDROID_AUTO, gate.evaluate(3_000L).reason)
    }

    @Test
    fun `explicit user override allows manual capture inside Safe Zone and clears on next Safe Zone entry`() {
        val gate = DrivingContextGate()
        gate.setSafeZoneStatus(true, "Paused on Home Wi-Fi")
        assertFalse(gate.evaluate(1_000L).isDrivingArmed)

        // User explicitly taps FLAG INCIDENT / CAPTURE NOW / Start while at home for testing
        gate.setExplicitUserOverride(true)
        val overridden = gate.evaluate(2_000L)
        assertTrue(overridden.isDrivingArmed)
        assertEquals(DrivingContextGate.DrivingReason.MANUAL_OVERRIDE, overridden.reason)
        // Passive auto-triggers remain suppressed indoors
        assertFalse(gate.canAutoTriggerIncident(2_000L))

        // Steady-state 8-second Safe Zone housekeeping poll does NOT kill active manual test
        gate.setSafeZoneStatus(true, "Paused on Home Wi-Fi")
        assertTrue(gate.evaluate(10_000L).isDrivingArmed)

        // Leaving Safe Zone and later re-entering Safe Zone clears the override cleanly
        gate.setSafeZoneStatus(false, "")
        gate.setSafeZoneStatus(true, "Paused on Office Wi-Fi")
        assertFalse(gate.evaluate(20_000L).isDrivingArmed)
        assertEquals(DrivingContextGate.DrivingReason.SAFE_ZONE_PAUSED, gate.evaluate(20_000L).reason)
    }
}
