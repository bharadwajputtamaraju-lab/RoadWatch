package com.roadwatch.app.domain.anpr

import com.roadwatch.app.domain.model.ParsedPlate
import com.roadwatch.app.domain.model.PlateFormatType
import java.util.Locale

/**
 * Pure Kotlin Indian Vehicle License Plate parser with positional OCR character-confusion
 * normalization. Supports both Standard State/UT plates and Bharat (BH) series plates.
 */
object IndianPlateRegexParser {

    val STANDARD_PLATE_REGEX = Regex("^[A-Z]{2}[ -]?[0-9]{1,2}[ -]?[A-Z]{1,3}[ -]?[0-9]{4}$")
    val BH_PLATE_REGEX = Regex("^[0-9]{2}[ -]?BH[ -]?[0-9]{4}[ -]?[A-Z]{1,2}$")

    private val VALID_STATE_CODES = setOf(
        "AN", "AP", "AR", "AS", "BR", "CG", "CH", "DD", "DL", "DN",
        "GA", "GJ", "HP", "HR", "JH", "JK", "KA", "KL", "LA", "LD",
        "MH", "ML", "MN", "MP", "MZ", "NL", "OD", "OR", "PB", "PY",
        "RJ", "SK", "TG", "TN", "TR", "TS", "UK", "UP", "WB"
    )

    private val TO_DIGIT_MAP = mapOf(
        'O' to '0',
        'Q' to '0',
        'D' to '0',
        'I' to '1',
        'L' to '1',
        'T' to '1',
        'Z' to '2',
        'A' to '4',
        'S' to '5',
        'G' to '6',
        'B' to '8'
    )

    private val TO_LETTER_MAP = mapOf(
        '0' to 'O',
        '1' to 'I',
        '2' to 'Z',
        '4' to 'A',
        '5' to 'S',
        '6' to 'G',
        '8' to 'B'
    )

    private val ALT_STATE_LETTER_CANDIDATES = mapOf(
        '0' to listOf('D', 'O'),
        '1' to listOf('I', 'L'),
        '2' to listOf('Z'),
        '4' to listOf('A', 'H'),
        '5' to listOf('S'),
        '6' to listOf('G'),
        '8' to listOf('B')
    )

    private const val MAX_ALLOWED_CORRECTIONS = 3

    /**
     * Checks whether an already formatted or raw plate string directly matches
     * either the standard Indian state plate regex or the BH-series regex.
     */
    fun isValidPlateFormat(candidate: String): Boolean {
        val cleaned = candidate.trim().uppercase(Locale.US)
        return STANDARD_PLATE_REGEX.matches(cleaned) || BH_PLATE_REGEX.matches(cleaned)
    }

    /**
     * Parses a raw OCR text snippet (which may contain extra spaces, newlines, punctuation,
     * an "IND" prefix, or surrounding noise) and returns the highest-scoring valid Indian plate,
     * or null if no plausible match exists.
     */
    fun parse(rawText: String): ParsedPlate? {
        if (rawText.isBlank()) return null

        val upper = rawText.uppercase(Locale.US)
        val candidates = mutableListOf<ParsedPlate>()

        // 1. Try cleaned full string (with and without leading "IND" HSRP badge).
        val fullCompact = stripNonAlphanumeric(upper)
        evaluateCompact(fullCompact)?.let(candidates::add)
        stripIndPrefix(fullCompact)?.let { evaluateCompact(it)?.let(candidates::add) }

        // 2. Try token windows (useful when OCR grabs nearby bumper stickers or phone numbers).
        val tokens = upper
            .replace(Regex("[^A-Z0-9\\s-]"), " ")
            .split(Regex("[\\s-]+"))
            .filter { it.isNotEmpty() }

        for (start in tokens.indices) {
            val builder = StringBuilder()
            for (end in start until minOf(tokens.size, start + 5)) {
                builder.append(tokens[end])
                val combined = builder.toString()
                if (combined.length in 8..13) {
                    evaluateCompact(combined)?.let(candidates::add)
                    stripIndPrefix(combined)?.let { evaluateCompact(it)?.let(candidates::add) }
                }
            }
        }

        // 3. Sliding substring fallback inside long glued OCR runs (e.g. "INDKA01AB1234" or noise+plate).
        if (candidates.isEmpty() && fullCompact.length in 11..20) {
            for (len in 10 downTo 8) {
                for (i in 0..(fullCompact.length - len)) {
                    evaluateCompact(fullCompact.substring(i, i + len))?.let(candidates::add)
                }
            }
        }

        return candidates.maxByOrNull { it.score }
    }

