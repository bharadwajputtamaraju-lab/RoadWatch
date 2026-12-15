package com.roadwatch.app.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class IncidentSegmentSelectionTest {
    @Test
    fun `newer post-rebind recording cannot replace explicit event segment`() {
        val before = File("before.mp4")
        val event = File("event.mp4")
        val newer = File("newer.mp4")
        assertEquals(listOf(before, event),
            RollingBufferManager.segmentsThroughEvent(listOf(before, event, newer), event))
        assertEquals(listOf(event),
            RollingBufferManager.segmentsThroughEvent(listOf(event, newer), event))
    }

    @Test
    fun `capture without explicit event retains ordinary latest selection`() {
        val clips = listOf(File("before.mp4"), File("latest.mp4"))
        assertEquals(clips, RollingBufferManager.segmentsThroughEvent(clips, null))
        assertTrue(RollingBufferManager.segmentsThroughEvent(clips, File("missing-event.mp4")).isEmpty())
    }
}
