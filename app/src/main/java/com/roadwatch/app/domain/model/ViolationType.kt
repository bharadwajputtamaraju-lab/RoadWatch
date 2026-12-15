package com.roadwatch.app.domain.model

/**
 * Camera-verifiable Indian traffic violations mapped to Motor Vehicles (Amendment) Act
 * & CMVR sections (2026 Parivahan enforcement reference).
 */
enum class ViolationType(
    val displayName: String,
    val mvActSection: String,
    val fineRangeInr: String
) {
    LANE_CUTTING(
        displayName = "Lane Cutting / Rash Driving",
        mvActSection = "MV Act Sec. 184",
        fineRangeInr = "₹1,000–₹5,000"
    ),
    WRONG_SIDE(
        displayName = "Wrong-Side Driving",
        mvActSection = "MV Act Sec. 184(E) / 177",
        fineRangeInr = "₹1,000–₹5,000"
    ),
    SIGNAL_JUMP(
        displayName = "Red Light / Signal Jump",
        mvActSection = "MV Act Sec. 119 / 177 / 184",
        fineRangeInr = "₹500–₹5,000"
    ),
    NO_HELMET(
        displayName = "No Helmet (Rider / Pillion)",
        mvActSection = "MV Act Sec. 129 / 194D",
        fineRangeInr = "₹1,000 + 3-mo DL susp."
    ),
    TRIPLE_RIDING(
        displayName = "Triple Riding (Two-Wheeler)",
        mvActSection = "MV Act Sec. 128 / 194C",
        fineRangeInr = "₹1,000–₹2,000"
    ),
    FOOTPATH_RIDING(
        displayName = "Footpath Riding",
        mvActSection = "MV Act Sec. 184 / State Rules",
        fineRangeInr = "Up to ₹10,000"
    ),
    FANCY_OR_NO_PLATE(
        displayName = "Non-HSRP / Fancy / Missing Plate",
        mvActSection = "CMVR Rules 50 & 51",
        fineRangeInr = "₹1,000–₹5,000"
    ),
    MOBILE_PHONE(
        displayName = "Using Mobile Phone While Driving",
        mvActSection = "MV Act Sec. 184",
        fineRangeInr = "₹1,000–₹5,000"
    ),
    ILLEGAL_PARKING(
        displayName = "Illegal Parking / Blocking Emergency",
        mvActSection = "MV Act Sec. 122 / 194E",
        fineRangeInr = "₹500–₹10,000"
    ),
    UNREVIEWED(
        displayName = "Unreviewed event",
        mvActSection = "",
        fineRangeInr = ""
    );

    val reportLabel: String
        get() = if (mvActSection.isBlank()) displayName else "$displayName ($mvActSection)"

    companion object {
        fun fromDisplayName(value: String): ViolationType =
            entries.firstOrNull {
                it.displayName.equals(value, ignoreCase = true) ||
                    it.name.equals(value, ignoreCase = true) ||
                    (value.contains("Wrong Side", ignoreCase = true) && it == WRONG_SIDE) ||
                    (value.contains("No Helmet", ignoreCase = true) && it == NO_HELMET) ||
                    (value.contains("Signal Jump", ignoreCase = true) && it == SIGNAL_JUMP) ||
                    (value.contains("Illegal Parking", ignoreCase = true) && it == ILLEGAL_PARKING)
            } ?: LANE_CUTTING
    }
}
