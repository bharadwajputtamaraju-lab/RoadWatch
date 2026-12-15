package com.roadwatch.app.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class InternalScanFailureStoreTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `failed oldest chunk does not block a newer chunk or become scanned`() {
        val oldest = temporaryFolder.newFile("oldest.mp4")
        val newer = temporaryFolder.newFile("newer.mp4")
        val now = 1_000_000L
        InternalScanFailureStore.recordFailure(oldest, now)
        assertFalse(InternalScanFailureStore.canAttempt(oldest, now))
        assertTrue(listOf(oldest, newer).first {
            InternalScanFailureStore.canAttempt(it, now)
        } == newer)
        assertFalse(File(oldest.parentFile, "oldest.scanned").exists())
        assertTrue(InternalScanFailureStore.canAttempt(oldest, now + InternalScanFailureStore.RETRY_DELAY_MS))
        val nextPeriod = now + 45 * 60 * 1_000L
        InternalScanFailureStore.recordFailure(oldest, nextPeriod)
        assertTrue(listOf(oldest, newer).first {
            InternalScanFailureStore.canAttempt(it, nextPeriod + 30_000L)
        } == newer)
    }

    @Test
    fun `failure cooldown survives recreation and clears after recovery`() {
        val chunk = temporaryFolder.newFile("clip.mp4")
        InternalScanFailureStore.recordFailure(chunk, 2_000_000L)
        val recreated = File(chunk.absolutePath)
        assertFalse(InternalScanFailureStore.canAttempt(recreated, 2_001_000L))
        assertTrue(InternalScanFailureStore.canAttempt(recreated, 1_999_000L))
        InternalScanFailureStore.clear(recreated)
        assertTrue(InternalScanFailureStore.canAttempt(recreated, 2_001_000L))
    }
}
