package com.roadwatch.app.media

import com.roadwatch.app.domain.telemetry.TelemetrySidecarStore

/**
 * Rebases source sidecar offsets to the first timestamp actually muxed into a clip.
 *
 * Sidecar offsets have millisecond precision, while container timestamps are in microseconds.
 * The clip's actual last video PTS bounds telemetry so samples beyond its final frame are omitted.
 */
internal object TelemetrySidecarRebaser {

    fun rebase(
        samples: List<TelemetrySidecarStore.TelemetrySample>,
        actualFirstSourcePtsUs: Long,
        actualLastVideoPtsUs: Long
    ): List<TelemetrySidecarStore.TelemetrySample> {
        if (actualFirstSourcePtsUs < 0L || actualLastVideoPtsUs < actualFirstSourcePtsUs) {
            return emptyList()
        }

        return samples.asSequence()
            .filter { it.offsetMs in 0..(Long.MAX_VALUE / MICROS_PER_MILLI) }
            .filter { it.offsetMs * MICROS_PER_MILLI in actualFirstSourcePtsUs..actualLastVideoPtsUs }
            .map { it.copy(offsetMs = (it.offsetMs * MICROS_PER_MILLI - actualFirstSourcePtsUs) / MICROS_PER_MILLI) }
            .toList()
    }

    private const val MICROS_PER_MILLI = 1_000L
}
