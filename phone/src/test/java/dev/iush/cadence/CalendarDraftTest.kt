package dev.iush.cadence

import org.junit.Assert.*
import org.junit.Test
import java.time.*

class CalendarDraftTest {
    private val berlin = ZoneId.of("Europe/Berlin")
    @Test fun dayOnlyUsesUtcBoundsAcrossTimeZones() {
        val task = CalendarTask("Send invoice", LocalDate.parse("2026-03-29"), null, false)
        val slot = requireNotNull(task.window(berlin))
        assertTrue(slot.allDay)
        assertEquals(Instant.parse("2026-03-29T00:00:00Z").toEpochMilli(), slot.start)
        assertEquals(86_400_000L, slot.end - slot.start)
        assertEquals(slot, task.window(ZoneId.of("America/Los_Angeles")))
    }
    @Test fun avoidsInventingDatesOrResolvingAmbiguousTimes() {
        val task = CalendarTask("Call", null, LocalTime.of(2, 30), true)
        assertNull(task.window(berlin))
        assertNull(task.copy(date = LocalDate.parse("2026-03-29")).window(berlin))
        assertNull(task.copy(date = LocalDate.parse("2026-10-25")).window(berlin))
        val slot = requireNotNull(task.copy(date = LocalDate.parse("2026-10-26")).window(berlin))
        assertFalse(slot.allDay)
        assertEquals(Instant.parse("2026-10-26T01:30:00Z").toEpochMilli(), slot.start)
        assertEquals(1_800_000L, slot.end - slot.start)
    }
}
