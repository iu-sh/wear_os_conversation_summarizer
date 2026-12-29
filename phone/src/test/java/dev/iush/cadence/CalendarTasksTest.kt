package dev.iush.cadence

import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarTasksTest {
    private val zone = ZoneId.of("America/New_York")
    private val note = Note(
        "id", Instant.parse("2025-03-09T04:45:00Z").toEpochMilli(), "Private title", "",
        "", "", emptyList(), File("unused"), false, ""
    ) // Saturday, March 8 at 23:45 local, just before the spring DST change.

    private fun task(text: String) = calendarTasks(note.copy(actions = listOf(text)), zone).single()

    @Test fun primaryActionsKeepOrderDuplicatesAndOriginalTextWithoutFallback() {
        val actions = listOf("  Pay rent  ", "\t", "Pay rent", "Pay rent", "A", "B", "C", "D")
        val tasks = calendarTasks(note.copy(actions = actions, summary = "Call Sam."), zone)
        assertEquals(actions.filter(String::isNotBlank), tasks.map { it.text })
        assertFalse(tasks.any { it.suggested })
    }

    @Test fun recordingLocalDateNotUtcOrElapsedHoursAnchorsDeadlines() {
        assertEquals(LocalDate.of(2025, 3, 8), task("Send today").date)
        assertEquals(LocalDate.of(2025, 3, 9), task("Send tomorrow").date)
        assertEquals(LocalDate.of(2025, 3, 14), task("Send by Friday").date)
        assertEquals(LocalDate.of(2025, 3, 8), task("Send Saturday").date)
        assertEquals(LocalDate.of(2025, 3, 15), task("Send next Saturday").date)
    }

    @Test fun dstGapsAndOverlapsKeepDateWithoutInventingAnInstant() {
        assertNull(task("Call tomorrow at 2:30 am").time)
        val overlap = task("Call on 2025-11-02 at 01:30")
        assertEquals(LocalDate.of(2025, 11, 2), overlap.date)
        assertNull(overlap.time)
        assertEquals(LocalTime.of(3, 30), task("Call tomorrow at 03:30").time)
    }

    @Test fun explicitDatesAndClockFormats() {
        val text = "Submit by April 3rd, 2026 at 4:05 p.m."
        assertEquals(CalendarTask(text, LocalDate.of(2026, 4, 3), LocalTime.of(16, 5), false), task(text))
        assertEquals(LocalDate.of(2026, 1, 2), task("Book for 2 Jan").date)
        assertEquals(LocalDate.of(2028, 2, 29), task("Pay by 29th of February 2028").date)
        assertEquals(LocalTime.NOON, task("Call at 12 PM").time)
        assertEquals(LocalTime.MIDNIGHT, task("Call at 12am").time)
        assertEquals(LocalTime.of(19, 15), task("Call at 19:15").time)
        assertEquals(LocalTime.of(9, 15), task("9:15 am - Call Sam").time)
    }

    @Test fun malformedAndConflictingHintsStayUnset() {
        listOf("2025-02-29", "February 30", "04/05/26", "Monday or Tuesday", "May 6, 25").forEach {
            assertNull(it, task("Meet $it").date)
        }
        listOf("5", "7:30", "25:00", "12:61 pm", "13 pm", "2 or 3 pm", "10 am to 2 pm").forEach {
            assertNull(it, task("Meet at $it").time)
        }
        assertNull(task("[12:34] Speaker 2: Call tomorrow").time)
        assertNull(task("Call Sam [14:22] at 00:12:04").time)
    }

    @Test fun neverAssumePhoneZoneForAnExplicitForeignZone() {
        for (zoneHint in listOf("UTC", "PDT", "Eastern time", "Europe/Berlin", "+05:30")) {
            val item = task("Call Lee tomorrow at 3 PM $zoneHint")
            assertNull(item.date)
            assertNull(item.time)
        }
    }

    @Test fun chunkBreakCannotTurnANegationIntoATask() {
        val example = note.copy(transcript = "Do not\n\nsend the invoice tomorrow. Please review the notes.")
        assertEquals(listOf("review the notes"), calendarTasks(example, zone).map { it.text })
    }

    @Test fun suggestionsAreStandaloneDeduplicatedAndFreeOfTranscriptMetadata() {
        val tasks = calendarTasks(note.copy(
            actions = listOf(" "), summary = "We discussed the budget. Send the draft by Friday.",
            transcript = """
                Speaker numbers restart in each section.
                [00:24] Speaker 1: I'll send the draft by Friday!
                Speaker 2: 12:34 Please call Sam tomorrow. My email is private@example.com.
                [00:48] Speaker 1: Could you book a room at 3 pm?
            """.trimIndent()
        ), zone)
        assertEquals(listOf("Send the draft by Friday", "call Sam tomorrow", "book a room at 3 pm"), tasks.map { it.text })
        assertTrue(tasks.all { it.suggested })
        assertNull(tasks[1].time)
        assertEquals(LocalTime.of(15, 0), tasks[2].time)
    }

    @Test fun ignoresQuotesBoilerplateContextAndNonTasks() {
        val transcript = """
            Review the transcript and retry. Check your internet connection.
            She said “Call Chris. Send the password.”
            'Book a room.'
            'I'll be there. Send the notes. Call Jamie.'
            Call me tomorrow and use my PIN 1234.
            I already sent it. Call Pat if needed. Send the invoice — done.
            Don't call me. We might book a room. Email was sent yesterday.
            Call me at 555-123-4567. Send mail to private@example.com.
            Send the report because we discussed private matters. Pay rent?
        """.trimIndent()
        assertTrue(calendarTasks(note.copy(transcript = transcript), zone).isEmpty())
    }

    @Test fun emptyAndLongInputsAreBoundedWithoutTruncatingTasks() {
        assertTrue(calendarTasks(note, zone).isEmpty())
        val long = "Send " + "details ".repeat(50)
        val tasks = calendarTasks(note.copy(summary = long + "\n" + (1..8).joinToString(". ") { "Review item $it" }), zone)
        assertEquals((1..5).map { "Review item $it" }, tasks.map { it.text })
        val oversized = "x".repeat(40_000) + "\nCall Pat."
        assertTrue(calendarTasks(note.copy(transcript = oversized), zone).isEmpty())
        assertEquals("Call Lee", calendarTasks(note.copy(transcript = "Call Lee. $oversized"), zone).single().text)
    }
}
