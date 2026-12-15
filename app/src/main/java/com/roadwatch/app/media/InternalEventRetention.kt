package com.roadwatch.app.media

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

object InternalEventRetention {
    const val MAX_HOLD_MS = 24 * 60 * 60 * 1_000L

    fun markerFor(chunk: File): File =
        File(chunk.parentFile, "${chunk.nameWithoutExtension}.event-held")

    @Synchronized
    fun hold(chunk: File, eventId: String, nowMillis: Long) {
        require(eventId.matches(Regex("[A-Za-z0-9-]+"))) { "Invalid event retention identifier." }
        val holds = activeHolds(chunk, nowMillis)
        holds[eventId] = nowMillis + MAX_HOLD_MS
        write(chunk, holds)
    }

    @Synchronized
    fun isHeld(chunk: File, nowMillis: Long): Boolean = activeHolds(chunk, nowMillis).isNotEmpty()

    @Synchronized
    fun release(chunk: File, eventId: String, nowMillis: Long) {
        val holds = activeHolds(chunk, nowMillis)
        holds.remove(eventId)
        write(chunk, holds)
    }

    private fun activeHolds(chunk: File, nowMillis: Long): MutableMap<String, Long> {
        val marker = markerFor(chunk)
        if (!marker.exists()) return mutableMapOf()
        val result = mutableMapOf<String, Long>()
        marker.forEachLine { line ->
            val parts = line.split(' ')
            val expiry = parts.getOrNull(1)?.toLongOrNull()
                ?: throw IOException("Invalid event retention state.")
            if (parts.size != 2) throw IOException("Invalid event retention state.")
            if (expiry > nowMillis && expiry - nowMillis <= MAX_HOLD_MS) result[parts[0]] = expiry
        }
        return result
    }

    private fun write(chunk: File, holds: Map<String, Long>) {
        val marker = markerFor(chunk)
        if (holds.isEmpty()) {
            if (marker.exists() && !marker.delete()) throw IOException("Could not release event retention state.")
            return
        }
        val temporary = File(marker.parentFile, "${marker.name}.tmp")
        temporary.writeText(holds.entries.joinToString("\n", postfix = "\n") { "${it.key} ${it.value}" })
        Files.move(temporary.toPath(), marker.toPath(),
            StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}
