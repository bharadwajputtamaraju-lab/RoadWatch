package com.roadwatch.app.domain.model

enum class IncidentStatus(val label: String) {
    PENDING_ANALYSIS("Pending Review"),
    DRAFT("Draft"),
    DISPATCHED("Dispatched");

    companion object {
        fun fromName(value: String): IncidentStatus =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: DRAFT
    }
}
