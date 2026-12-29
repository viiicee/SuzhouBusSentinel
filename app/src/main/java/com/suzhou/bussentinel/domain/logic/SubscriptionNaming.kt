package com.suzhou.bussentinel.domain.logic

import com.suzhou.bussentinel.data.local.SubscriptionEntity

/** Use the selected start of monitoring, independent of the phone's current time. */
fun suggestedName(startMinute: Int): String = when (startMinute) {
    in 5 * 60 until 11 * 60 -> "上班"
    in 11 * 60 until 14 * 60 -> "午间出行"
    in 14 * 60 until 16 * 60 -> "下午出行"
    in 16 * 60 until 23 * 60 -> "下班"
    else -> "夜间出行"
}

fun SubscriptionEntity.withAutomaticName(enabled: Boolean) = copy(
    nameFollowsTime = enabled,
    name = if (enabled) suggestedName(startTimeMinute) else name
)

// A manual name can equal a suggestion. Persist the choice instead of guessing from the text.
fun SubscriptionEntity.withTypedName(text: String): SubscriptionEntity {
    if (text == name || text.codePointCount(0, text.length) > 16) return this
    return copy(name = text, nameFollowsTime = false)
}

fun SubscriptionEntity.withMonitoringWindow(start: Int, end: Int) = copy(
    startTimeMinute = start,
    endTimeMinute = end,
    name = if (nameFollowsTime) suggestedName(start) else name
)
