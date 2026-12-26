package com.kienhoang.dualsubreplay.listening

import java.time.LocalTime
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DailyPracticeReminderTimeTest {
    @Test fun chooseNextDailyTimeWithoutAnExactAlarm() {
        val time = LocalTime.of(20, 0)
        val before = ZonedDateTime.parse("2026-12-27T19:30:00+08:00[Asia/Shanghai]")
        val exact = before.withHour(20).withMinute(0)
        assertEquals(exact, DailyPracticeReminder.nextTime(before, time))
        assertEquals(exact.plusDays(1), DailyPracticeReminder.nextTime(exact, time))
        assertEquals(exact.plusDays(1), DailyPracticeReminder.nextTime(exact.plusMinutes(40), time))
    }

    @Test fun respectDaylightSavingTimeAndQuietHours() {
        val before = ZonedDateTime.parse("2026-03-07T21:00:00-05:00[America/New_York]")
        val next = DailyPracticeReminder.nextTime(before, LocalTime.of(20, 0))
        assertEquals("2026-03-08T20:00-04:00[America/New_York]", next.toString())
        assertFalse(DailyPracticeReminder.allowedTime(LocalTime.of(7, 59)))
        assertTrue(DailyPracticeReminder.allowedTime(LocalTime.of(8, 0)))
        assertTrue(DailyPracticeReminder.allowedTime(LocalTime.of(22, 0)))
        assertFalse(DailyPracticeReminder.allowedTime(LocalTime.of(22, 1)))
    }
}
