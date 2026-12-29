package com.suzhou.bussentinel.domain.model

import com.suzhou.bussentinel.data.local.SubscriptionEntity
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class ReminderMode(val label: String, val sound: Boolean, val vibrate: Boolean) {
    VIBRATE("仅振动", false, true),
    RING("仅响铃", true, false),
    BOTH("响铃加振动", true, true)
}

val SubscriptionEntity.departureEnabled: Boolean get() = departureReminder && walkMinutes > 0

enum class BusArrivalStatus {
    NO_DATA, NOT_STARTED, ENDED, WAITING_DEPARTURE, AT_STATION, ARRIVING_SOON, APPROACHING
}

data class BusArrival(
    val status: BusArrivalStatus,
    val minutes: Int?,
    val stations: Int?,
    val distanceMeters: Int?,
    val startTime: String? = null,
    val leaveTime: String? = null,
) {
    val effectiveMinutes: Int? get() = when (status) {
        BusArrivalStatus.AT_STATION, BusArrivalStatus.ARRIVING_SOON -> 0
        BusArrivalStatus.APPROACHING -> (minutes ?: 0).coerceAtLeast(0)
        else -> null
    }
    val distanceText: String get() = if ((distanceMeters ?: 0) > 0)
        "%.1fkm".format(Locale.ROOT, distanceMeters!! / 1000.0) else "100m内"
    val timeText: String get() = when (status) {
        BusArrivalStatus.NO_DATA -> "暂无车辆信息"
        BusArrivalStatus.NOT_STARTED -> "未运营 · 首班 $startTime"
        BusArrivalStatus.ENDED -> "今日已停运"
        BusArrivalStatus.WAITING_DEPARTURE ->
            if (leaveTime.isNullOrBlank()) "等待发车" else "待发 · ${leaveTime}发车"
        BusArrivalStatus.AT_STATION -> "已进站"
        BusArrivalStatus.ARRIVING_SOON -> "即将进站"
        BusArrivalStatus.APPROACHING -> if ((minutes ?: 0) > 0) "${minutes}分" else "1分内"
    }
    val details: String get() = when (status) {
        BusArrivalStatus.APPROACHING -> "${stations}站 · $distanceText"
        BusArrivalStatus.ARRIVING_SOON -> distanceText
        else -> ""
    }
    val brief: String get() = if (status == BusArrivalStatus.APPROACHING) "$timeText · ${stations}站" else timeText
    val full: String get() = if (details.isEmpty()) timeText else "$timeText · $details"
}

data class BusViewState(
    val first: BusArrival,
    val second: BusArrival,
    val firstMissed: Boolean,
    val focusSecond: Boolean,
    val leaveIn: Int?,
    val pendingDeparture: String?,
) {
    val focused get() = if (focusSecond) second else first
    val urgent get() = leaveIn != null && leaveIn in 0..2
    val advice: String get() = when {
        pendingDeparture != null -> "待发 $pendingDeparture"
        leaveIn == null -> ""
        leaveIn < 0 -> "可能赶不上"
        leaveIn == 0 -> "现在出门!"
        else -> "还有 ${leaveIn} 分出门" + if (urgent) "!" else ""
    }
    val compact: String get() {
        val prefix = if (focusSecond) "下班 " else ""
        val label = when {
            pendingDeparture != null -> "待发 $pendingDeparture"
            urgent -> "${focused.timeText} · 立即出门!"
            focused.status == BusArrivalStatus.WAITING_DEPARTURE && !focused.leaveTime.isNullOrBlank() ->
                "待发 ${focused.leaveTime}"
            else -> focused.brief
        }
        return prefix + label
    }
    // The endpoint only supplies one leaveTime for the route. If both slots are waiting,
    // it describes the first departure and is not evidence of another bus at that time.
    private val secondFallback: String? get() = when {
        first.status == BusArrivalStatus.WAITING_DEPARTURE && !first.leaveTime.isNullOrBlank() &&
            (second.status == BusArrivalStatus.NO_DATA ||
                (second.status == BusArrivalStatus.WAITING_DEPARTURE && second.leaveTime == first.leaveTime)) ->
            "暂无预报"
        first.effectiveMinutes != null && second.status == BusArrivalStatus.NO_DATA && !first.leaveTime.isNullOrBlank() ->
            "待发 ${first.leaveTime}"
        else -> null
    }
    val secondLine: String get() = secondFallback ?: second.brief
    val secondFull: String get() = secondFallback ?: second.full
}

// Some responses repeat a complete itinerary inside the route name. Keep branch names
// (e.g. 2路（区间）) intact, but leave room for the ETA on small surfaces.
private val numberedItinerary = Regex("""([0-9]+)路?\s*[（(].+(?:=>|→|->).+[)）]""")
fun compactRouteName(name: String): String {
    val label = name.trim()
    if (label.isNotEmpty() && label.all(Char::isDigit)) return label + "路"
    return numberedItinerary.matchEntire(label)?.let { it.groupValues[1] + "路" } ?: label
}
val SubscriptionEntity.shortRoute: String get() = compactRouteName(routeName)
val SubscriptionEntity.direction: String get() =
    if (endStation.isBlank()) stationName else "$stationName → $endStation"
val SubscriptionEntity.routeTitle: String get() = "${if (endStation.isBlank()) routeName else shortRoute} · $direction"
val SubscriptionEntity.timeWindow: String get() = "${hhmm(startTimeMinute)} – ${hhmm(endTimeMinute)}"
val SubscriptionEntity.dayLabel: String get() = when (repeatDaysBitmask) {
    31 -> "工作日"
    127 -> "每天"
    else -> "周" + "一二三四五六日".filterIndexed { i, _ -> (repeatDaysBitmask and (1 shl i)) != 0 }
}
val SubscriptionEntity.alertLabel: String get() = when (alertType) {
    "BY_MINUTES" -> "≤${alertThreshold}分提醒"
    "BY_STATIONS" -> "≤${alertThreshold}站提醒"
    else -> if (departureEnabled) "仅出门提醒" else "不提醒"
}

fun hhmm(minute: Int): String = "%02d:%02d".format(Locale.ROOT, minute / 60, minute % 60)
private val clock = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
fun clockText(epoch: Long) = if (epoch == 0L) "尚未更新"
    else Instant.ofEpochMilli(epoch).atZone(ZoneId.systemDefault()).format(clock)
fun nextText(next: ZonedDateTime?, today: LocalDate = LocalDate.now()): String {
    next ?: return "暂无自动安排"
    val label = when (next.toLocalDate()) {
        today -> "今天"
        today.plusDays(1) -> "明天"
        else -> "${next.monthValue}月${next.dayOfMonth}日"
    }
    return "$label ${next.format(clock)}"
}
fun ageText(last: Long, now: Long): String {
    val seconds = ((now - last) / 1000).coerceAtLeast(0)
    return when {
        last == 0L -> "等待更新"
        seconds < 3 -> "刚刚更新"
        seconds < 60 -> "${seconds}秒前更新"
        seconds < 3600 -> "${seconds / 60}分钟前更新"
        else -> "${clockText(last)} 更新"
    }
}
