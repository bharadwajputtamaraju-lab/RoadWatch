package com.roadwatch.app.domain.sensor

import android.view.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OrientationHysteresisTrackerTest {

    @Test
    fun `switches cleanly from portrait to standard and reverse landscape`() {
        val tracker = OrientationHysteresisTracker(Surface.ROTATION_0)
        assertFalse(tracker.isLandscape())

        // Rotate counter-clockwise to standard windshield landscape (270 deg sensor -> ROTATION_90)
        val rotLeft = tracker.onOrientationDegrees(270)
        assertEquals(Surface.ROTATION_90, rotLeft)
        assertTrue(tracker.isLandscape())

        // Rotate clockwise to reverse landscape (90 deg sensor -> ROTATION_270)
        val rotRight = tracker.onOrientationDegrees(90)
        assertEquals(Surface.ROTATION_270, rotRight)
        assertTrue(tracker.isLandscape())
    }

    @Test
    fun `applies hysteresis so road bumps near 45 degrees do not flap orientation`() {
        val tracker = OrientationHysteresisTracker(Surface.ROTATION_90) // Center 270 deg

        // Tilting +/- 55 degrees from 270 (215..325) stays locked inside hysteresis deadzone
        assertNull(tracker.onOrientationDegrees(220))
        assertNull(tracker.onOrientationDegrees(320))
        assertEquals(Surface.ROTATION_90, tracker.currentRotation)

        // Flat / unknown orientation (-1) is ignored
        assertNull(tracker.onOrientationDegrees(-1))

        // Deliberate full rotation upright to portrait (5 deg) switches cleanly
        assertEquals(Surface.ROTATION_0, tracker.onOrientationDegrees(5))
    }
}
