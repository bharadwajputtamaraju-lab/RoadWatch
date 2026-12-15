package com.roadwatch.app.domain.vision

object EvidenceFrameSampler {
    /** Bounded offline review, never a real-time collision detector. */
    fun timestamps(durationUs: Long): List<Long> {
        require(durationUs > 0) { "Video duration must be positive." }
        val lastUs = durationUs - 1
        val intervalUs = maxOf(1_000_000L, lastUs / 31L)
        return (0L..lastUs step intervalUs).take(32)
    }
}