    /**
     * Evaluates a list of raw OCR strings (e.g., lines, adjacent line pairs, and blocks)
     * and returns the strongest plate candidate.
     */
    fun parseBest(rawTexts: Iterable<String>): ParsedPlate? {
        return rawTexts.mapNotNull { parse(it) }.maxByOrNull { it.score }
    }

    private fun evaluateCompact(compact: String): ParsedPlate? {
        if (compact.length !in 8..11) return null
        val bhMatch = tryParseBharatSeries(compact)
        val stateMatch = tryParseStandardPlate(compact)

        return listOfNotNull(bhMatch, stateMatch).maxByOrNull { it.score }
    }

    private fun tryParseBharatSeries(compact: String): ParsedPlate? {
        // Format: YY BH NNNN X or YY BH NNNN XX -> length 9 or 10
        if (compact.length !in 9..10) return null

        var corrections = 0
        val year = normalizeDigits(compact.substring(0, 2)) ?: return null
        corrections += year.second

        val bhPart = normalizeLiteralBh(compact.substring(2, 4)) ?: return null
        corrections += bhPart.second

        val number = normalizeDigits(compact.substring(4, 8)) ?: return null
        corrections += number.second

        val suffix = normalizeLetters(compact.substring(8)) ?: return null
        corrections += suffix.second

        if (corrections > MAX_ALLOWED_CORRECTIONS) return null

        val formatted = "${year.first} ${bhPart.first} ${number.first} ${suffix.first}"
        val compactOut = "${year.first}${bhPart.first}${number.first}${suffix.first}"
        if (!BH_PLATE_REGEX.matches(formatted)) return null

        // Plausible BH registration years are 21..39 (introduced in 2021).
        val yearInt = year.first.toIntOrNull() ?: return null
        val yearBonus = if (yearInt in 21..39) 18.0 else 4.0

        val score = 100.0 + yearBonus - (corrections * 14.0)
        return ParsedPlate(
            formattedPlate = formatted,
            compactPlate = compactOut,
            formatType = PlateFormatType.BHARAT_SERIES,
            correctionCount = corrections,
            isKnownStateCode = true,
            score = score
        )
    }

    private fun tryParseStandardPlate(compact: String): ParsedPlate? {
        // Format: SS (2 letters) + DD (1-2 digits) + XX (1-3 letters) + NNNN (4 digits) -> length 8..11
        if (compact.length !in 8..11) return null

        val stateResult = normalizeStateCode(compact.substring(0, 2)) ?: return null
        val numberResult = normalizeDigits(compact.substring(compact.length - 4)) ?: return null
        val middle = compact.substring(2, compact.length - 4)

        var best: ParsedPlate? = null

        // Try 2-digit RTO code first (most common), then 1-digit RTO code (e.g. DL 8 CAA 1111).
        for (distLen in listOf(2, 1)) {
            val seriesLen = middle.length - distLen
            if (seriesLen !in 1..3) continue

            val distResult = normalizeDigits(middle.substring(0, distLen)) ?: continue
            val seriesResult = normalizeLetters(middle.substring(distLen)) ?: continue

            val totalCorrections = stateResult.corrections +
                distResult.second +
                seriesResult.second +
                numberResult.second

            if (totalCorrections > MAX_ALLOWED_CORRECTIONS) continue

            val formatted = "${stateResult.code} ${distResult.first} ${seriesResult.first} ${numberResult.first}"
            val compactOut = "${stateResult.code}${distResult.first}${seriesResult.first}${numberResult.first}"

            if (!STANDARD_PLATE_REGEX.matches(formatted)) continue

            // Reject non-known state codes when corrections were also required to avoid noise false positives.
            if (!stateResult.isKnownState && totalCorrections > 0) continue

            val stateBonus = if (stateResult.isKnownState) 25.0 else -15.0
            val distLengthBonus = if (distLen == 2) 6.0 else 0.0
            val seriesLengthBonus = if (seriesLen == 2) 4.0 else if (seriesLen == 1) 2.0 else 0.0
            val zeroCorrectionBonus = if (totalCorrections == 0) 10.0 else 0.0

            val score = 100.0 +
                stateBonus +
                distLengthBonus +
                seriesLengthBonus +
                zeroCorrectionBonus -
                (totalCorrections * 14.0)

            val candidate = ParsedPlate(
                formattedPlate = formatted,
                compactPlate = compactOut,
                formatType = PlateFormatType.STANDARD_STATE,
                correctionCount = totalCorrections,
                isKnownStateCode = stateResult.isKnownState,
                score = score
            )

            if (best == null || candidate.score > best.score) {
                best = candidate
            }
        }

        return best
    }

