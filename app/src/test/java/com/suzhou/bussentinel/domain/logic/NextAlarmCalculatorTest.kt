package com.suzhou.bussentinel.domain.logic

import com.suzhou.bussentinel.data.local.HolidayCalendar
import com.suzhou.bussentinel.data.local.RuntimeSnapshotEntity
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
    @Test fun temporaryCheckAtFourLeavesThisEveningAtSevenIntact() {
        val evening = rule.copy(id = 72, startTimeMinute = 19 * 60, endTimeMinute = 20 * 60)
        val four = at("2026-12-30T16:00")
        val seven = at("2026-12-30T19:00")
        val temporary = RuntimeSnapshotEntity(subscriptionId = 72, isMonitoring = true, isTemporaryMode = true,
            sessionStartEpochMs = four.toInstant().toEpochMilli(),
            monitorEndEpochMs = four.plusMinutes(30).toInstant().toEpochMilli())
        for (minute in listOf(0L, 1L, 29L, 30L)) {
            val stop = four.plusMinutes(minute)
            val dismissed = calculator.dismissalDate(evening, temporary, stop)
            assertNull(dismissed)
            assertEquals(seven, calculator.next(evening, stop, dismissed))
        }
    }

    @Test fun onlyAnActiveScheduledTripCanDismissItsOwnDate() {
        val evening = rule.copy(id = 72, startTimeMinute = 19 * 60, endTimeMinute = 20 * 60)
        val start = at("2026-12-30T19:00")
        val end = start.plusHours(1)
        val row = RuntimeSnapshotEntity(subscriptionId = 72, isMonitoring = true,
            sessionStartEpochMs = start.toInstant().toEpochMilli(), monitorEndEpochMs = end.toInstant().toEpochMilli())
        val during = start.plusMinutes(15)
        val date = calculator.dismissalDate(evening, row, during)
        assertEquals("2026-12-30", date)
        assertNull(calculator.activeEnd(evening, during, date))
        assertEquals(row.monitorEndEpochMs, calculator.activeEnd(evening, during))
        assertEquals(start.plusDays(1), calculator.next(evening, during, date))
        assertNull(calculator.dismissalDate(evening, row.copy(isTemporaryMode = true), during))
        assertNull(calculator.dismissalDate(evening, row.copy(subscriptionId = 80), during))
        assertNull(calculator.dismissalDate(evening, row.copy(isMonitoring = false), during))
        assertNull(calculator.dismissalDate(evening, row, end))
        assertNull(calculator.dismissalDate(evening, row.copy(monitorEndEpochMs = Long.MAX_VALUE), end))
        assertNull(calculator.dismissalDate(evening.copy(isEnabled = false), row, during))
    }

    @Test fun disabledAndNoDayWithinFourteenDays() {
        assertNull(next("2026-03-02T07:00", rule.copy(isEnabled = false)))
        val now = at("2026-03-02T07:00")
        val blocked = HolidayCalendar((0L..13L).map { now.toLocalDate().plusDays(it) }.toSet())
        assertNull(NextAlarmCalculator(blocked).next(rule, now))
    }
}
