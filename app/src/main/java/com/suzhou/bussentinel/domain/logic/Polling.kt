package com.suzhou.bussentinel.domain.logic

import com.suzhou.bussentinel.data.api.BusApi
import com.suzhou.bussentinel.data.api.BusJson
import com.suzhou.bussentinel.data.api.BusResponseException
import com.suzhou.bussentinel.data.api.RouteDto
import com.suzhou.bussentinel.data.local.RuntimeSnapshotEntity
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import java.time.Instant
import java.time.ZoneId

object Polling {
    data class Result(
        val row: RuntimeSnapshotEntity, val alert: Boolean = false,
        val departure: DepartureTarget? = null
    )

    fun intervalMs(row: RuntimeSnapshotEntity, interactive: Boolean): Long {
        val near = row.bus1Stations?.let { it in 0..3 } == true
        val base = if (interactive || near) 15_000L else 30_000L
        if (row.consecutiveFailures == 0) return base
        val retry = (7_500L shl (row.consecutiveFailures - 1).coerceIn(0, 2)).coerceAtMost(30_000)
        return maxOf(retry, base)
    }

    suspend fun query(api: BusApi, rule: SubscriptionEntity): RouteDto {
        val routes = api.routes(rule.stationId, rule.stationLng, rule.stationLat, rule.segmentId)
        if (routes.isEmpty()) return RouteDto()
        return BusJson.match(routes, rule.segmentId, rule.routeId)
            ?: throw BusResponseException("未找到所选方向，请重新选择线路")
    }

    fun success(
        previous: RuntimeSnapshotEntity, rule: SubscriptionEntity, route: RouteDto, now: Long,
        alertsAllowed: Boolean = true, departuresAllowed: Boolean = alertsAllowed
    ): Result {
        val state = BusStateEvaluator.evaluate(route, rule.walkMinutes,
            Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalTime())
        val decision = if (previous.isMonitoring) AlertDeduplicator.evaluate(
            if (alertsAllowed) rule else rule.copy(alertType = "OFF"), state.first, previous)
            else AlertDecision(false, false)
        val departure = DepartureReminder.evaluate(rule, previous, state, now, departuresAllowed, route.startStation)
        return Result(previous.copy(
            subscriptionId = rule.id,
            bus1Status = state.first.status.name,
            bus1Minutes = state.first.minutes,
            bus1Stations = state.first.stations,
            bus1DistanceMeters = state.first.distanceMeters,
            bus2Status = state.second.status.name,
            bus2Minutes = state.second.minutes,
            bus2Stations = state.second.stations,
            bus2DistanceMeters = state.second.distanceMeters,
            leaveTimeText = state.first.leaveTime,
            routeStartTime = route.startTime,
            routeEndTime = route.endTime,
            isStale = false, consecutiveFailures = 0, lastSuccessEpochMs = now,
            alertedForCurrentBus = decision.alerted,
            lastAlertedMinutes = decision.minutes,
            lastAlertedStations = decision.stations,
            departureNotifiedFirst = departure.firstSent,
            departureNotifiedSecond = departure.secondSent
        ), decision.fire, departure.target)
    }

    fun failure(previous: RuntimeSnapshotEntity): Result {
        val failures = (previous.consecutiveFailures + 1).coerceAtMost(1000)
        return Result(previous.copy(consecutiveFailures = failures, isStale = failures >= 3))
    }
}
