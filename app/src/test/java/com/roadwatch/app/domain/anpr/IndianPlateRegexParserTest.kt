package com.roadwatch.app.domain.anpr

import com.roadwatch.app.domain.model.PlateFormatType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IndianPlateRegexParserTest {

    @Test
    fun `parses standard Indian state plates with various spacing and hyphen styles`() {
        val compact = IndianPlateRegexParser.parse("KA01AB1234")
        assertNotNull(compact)
        assertEquals("KA 01 AB 1234", compact?.formattedPlate)
        assertEquals(PlateFormatType.STANDARD_STATE, compact?.formatType)
        assertEquals(0, compact?.correctionCount)
        assertTrue(compact?.isKnownStateCode == true)

        val hyphenated = IndianPlateRegexParser.parse("TS-09-EF-9999")
        assertNotNull(hyphenated)
        assertEquals("TS 09 EF 9999", hyphenated?.formattedPlate)

        val singleDigitDistrict = IndianPlateRegexParser.parse("DL 8 CAA 1111")
        assertNotNull(singleDigitDistrict)
        assertEquals("DL 8 CAA 1111", singleDigitDistrict?.formattedPlate)

        val singleLetterSeries = IndianPlateRegexParser.parse("MH 12 A 4567")
        assertNotNull(singleLetterSeries)
        assertEquals("MH 12 A 4567", singleLetterSeries?.formattedPlate)
    }

    @Test
    fun `parses Bharat BH series plates accurately`() {
        val bhTwoLetter = IndianPlateRegexParser.parse("22 BH 1234 AA")
        assertNotNull(bhTwoLetter)
        assertEquals("22 BH 1234 AA", bhTwoLetter?.formattedPlate)
        assertEquals(PlateFormatType.BHARAT_SERIES, bhTwoLetter?.formatType)
        assertEquals(0, bhTwoLetter?.correctionCount)

        val bhCompact = IndianPlateRegexParser.parse("24BH5678Z")
        assertNotNull(bhCompact)
        assertEquals("24 BH 5678 Z", bhCompact?.formattedPlate)
        assertEquals(PlateFormatType.BHARAT_SERIES, bhCompact?.formatType)
    }

    @Test
    fun `normalizes OCR confusion O to 0 and I to 1 in numeric positions`() {
        // 'O' in district code and 'I' in 4-digit registration number
        val parsed = IndianPlateRegexParser.parse("KA O1 AB I234")
        assertNotNull(parsed)
        assertEquals("KA 01 AB 1234", parsed?.formattedPlate)
        assertEquals(2, parsed?.correctionCount)

        // BH series with O/0 and I/1 confusion
        val bhParsed = IndianPlateRegexParser.parse("22 BH O12I AA")
        assertNotNull(bhParsed)
        assertEquals("22 BH 0121 AA", bhParsed?.formattedPlate)
        assertEquals(PlateFormatType.BHARAT_SERIES, bhParsed?.formatType)
        assertEquals(2, bhParsed?.correctionCount)
    }

    @Test
    fun `normalizes OCR confusion S to 5 and 5 to S based on positional rules`() {
        // '5' in alphabetic series slot -> 'S'; 'S' in final numeric slot -> '5'
        val parsed = IndianPlateRegexParser.parse("MH 12 5A 12S4")
        assertNotNull(parsed)
        assertEquals("MH 12 SA 1254", parsed?.formattedPlate)
        assertEquals(2, parsed?.correctionCount)
    }

    @Test
    fun `disambiguates state code 0L to DL using known Indian RTO codes`() {
        val parsed = IndianPlateRegexParser.parse("0L 01 AB 1234")
        assertNotNull(parsed)
        assertEquals("DL 01 AB 1234", parsed?.formattedPlate)
        assertTrue(parsed?.isKnownStateCode == true)
    }

    @Test
    fun `strips HSRP IND badge prefix and handles multi-line plates`() {
        val withInd = IndianPlateRegexParser.parse("IND\nKA 05\nMJ 8821")
        assertNotNull(withInd)
        assertEquals("KA 05 MJ 8821", withInd?.formattedPlate)

        val gluedInd = IndianPlateRegexParser.parse("INDTN07CK4321")
        assertNotNull(gluedInd)
        assertEquals("TN 07 CK 4321", gluedInd?.formattedPlate)
    }

    @Test
    fun `rejects non-plate strings such as phone numbers and random text`() {
        assertNull(IndianPlateRegexParser.parse("9876543210"))
        assertNull(IndianPlateRegexParser.parse("STOP SLOW DOWN"))
        assertNull(IndianPlateRegexParser.parse("KA 01"))
        assertNull(IndianPlateRegexParser.parse("   "))
    }

    @Test
    fun `validates strict regex format helper`() {
        assertTrue(IndianPlateRegexParser.isValidPlateFormat("KA 01 AB 1234"))
        assertTrue(IndianPlateRegexParser.isValidPlateFormat("KA-01-AB-1234"))
        assertTrue(IndianPlateRegexParser.isValidPlateFormat("22 BH 1234 AA"))
        assertTrue(IndianPlateRegexParser.isValidPlateFormat("23BH9999X"))
        assertFalse(IndianPlateRegexParser.isValidPlateFormat("INVALID 123"))
        assertFalse(IndianPlateRegexParser.isValidPlateFormat("UNREADABLE"))
    }
}
