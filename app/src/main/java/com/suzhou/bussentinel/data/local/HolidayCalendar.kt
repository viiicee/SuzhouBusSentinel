package com.suzhou.bussentinel.data.local

import java.time.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

class HolidayCalendar(
    val holidays: Set<LocalDate> = emptySet(),
    val workdays: Set<LocalDate> = emptySet(),
) {
    fun matches(day: LocalDate, mask: Int, skip: Boolean): Boolean {
        if (skip && day in holidays) return false
        if (skip && day in workdays && (mask and WEEKDAYS) == WEEKDAYS) return true
        return (mask and (1 shl (day.dayOfWeek.value - 1))) != 0
    }

    @Serializable
    private data class Table(val holidays: List<String>, val workdays: List<String>)

    companion object {
        const val WEEKDAYS = 0b0011111
        const val ASSET = "cn_holidays_2026_2027.json"

        fun fromJson(json: String): HolidayCalendar {
            val table = Json.decodeFromString<Table>(json)
            return HolidayCalendar(
                table.holidays.map(LocalDate::parse).toSet(),
                table.workdays.map(LocalDate::parse).toSet()
            )
        }
    }
}
