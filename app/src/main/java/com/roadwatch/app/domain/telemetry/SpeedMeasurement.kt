package com.roadwatch.app.domain.telemetry

/** Conservative freshness policy shared by live fixes and recorded-frame lookups. */
object SpeedMeasurement {
    const val MAX_AGE_MILLIS = 5_000L
    const val MAX_INTERPOLATION_GAP_MILLIS = 5_000L

    /** Null for missing, future, or otherwise unusable monotonic timestamps. */
    fun ageMillis(fixElapsedNanos: Long, nowElapsedNanos: Long): Long? {
        if (fixElapsedNanos <= 0L || nowElapsedNanos < fixElapsedNanos) return null
        return (nowElapsedNanos - fixElapsedNanos) / 1_000_000L
    }

    fun isUsable(hasSpeed: Boolean, speedKmh: Float, ageMillis: Long?): Boolean =
        hasSpeed && speedKmh.isFinite() && speedKmh >= 0f &&
            ageMillis != null && ageMillis in 0..MAX_AGE_MILLIS
}
