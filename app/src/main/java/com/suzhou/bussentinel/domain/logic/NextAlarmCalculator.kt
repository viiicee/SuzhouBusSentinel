package com.suzhou.bussentinel.domain.logic

import com.suzhou.bussentinel.data.local.HolidayCalendar
import com.suzhou.bussentinel.data.local.RuntimeSnapshotEntity
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** Pure calendar arithmetic. The original PRD name is retained for its JVM contract. */
class NextAlarmCalculator(private val calendar: HolidayCalendar) {
    fun next(
        rule: SubscriptionEntity,
        now: ZonedDateTime,
        snoozedDate: String? = null,
    ): ZonedDateTime? {
        if (!rule.isEnabled) return null
        for (offset in 0L until 14L) {
            val day = now.toLocalDate().plusDays(offset)
            if (!matches(rule, day, snoozedDate)) continue
            val start = at(day, rule.startTimeMinute, now.zone)
            if (start.isAfter(now)) return start
        }
        return null
    }

    fun activeEnd(rule: SubscriptionEntity, now: ZonedDateTime, snoozedDate: String? = null): Long? {
        val day = now.toLocalDate()
        if (!rule.isEnabled || !matches(rule, day, snoozedDate)) return null
        val start = at(day, rule.startTimeMinute, now.zone)
        val end = at(day, rule.endTimeMinute, now.zone)
        return if (!now.isBefore(start) && now.isBefore(end)) end.toInstant().toEpochMilli() else null
    }

    /** A stop belongs to the displayed session. Temporary trips cannot skip a later start. */
    fun dismissalDate(rule: SubscriptionEntity, row: RuntimeSnapshotEntity, now: ZonedDateTime): String? {
        if (row.subscriptionId != rule.id || row.isTemporaryMode || !row.activeAt(now.toInstant().toEpochMilli()))
            return null
        return if (activeEnd(rule, now) == null) null else now.toLocalDate().toString()
    }

    private fun matches(rule: SubscriptionEntity, day: LocalDate, snooze: String?) =
        day.toString() != snooze && calendar.matches(day, rule.repeatDaysBitmask, rule.skipCnHolidays)

    private fun at(date: LocalDate, minute: Int, zone: ZoneId) =
        ZonedDateTime.of(date, LocalTime.of(minute / 60, minute % 60), zone)
}