    private data class StateNormalization(
        val code: String,
        val corrections: Int,
        val isKnownState: Boolean
    )

    private fun normalizeStateCode(raw: String): StateNormalization? {
        if (raw.length != 2) return null

        fun charOptions(c: Char): List<Pair<Char, Int>> = when {
            c in 'A'..'Z' -> listOf(c to 0)
            ALT_STATE_LETTER_CANDIDATES.containsKey(c) ->
                ALT_STATE_LETTER_CANDIDATES.getValue(c).map { it to 1 }
            else -> emptyList()
        }

        val firstOpts = charOptions(raw[0])
        val secondOpts = charOptions(raw[1])
        if (firstOpts.isEmpty() || secondOpts.isEmpty()) return null

        val all = mutableListOf<StateNormalization>()
        for ((c1, cost1) in firstOpts) {
            for ((c2, cost2) in secondOpts) {
                val code = "$c1$c2"
                all.add(
                    StateNormalization(
                        code = code,
                        corrections = cost1 + cost2,
                        isKnownState = code in VALID_STATE_CODES
                    )
                )
            }
        }

        return all.sortedWith(
            compareByDescending<StateNormalization> { it.isKnownState }
                .thenBy { it.corrections }
        ).firstOrNull()
    }

    private fun normalizeLiteralBh(raw: String): Pair<String, Int>? {
        if (raw.length != 2) return null
        var corrections = 0
        val c0 = when (raw[0]) {
            'B' -> 'B'
            '8' -> {
                corrections++
                'B'
            }
            else -> return null
        }
        val c1 = when (raw[1]) {
            'H' -> 'H'
            '4' -> {
                corrections++
                'H'
            }
            else -> return null
        }
        return "$c0$c1" to corrections
    }

    private fun normalizeDigits(segment: String): Pair<String, Int>? {
        val sb = StringBuilder(segment.length)
        var corrections = 0
        for (c in segment) {
            when {
                c in '0'..'9' -> sb.append(c)
                TO_DIGIT_MAP.containsKey(c) -> {
                    sb.append(TO_DIGIT_MAP.getValue(c))
                    corrections++
                }
                else -> return null
            }
        }
        return sb.toString() to corrections
    }

    private fun normalizeLetters(segment: String): Pair<String, Int>? {
        val sb = StringBuilder(segment.length)
        var corrections = 0
        for (c in segment) {
            when {
                c in 'A'..'Z' -> sb.append(c)
                TO_LETTER_MAP.containsKey(c) -> {
                    sb.append(TO_LETTER_MAP.getValue(c))
                    corrections++
                }
                else -> return null
            }
        }
        return sb.toString() to corrections
    }

    private fun stripNonAlphanumeric(input: String): String =
        input.filter { it in 'A'..'Z' || it in '0'..'9' }

    private fun stripIndPrefix(compact: String): String? =
        if (compact.startsWith("IND") && compact.length >= 11) {
            compact.removePrefix("IND")
        } else {
            null
        }
}
