package com.suzhou.bussentinel.domain.logic

import com.suzhou.bussentinel.data.api.RouteDto
import com.suzhou.bussentinel.data.local.RuntimeSnapshotEntity
import com.suzhou.bussentinel.domain.model.BusArrival
import com.suzhou.bussentinel.domain.model.BusArrivalStatus
import com.suzhou.bussentinel.domain.model.BusArrivalStatus.*
import com.suzhou.bussentinel.domain.model.BusViewState
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

object BusStateEvaluator {
    private val timeFormat = DateTimeFormatter.ofPattern("H:mm[:ss]", Locale.ROOT)
        .withResolverStyle(ResolverStyle.STRICT)

    internal fun time(value: String?): LocalTime? =
        value?.trim()?.let { runCatching { LocalTime.parse(it, timeFormat) }.getOrNull() }

    fun arrival(
        stations: Int?, distance: Int?, minutes: Int?, now: LocalTime,
        startTime: String? = null, endTime: String? = null, leaveTime: String? = null
    ): BusArrival {
        val status = when {
            stations == null || stations < -1 -> NO_DATA
            stations == -1 && time(startTime)?.isAfter(now) == true -> NOT_STARTED
            stations == -1 && time(endTime)?.isBefore(now) == true -> ENDED
            stations == -1 -> WAITING_DEPARTURE
            stations == 0 && (distance ?: 0) == 0 && (minutes ?: 0) == 0 -> AT_STATION
            stations == 0 -> ARRIVING_SOON
            else -> APPROACHING
        }
        return BusArrival(status, minutes, stations, distance, startTime, leaveTime?.trim()?.ifBlank { null })
    }

    fun evaluate(route: RouteDto, walk: Int, now: LocalTime = LocalTime.now()): BusViewState = with(route) {
        val first = arrival(nearbyForecastStation, nearbyForecastDistance, predictArriveTime, now,
            startTime, endTime, leaveTime)
        val second = arrival(nearbyForecastStation2, nearbyForecastDistance2, predictArriveTime2, now,
            startTime, endTime, leaveTime)
        combine(first, second, walk)
    }

    fun restore(row: RuntimeSnapshotEntity, walk: Int): BusViewState = with(row) {
        fun status(name: String) = BusArrivalStatus.entries.firstOrNull { it.name == name } ?: NO_DATA
        combine(
            BusArrival(status(bus1Status), bus1Minutes, bus1Stations, bus1DistanceMeters, routeStartTime, leaveTimeText),
            BusArrival(status(bus2Status), bus2Minutes, bus2Stations, bus2DistanceMeters, routeStartTime, leaveTimeText),
            walk
        )
    }

    private fun combine(a: BusArrival, b: BusArrival, walk: Int): BusViewState {
        val firstLeave = a.effectiveMinutes?.takeIf { walk > 0 }?.minus(walk)
        val missed = firstLeave != null && firstLeave < 0
        val focusSecond = missed && b.status == APPROACHING
        val pending = if (missed && !focusSecond && b.effectiveMinutes == null) a.leaveTime else null
        return BusViewState(a, b, missed, focusSecond,
            if (focusSecond) b.effectiveMinutes?.minus(walk) else firstLeave, pending)
    }
}
