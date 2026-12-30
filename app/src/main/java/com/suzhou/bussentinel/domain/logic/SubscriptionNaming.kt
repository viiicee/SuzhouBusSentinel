package com.suzhou.bussentinel.domain.logic

import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.domain.model.compactRouteName

private const val MAX_NAME_CODE_POINTS = 16
private const val WEEKDAY_MASK = 0b0011111
private const val WEEKEND_MASK = 0b1100000

private fun String.truncateCodePoints(limit: Int = MAX_NAME_CODE_POINTS): String {
    if (codePointCount(0, length) <= limit) return this
    return substring(0, offsetByCodePoints(0, limit))
}

/** Period label derived from start time and repeat-day pattern (weekday vs weekend-only). */
fun suggestedPeriod(startMinute: Int, repeatDaysBitmask: Int = WEEKDAY_MASK): String {
    val weekendOnly = (repeatDaysBitmask and WEEKDAY_MASK) == 0 && (repeatDaysBitmask and WEEKEND_MASK) != 0
    return if (weekendOnly) {
        when (startMinute) {
            in 5 * 60 until 11 * 60 -> "周末早班"
            in 11 * 60 until 14 * 60 -> "周末午间"
            in 14 * 60 until 17 * 60 -> "周末下午"
            in 17 * 60 until 23 * 60 -> "周末晚间"
            else -> "周末夜间"
        }
    } else {
        when (startMinute) {
            in 5 * 60 until 11 * 60 -> "上班"
            in 11 * 60 until 14 * 60 -> "午间出行"
            in 14 * 60 until 16 * 60 -> "下午出行"
            in 16 * 60 until 23 * 60 -> "下班"
            else -> "夜间出行"
        }
    }
}

/** Standalone time-based fallback when no route has been picked yet. */
fun suggestedName(startMinute: Int): String = suggestedPeriod(startMinute)

/**
 * Smart automatic name combining the chosen route with the commute period
 * (e.g. "89路 · 上班", "89路 · 周末早班"), falling back to the period alone
 * before a route is selected. Always fits within 16 code points.
 */
fun suggestedName(rule: SubscriptionEntity): String {
    val period = suggestedPeriod(rule.startTimeMinute, rule.repeatDaysBitmask)
    val route = compactRouteName(rule.routeName).trim()
    if (route.isEmpty()) return period
    val shortPeriod = when (period) {
        "午间出行" -> "午间"
        "下午出行" -> "下午"
        "夜间出行" -> "夜间"
        else -> period
    }
    val combined = "$route · $shortPeriod"
    return if (combined.codePointCount(0, combined.length) <= MAX_NAME_CODE_POINTS) combined
    else "$route$shortPeriod".truncateCodePoints()
}

/** Contextual one-tap naming chips for the subscription editor. */
fun quickNameCandidates(rule: SubscriptionEntity): List<String> {
    val route = compactRouteName(rule.routeName).trim()
    val station = rule.stationName.trim()
    val end = rule.endStation.trim()
    val smart = suggestedName(rule)
    val raw = buildList {
        add(smart)
        if (route.isNotEmpty() && end.isNotEmpty()) add("${route}往${end}".truncateCodePoints())
        if (station.isNotEmpty() && route.isNotEmpty()) add("${station}·${route}".truncateCodePoints())
        add("上班")
        add("下班")
        add("接送")
    }
    return raw.map { it.trim() }
        .filter { it.isNotEmpty() && it.codePointCount(0, it.length) <= MAX_NAME_CODE_POINTS }
        .distinct()
        .take(5)
}

fun SubscriptionEntity.withAutomaticName(enabled: Boolean): SubscriptionEntity = copy(
    nameFollowsTime = enabled,
    name = if (enabled) suggestedName(this) else name
)

// A manual name can equal a suggestion. Persist the choice instead of guessing from the text.
fun SubscriptionEntity.withTypedName(text: String): SubscriptionEntity {
    if (text == name || text.codePointCount(0, text.length) > MAX_NAME_CODE_POINTS) return this
    return copy(name = text, nameFollowsTime = false)
}

fun SubscriptionEntity.withMonitoringWindow(start: Int, end: Int): SubscriptionEntity {
    val updated = copy(startTimeMinute = start, endTimeMinute = end)
    return if (nameFollowsTime) updated.copy(name = suggestedName(updated)) else updated
}

fun SubscriptionEntity.withRepeatDays(bitmask: Int): SubscriptionEntity {
    val updated = copy(repeatDaysBitmask = bitmask)
    return if (nameFollowsTime) updated.copy(name = suggestedName(updated)) else updated
}
