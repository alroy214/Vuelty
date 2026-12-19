package com.vuelty.travel

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IcsBookingPreviewTest {
    private fun calendar(eventFields: String = "", start: String = "DTSTART:20261211T100000Z",
        end: String = "DTEND:20261211T110000Z", title: String = "Museum\\, West"):
        String = "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//Test fixture//EN\r\nBEGIN:VEVENT\r\n" +
        "UID:discard-uid\r\nDTSTAMP:20261201T120000Z\r\n$start\r\n$end\r\nSUMMARY:$title\r\n" +
        eventFields + "END:VEVENT\r\nEND:VCALENDAR\r\n"

    @Test fun acceptsUtcOrMatchingNamedZoneWithoutCopyingPrivateMetadata() {
        assertEquals(BookingTextFields("Museum, West", "2026-12-11", "10:00", "11:00", "UTC"),
            readSingleIcsPreview(ByteArrayInputStream(calendar(
                "DESCRIPTION:private value\r\nCONTACT:private contact\r\nURL:https://example.invalid\r\n",
            ).toByteArray())))
        val paris = calendar(start = "DTSTART;TZID=Europe/Paris:20261211T100000",
            end = "DTEND;TZID=Europe/Paris:20261211T110000", title = "Musée\r\n  entry")
        assertEquals(BookingTextFields("Musée entry", "2026-12-11", "10:00", "11:00", "Europe/Paris"),
            parseSingleIcsPreview(paris.toByteArray()))
    }

    @Test fun previewsExplicitMinuteDurationWithoutGuessingAnEndOrChangingTheZone() {
        val utc = parseSingleIcsPreview(calendar(end = "DURATION:PT1H15M").toByteArray())
        assertEquals("11:15", utc?.end)
        assertEquals("UTC", utc?.zone)
        val spring = parseSingleIcsPreview(calendar(
            start = "DTSTART;TZID=Europe/Paris:20260329T013000", end = "DURATION:PT1H",
        ).toByteArray())
        assertEquals("03:30", spring?.end)
        assertEquals("Europe/Paris", spring?.zone)
        for (duration in listOf("PT", "PT0M", "-PT1H", "P1D", "PT30S", "PT99H", "PT1M1H")) {
            assertNull(parseSingleIcsPreview(calendar(end = "DURATION:$duration").toByteArray()))
        }
        assertNull(parseSingleIcsPreview(calendar(eventFields = "DURATION:PT1H\r\n").toByteArray()))
        assertNull(parseSingleIcsPreview(calendar(start = "DTSTART:20261211T233000Z",
            end = "DURATION:PT1H").toByteArray()))
        assertNull(parseSingleIcsPreview(calendar(start = "DTSTART;TZID=Europe/Paris:20261025T013000",
            end = "DURATION:PT1H").toByteArray()))
    }

    @Test fun emptyOptionalTextIsIgnoredButRequiredFieldsCannotBeEmpty() {
        val ordinary = parseSingleIcsPreview(calendar().toByteArray())
        assertEquals(ordinary, parseSingleIcsPreview(calendar("DESCRIPTION:\r\nLOCATION:\r\n").toByteArray()))
        assertNull(parseSingleIcsPreview(calendar(start = "DTSTART:").toByteArray()))
        assertNull(parseSingleIcsPreview(calendar(title = "").toByteArray()))
        assertNull(parseSingleIcsPreview(calendar("ATTACH:\r\n").toByteArray()))
    }

    @Test fun acceptsUtf8BomAndKeepsAnEscapedMultilineTitleOnOneLine() {
        val input = "\uFEFF" + calendar(title = "Museum\\nWest")
        assertEquals(BookingTextFields("Museum West", "2026-12-11", "10:00", "11:00", "UTC"),
            parseSingleIcsPreview(input.toByteArray()))
        assertNull(parseSingleIcsPreview(calendar(title = "Museum\\tWest").toByteArray()))
    }

    @Test fun rejectsMultiEventRecurrenceAttachmentsCanceledOrTruncatedCalendars() {
        for (extra in listOf("RRULE:FREQ=DAILY", "RDATE:20261212T100000Z", "STATUS:CANCELLED",
            "ATTACH:https://example.invalid", "EXDATE:20261212T100000Z", "RECURRENCE-ID:20261212T110000Z",
            "END:VEVENT\r\nBEGIN:VEVENT", "SUMMARY:Duplicate")) {
            assertNull(extra, parseSingleIcsPreview(calendar("$extra\r\n").toByteArray()))
        }
        assertNull(parseSingleIcsPreview(calendar().trimEnd().toByteArray()))
        assertNull(parseSingleIcsPreview(calendar().replace("END:VEVENT\r\n", "").toByteArray()))
        assertNull(parseSingleIcsPreview(calendar().replace("BEGIN:VEVENT", "BEGIN:VTIMEZONE\r\nTZID:Europe/Paris\r\nEND:VTIMEZONE\r\nBEGIN:VEVENT").toByteArray()))
        val tooLarge = calendar("DESCRIPTION:" + "a".repeat(MAX_ICS_PREVIEW_BYTES) + "\r\n")
        assertNull(readSingleIcsPreview(ByteArrayInputStream(tooLarge.toByteArray())))
        val malformed = calendar(title = "_").toByteArray().apply {
            this[indexOf('_'.code.toByte())] = 0xff.toByte()
        }
        assertNull(parseSingleIcsPreview(malformed))
    }

    @Test fun refusesFloatingAllDayCrossMidnightDstWrongZoneAndPrecisionLoss() {
        val inputs = listOf(
            calendar(start = "DTSTART:20261211T100000"),
            calendar(start = "DTSTART;VALUE=DATE:20261211"),
            calendar(end = "DTEND:20261212T110000Z"),
            calendar(end = "DTEND:20261211T110001Z"),
            calendar(start = "DTSTART;TZID=Europe/Berlin:20261211T100000",
                end = "DTEND;TZID=Europe/Paris:20261211T110000"),
            calendar(start = "DTSTART;TZID=Europe/Paris:20261025T023000",
                end = "DTEND;TZID=Europe/Paris:20261025T033000"),
            calendar(start = "DTSTART;TZID=Europe/Paris:20260329T023000",
                end = "DTEND;TZID=Europe/Paris:20260329T033000"),
        )
        for (input in inputs) assertNull(parseSingleIcsPreview(input.toByteArray()))
    }

    @Test fun distinguishesWhatTheUserCanRetryWithoutBroadeningTheAcceptedProfile() {
        fun rejectsAs(input: String, problem: IcsPreviewProblem) {
            assertEquals(IcsPreviewRead.Rejected(problem), parseSingleIcsPreviewResult(input.toByteArray()))
        }
        rejectsAs(calendar("RRULE:FREQ=DAILY\r\n"), IcsPreviewProblem.RECURRENCE_OR_MULTIPLE)
        rejectsAs(calendar().replace("END:VCALENDAR", calendar().substringAfter("BEGIN:VEVENT").let {
            "BEGIN:VEVENT$it".trimEnd()
        }), IcsPreviewProblem.RECURRENCE_OR_MULTIPLE)
        rejectsAs(calendar(start = "DTSTART:20261211T100000"), IcsPreviewProblem.EVENT_TIME)
        rejectsAs(calendar().trimEnd(), IcsPreviewProblem.CALENDAR_SHAPE)
        val large = ByteArray(MAX_ICS_PREVIEW_BYTES + 1)
        assertEquals(IcsPreviewRead.Rejected(IcsPreviewProblem.SIZE),
            readSingleIcsPreviewResult(ByteArrayInputStream(large)))
    }
}
