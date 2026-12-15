package com.roadwatch.app.media

import com.roadwatch.app.data.repository.IncidentRepository
import com.roadwatch.app.domain.model.TriggerSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class BackwardCompatibilityRecoveryTest {

    @Test
    fun `parses timestamps and trigger sources for orphaned incident files and skips temp mux files`() {
        val incidentMeta = IncidentRepository.parseRecoveredClipMetadata(
            fileName = "incident_1765692000123.mp4",
            fallbackLastModified = 1_700_000_000_000L
        )
        assertNotNull(incidentMeta)
        assertEquals(1_765_692_000_123L, incidentMeta!!.timestampMillis)
        assertEquals(TriggerSource.MANUAL, incidentMeta.triggerSource)

        val ringMeta = IncidentRepository.parseRecoveredClipMetadata(
            fileName = "ring_clip_1765692000456_0.mp4",
            fallbackLastModified = 1_700_000_000_000L
        )
        assertNotNull(ringMeta)
        assertEquals(1_765_692_000_456L, ringMeta!!.timestampMillis)
        assertEquals(TriggerSource.AUTO_ROAD_VIOLATION, ringMeta.triggerSource)

        val importedMeta = IncidentRepository.parseRecoveredClipMetadata(
            fileName = "imported_1765692000789.mp4",
            fallbackLastModified = 1_700_000_000_000L
        )
        assertNotNull(importedMeta)
        assertEquals(1_765_692_000_789L, importedMeta!!.timestampMillis)
        assertEquals(TriggerSource.IMPORTED, importedMeta.triggerSource)

        val customMp4 = IncidentRepository.parseRecoveredClipMetadata(
            fileName = "dashcam_road_test.mp4",
            fallbackLastModified = 1_765_700_000_000L
        )
        assertNotNull(customMp4)
        assertEquals(1_765_700_000_000L, customMp4!!.timestampMillis)

        // Temporary merge files and non-MP4 files must be ignored
        assertNull(IncidentRepository.parseRecoveredClipMetadata("merged_tmp_1765692000999.mp4", 1_765_692_000_999L))
        assertNull(IncidentRepository.parseRecoveredClipMetadata("evidence_1765692000999.jpg", 1_765_692_000_999L))
    }

    @Test
    fun `migrates legacy cache rolling_buffer mp4, jsonl sidecar, and scanned markers without data loss`() {
        val tempRoot = Files.createTempDirectory("roadwatch_compat_test").toFile()
        try {
            val legacyCacheDir = File(tempRoot, "cache/rolling_buffer").apply { mkdirs() }
            val persistentFilesDir = File(tempRoot, "files/rolling_buffer").apply { mkdirs() }

            val legacyMp4 = File(legacyCacheDir, "chunk_1765692000111.mp4").apply {
                writeBytes(ByteArray(4096) { 0x42 })
            }
            val legacySidecar = File(legacyCacheDir, "chunk_1765692000111.jsonl").apply {
                writeText("""{"o":1000,"t":1765692001000,"lat":17.44,"lng":78.34,"spd":42.0,"hdg":90.0,"hb":true,"g":0.10,"side":"Left"}""")
            }
            val legacyScanned = File(legacyCacheDir, "chunk_1765692000111.scanned").apply {
                writeText("1765692050000")
            }
            val unrelatedTmp = File(legacyCacheDir, "ignore.tmp").apply {
                writeText("skip me")
            }

            val migratedCount = RollingBufferManager.migrateDirectoryContents(legacyCacheDir, persistentFilesDir)
            assertEquals(3, migratedCount)

            val dstMp4 = File(persistentFilesDir, "chunk_1765692000111.mp4")
            val dstSidecar = File(persistentFilesDir, "chunk_1765692000111.jsonl")
            val dstScanned = File(persistentFilesDir, "chunk_1765692000111.scanned")

            assertTrue(dstMp4.exists())
            assertEquals(4096L, dstMp4.length())
            assertTrue(dstSidecar.exists())
            assertTrue(dstSidecar.readText().contains("17.44"))
            assertTrue(dstScanned.exists())
            assertFalse(legacyMp4.exists())
            assertFalse(legacySidecar.exists())
            assertFalse(legacyScanned.exists())
            assertTrue(unrelatedTmp.exists())

            // Running migration again is idempotent (0 moved, data intact)
            assertEquals(0, RollingBufferManager.migrateDirectoryContents(legacyCacheDir, persistentFilesDir))
            assertEquals(4096L, dstMp4.length())
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
