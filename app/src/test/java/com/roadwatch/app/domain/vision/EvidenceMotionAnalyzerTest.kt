package com.roadwatch.app.domain.vision

import com.roadwatch.app.domain.model.ViolationType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class EvidenceMotionAnalyzerTest {

    @Test
    fun `tracks normalized exact plate identities independently`() {
        val analyzer = EvidenceMotionAnalyzer()
        analyzer.observe(observation("ab 123", 0L, 0.1f, 0.10f))
        analyzer.observe(observation("xy 987", 0L, 0.8f, 0.10f))
        analyzer.observe(observation("AB123", 1_000_000L, 0.2f, 0.11f))
        analyzer.observe(observation("XY987", 1_000_000L, 0.7f, 0.11f))
        analyzer.observe(observation("ab123", 2_000_000L, 0.3f, 0.12f))
        analyzer.observe(observation("xy 987", 2_000_000L, 0.6f, 0.12f))

        assertEquals(0.1f, analyzer.motionFor(" AB 123 ")!!.lateralFrameWidthsPerSecond, 0.0001f)
        assertEquals(-0.1f, analyzer.motionFor("xy987")!!.lateralFrameWidthsPerSecond, 0.0001f)
        assertEquals("AB123", analyzer.motionFor("ab 123")!!.plate)
        assertNull(analyzer.motionFor("AB-123"))
    }

    @Test
    fun `rates are normalized by elapsed time and require three observations`() {
        val analyzer = EvidenceMotionAnalyzer()
        analyzer.observe(observation("fast", 0L, 0.1f, 0.10f))
        analyzer.observe(observation("fast", 1_000_000L, 0.2f, 0.11f))
        assertNull(analyzer.motionFor("fast"))
        analyzer.observe(observation("fast", 2_000_000L, 0.3f, 0.12f))

        analyzer.observe(observation("slow", 0L, 0.1f, 0.10f))
        analyzer.observe(observation("slow", 2_000_000L, 0.2f, 0.11f))
        analyzer.observe(observation("slow", 4_000_000L, 0.3f, 0.12f))

        val fastMotion = analyzer.motionFor("fast")!!
        val slowMotion = analyzer.motionFor("slow")!!
        assertEquals(0.1f, fastMotion.lateralFrameWidthsPerSecond, 0.0001f)
        assertEquals(0.05f, slowMotion.lateralFrameWidthsPerSecond, 0.0001f)
        assertEquals(0.1f, fastMotion.expansionPerSecond, 0.001f)
        assertEquals(0.05f, slowMotion.expansionPerSecond, 0.001f)
    }

    @Test
    fun `gap resets continuous observation count`() {
        val analyzer = EvidenceMotionAnalyzer()
        analyzer.observe(observation("gap", 0L, 0.1f))
        analyzer.observe(observation("gap", 500_000L, 0.11f))
        analyzer.observe(observation("gap", 3_000_001L, 0.12f))
        analyzer.observe(observation("gap", 3_500_001L, 0.13f))
        assertNull(analyzer.motionFor("gap"))

        analyzer.observe(observation("gap", 4_000_001L, 0.14f))
        assertNotNull(analyzer.motionFor("gap"))
    }

    @Test
    fun `large center or plate width discontinuity starts a fresh track`() {
        val analyzer = EvidenceMotionAnalyzer()
        analyzer.observe(observation("center", 0L, 0.1f))
        analyzer.observe(observation("center", 500_000L, 0.11f))
        analyzer.observe(observation("center", 1_000_000L, 0.5f))
        analyzer.observe(observation("center", 1_500_000L, 0.51f))
        assertNull(analyzer.motionFor("center"))
        analyzer.observe(observation("center", 2_000_000L, 0.52f))
        assertNotNull(analyzer.motionFor("center"))

        analyzer.observe(observation("width", 0L, 0.4f, 0.10f))
        analyzer.observe(observation("width", 500_000L, 0.4f, 0.11f))
        analyzer.observe(observation("width", 1_000_000L, 0.4f, 0.23f))
        analyzer.observe(observation("width", 1_500_000L, 0.4f, 0.24f))
        assertNull(analyzer.motionFor("width"))
        analyzer.observe(observation("width", 2_000_000L, 0.4f, 0.25f))
        assertNotNull(analyzer.motionFor("width"))
    }

    @Test
    fun `invalid and nonmonotonic samples do not enter a track`() {
        val analyzer = EvidenceMotionAnalyzer()
        analyzer.observe(observation("valid", 1_000_000L, 0.1f))
        analyzer.observe(observation("valid", 1_000_000L, 0.8f)) // duplicate time
        analyzer.observe(observation("valid", 500_000L, 0.8f)) // out of order
        analyzer.observe(observation("valid", 2_000_000L, Float.NaN))
        analyzer.observe(observation("valid", 2_000_000L, 1.1f))
        analyzer.observe(observation("valid", 2_000_000L, 0.2f, Float.POSITIVE_INFINITY))
        analyzer.observe(observation(" ", 2_000_000L, 0.2f))
        analyzer.observe(observation("valid", -1L, 0.2f))
        assertNull(analyzer.motionFor("valid"))

        analyzer.observe(observation("valid", 2_000_000L, 0.2f))
        assertNull(analyzer.motionFor("valid"))
        analyzer.observe(observation("valid", 3_000_000L, 0.3f))
        assertNotNull(analyzer.motionFor("valid"))
        assertNotNull(analyzer.motionFor("V A L I D"))
        assertNull(analyzer.motionFor("other"))
    }

    @Test
    fun `track count remains bounded by evicting oldest identity`() {
        val analyzer = EvidenceMotionAnalyzer()
        analyzer.observe(observation("first", 0L, 0.1f))
        for (index in 1..16) {
            analyzer.observe(observation("plate$index", 0L, 0.1f))
        }

        analyzer.observe(observation("first", 1_000_000L, 0.2f))
        assertNull(analyzer.motionFor("first"))
        analyzer.observe(observation("first", 2_000_000L, 0.3f))
        assertNull(analyzer.motionFor("first"))
        analyzer.observe(observation("first", 3_000_000L, 0.4f))
        assertNotNull(analyzer.motionFor("first"))
    }

    @Test
    fun `suggestion remains unreviewed with zero confidence for known or unknown identity`() {
        val analyzer = EvidenceMotionAnalyzer()
        analyzer.observe(observation("known", 0L, 0.1f))
        analyzer.observe(observation("known", 1_000_000L, 0.2f))
        analyzer.observe(observation("known", 2_000_000L, 0.3f))

        for (plate in listOf("known", "not-known", null)) {
            val suggestion = analyzer.suggestion(plate)
            assertEquals(ViolationType.UNREVIEWED, suggestion.violationType)
            assertEquals(0, suggestion.confidencePercent)
        }
    }

    private fun observation(
        plate: String,
        timestampUs: Long,
        centerX: Float,
        width: Float = 0.10f
    ) = EvidenceMotionAnalyzer.Observation(plate, timestampUs, centerX, width)
}
