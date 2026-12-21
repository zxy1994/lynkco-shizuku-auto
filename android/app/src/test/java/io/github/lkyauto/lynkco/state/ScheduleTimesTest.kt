package io.github.lkyauto.lynkco.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduleTimesTest {
    @Test
    fun normalizeCanonicalizesSortsAndFallsBackToLegacySingleTime() {
        assertEquals(
            listOf("06:30", "12:00", "18:30"),
            ScheduleTimes.normalize(listOf("18:30", "6:30", "12:00", "06:30"), 7, 45)
        )
        assertEquals(listOf("07:45"), ScheduleTimes.normalize(emptyList(), 7, 45))
        assertEquals(listOf("07:45"), ScheduleTimes.normalize(listOf("bad"), 7, 45))
    }

    @Test
    fun normalizeCapsAtSixTimes() {
        val input = listOf("01:00", "02:00", "03:00", "04:00", "05:00", "06:00", "07:00")
        assertEquals(6, ScheduleTimes.normalize(input, 6, 30).size)
    }

    @Test
    fun parseInputAcceptsCommaSpaceAndChineseSeparators() {
        assertEquals(
            listOf("06:30", "12:00", "18:30"),
            ScheduleTimes.parseInput("18:30，06:30 12:00")
        )
    }

    @Test
    fun parseInputRejectsInvalidOrTooManyTimes() {
        assertTrue(runCatching { ScheduleTimes.parseInput("25:00") }.isFailure)
        assertTrue(runCatching { ScheduleTimes.parseInput("") }.isFailure)
        assertTrue(runCatching { ScheduleTimes.parseInput("01:00,02:00,03:00,04:00,05:00,06:00,07:00") }.isFailure)
        assertFalse(ScheduleTimes.isValid("24:00"))
        assertTrue(ScheduleTimes.isValid("23:59"))
    }

    @Test
    fun appConfigEffectiveTimesMigratesLegacyFields() {
        val legacy = AppConfig(scheduleHour = 7, scheduleMinute = 45)
        assertEquals(listOf("07:45"), legacy.effectiveScheduleTimes())

        val multi = AppConfig(scheduleTimes = listOf("18:30", "06:30"))
        assertEquals(listOf("06:30", "18:30"), multi.effectiveScheduleTimes())
        assertEquals(18 to 30, ScheduleTimes.hourMinute("18:30"))
    }
}
