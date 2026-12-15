package com.roadwatch.app.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class InternalEventRetentionTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `overlapping events remain held until each durable save releases its own reference`() {
        val chunk = temporaryFolder.newFile("clip.mp4")
        InternalEventRetention.hold(chunk, "event-a", 1_000L)
        InternalEventRetention.hold(chunk, "event-b", 2_000L)
        InternalEventRetention.release(chunk, "event-a", 3_000L)
        assertTrue(InternalEventRetention.isHeld(File(chunk.absolutePath), 3_000L))
        InternalEventRetention.release(chunk, "event-b", 4_000L)
        assertFalse(InternalEventRetention.isHeld(chunk, 4_000L))
        assertFalse(InternalEventRetention.markerFor(chunk).exists())
        assertTrue(chunk.exists())
    }

    @Test
    fun `merge fallback releases only preserved source while failed or orphan holds expire`() {
        val previous = temporaryFolder.newFile("previous.mp4")
        val latest = temporaryFolder.newFile("pinned_latest.mp4")
        InternalEventRetention.hold(previous, "event-a", 1_000L)
        InternalEventRetention.hold(latest, "event-a", 1_000L)
        InternalEventRetention.release(latest, "event-a", 2_000L)
        assertTrue(InternalEventRetention.isHeld(previous, 2_000L))
        assertFalse(InternalEventRetention.isHeld(latest, 2_000L))
        assertTrue(latest.name.startsWith("pinned_"))
        assertTrue(latest.exists())
        assertFalse(InternalEventRetention.isHeld(previous, 1_000L + InternalEventRetention.MAX_HOLD_MS))
    }
}
