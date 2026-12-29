package com.suzhou.bussentinel.domain.logic

import com.suzhou.bussentinel.data.local.HolidayCalendar
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import java.io.File
import java.time.*
import org.junit.Assert.*
import org.junit.Test

class NextAlarmCalculatorTest {
    private val calendar = HolidayCalendar.fromJson(File("src/main/assets/${HolidayCalendar.ASSET}").readText())
    private val calculator = NextAlarmCalculator(calendar)
    private val rule = SubscriptionEntity()
    private fun at(text: String) = LocalDateTime.parse(text).atZone(ZoneId.of("Asia/Shanghai"))
    private fun next(text: String, config: SubscriptionEntity = rule, snooze: String? = null) =
        calculator.next(config, at(text), snooze)

    @Test fun weekdayAdvancesStrictlyIntoFuture() {
        assertEquals(at("2026-03-02T07:50"), next("2026-03-02T07:49:59"))
        assertEquals(at("2026-03-03T07:50"), next("2026-03-02T07:50"))
    }
    @Test fun fridaySkipsWeekend() {
        assertEquals(at("2026-03-09T07:50"), next("2026-03-06T17:00"))
    }
    @Test fun nationalHolidaysSkippedBothYears() {
        assertEquals(at("2026-02-24T07:50"), next("2026-02-15T06:00"))
        assertEquals(at("2027-10-08T07:50"), next("2027-10-01T07:30"))
        assertEquals(at("2027-02-14T07:50"), next("2027-02-05T07:30"))
        assertEquals(33, calendar.holidays.count { it.year == 2026 })
        assertEquals(29, calendar.holidays.count { it.year == 2027 })
        assertEquals(11, calendar.workdays.size)
    }
    @Test fun makeupSaturdayRequiresFullWeekdayMaskOrExplicitDay() {
        assertEquals(at("2026-02-14T07:50"), next("2026-02-13T18:00"))
        assertEquals(at("2026-02-24T07:50"), next("2026-02-13T18:00", rule.copy(repeatDaysBitmask = 3)))
        assertEquals(at("2026-02-14T07:50"), next("2026-02-13T18:00", rule.copy(repeatDaysBitmask = 32)))
    }
    @Test fun skipOffOnlyLooksAtWeekdayAndUnknownYearsFallBack() {
        assertEquals(at("2026-02-16T07:50"), next("2026-02-13T18:00", rule.copy(skipCnHolidays = false)))
        assertEquals(at("2028-01-03T07:50"), next("2028-01-01T07:30"))
    }
    @Test fun snoozeOnlyAppliesToOneDateAndEndIsExclusive() {
        assertEquals(at("2026-03-03T07:50"), next("2026-03-02T07:20", snooze = "2026-03-02"))
        assertNull(calculator.activeEnd(rule, at("2026-03-02T07:50"), "2026-03-02"))
        assertEquals(at("2026-03-02T08:30").toInstant().toEpochMilli(),
            calculator.activeEnd(rule, at("2026-03-02T07:50")))
        assertNull(calculator.activeEnd(rule, at("2026-03-02T08:30")))
    }
    @Test fun disabledAndNoDayWithinFourteenDays() {
        assertNull(next("2026-03-02T07:00", rule.copy(isEnabled = false)))
        val now = at("2026-03-02T07:00")
        val blocked = HolidayCalendar((0L..13L).map { now.toLocalDate().plusDays(it) }.toSet())
        assertNull(NextAlarmCalculator(blocked).next(rule, now))
    }
}
