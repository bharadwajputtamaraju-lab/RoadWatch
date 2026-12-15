package com.roadwatch.app.domain.report

import com.roadwatch.app.domain.model.ViolationType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZonedDateTime

class ReportFormatterTest {

    @Test
    fun `formats structured WhatsApp report with MV Act section, heading, IST time and Maps link`() {
        val epochMillis = ZonedDateTime.of(
            2026, 3, 15, 18, 45, 30, 0,
            ReportFormatter.IST_ZONE
        ).toInstant().toEpochMilli()

        val report = ReportFormatter.formatWhatsAppReport(
            violationType = ViolationType.WRONG_SIDE,
            plateNumber = "ts 09 ef 1234",
            timestampMillis = epochMillis,
            address = "Jubilee Hills Checkpost, Hyderabad",
            latitude = 17.428512,
            longitude = 78.412645,
            roadSideReference = "024° NNE | Left Side (Correct — India LHT)"
        )

        val expected = """
            *TRAFFIC VIOLATION REPORT*
            • *Violation:* Wrong-Side Driving (MV Act Sec. 184(E) / 177)
            • *Vehicle No:* TS 09 EF 1234
            • *Date & Time:* 15 Mar 2026, 06:45:30 PM IST
            • *Travel Side & Heading:* 024° NNE | Left Side (Correct — India LHT)
            • *Location:* Jubilee Hills Checkpost, Hyderabad (17.428512, 78.412645)
            • *Map Link:* https://maps.google.com/?q=17.428512,78.412645
        """.trimIndent()

        assertEquals(expected, report)
    }

    @Test
    fun `uses clean fallbacks when plate or address is blank`() {
        val report = ReportFormatter.formatWhatsAppReport(
            violationType = ViolationType.SIGNAL_JUMP,
            plateNumber = "   ",
            timestampMillis = 1_700_000_000_000L,
            address = "",
            latitude = 12.971599,
            longitude = 77.594563
        )

        assertTrue(report.contains("• *Vehicle No:* UNREADABLE"))
        assertTrue(report.contains("MV Act Sec. 119 / 177 / 184"))
        assertTrue(report.contains("• *Location:* Location Unavailable (12.971599, 77.594563)"))
        assertTrue(report.contains("• *Map Link:* https://maps.google.com/?q=12.971599,77.594563"))
    }

    @Test
    fun `converts Indian helpline numbers into WhatsApp JID format`() {
        assertEquals(
            "919010203626@s.whatsapp.net",
            ReportFormatter.toWhatsAppJid("+91 90102-03626")
        )
        assertEquals(
            "919010203626@s.whatsapp.net",
            ReportFormatter.toWhatsAppJid("9010203626")
        )
        assertNull(ReportFormatter.toWhatsAppJid("12345"))
    }
}
