package com.suzhou.bussentinel.domain.logic

import com.suzhou.bussentinel.data.local.RuntimeSnapshotEntity
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.domain.model.BusArrival
import com.suzhou.bussentinel.domain.model.BusArrivalStatus.*

data class AlertDecision(
    val fire: Boolean,
    val alerted: Boolean,
    val minutes: Int? = null,
    val stations: Int? = null,
)

object AlertDeduplicator {
    fun evaluate(rule: SubscriptionEntity, bus: BusArrival, history: RuntimeSnapshotEntity): AlertDecision {
        val minutes = bus.effectiveMinutes
        val stations = bus.stations
        val previousTime = history.lastAlertedMinutes
        val previousStops = history.lastAlertedStations
        if (history.alertedForCurrentBus) {
            val reset = bus.status == NO_DATA || bus.status == WAITING_DEPARTURE ||
                (minutes != null && previousTime != null && minutes.toLong() >= previousTime + 4L) ||
                (stations != null && previousStops != null && stations.toLong() >= previousStops + 2L)
            if (reset) return AlertDecision(false, false)
            return AlertDecision(false, true, listOfNotNull(minutes, previousTime).minOrNull(), previousStops)
        }
        val hit = minutes != null && when (rule.alertType) {
            "BY_MINUTES" -> minutes <= rule.alertThreshold
            "BY_STATIONS" -> stations != null && stations in 0..rule.alertThreshold
            else -> false
        }
        return if (hit) AlertDecision(true, true, minutes, stations) else AlertDecision(false, false)
    }
}
