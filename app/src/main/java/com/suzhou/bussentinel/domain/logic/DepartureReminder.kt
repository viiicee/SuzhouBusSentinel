package com.suzhou.bussentinel.domain.logic

import com.suzhou.bussentinel.data.local.RuntimeSnapshotEntity
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.domain.model.BusArrival
import com.suzhou.bussentinel.domain.model.BusArrivalStatus.*
import com.suzhou.bussentinel.domain.model.BusViewState
import com.suzhou.bussentinel.domain.model.departureEnabled
import java.time.Instant
import java.time.ZoneId

enum class DepartureTarget { FIRST, SECOND, ORIGIN }

data class DepartureDecision(
    val firstSent: Boolean = false,
    val secondSent: Boolean = false,
    val target: DepartureTarget? = null,
)

/**
 * Leave-now reminders are independent of the earlier minutes/stops threshold.
 * The feed has no vehicle IDs. Track both positions and promote the second mark
 * when the first vehicle passes, even across service or process restarts.
 */
object DepartureReminder {
    fun evaluate(
        rule: SubscriptionEntity, history: RuntimeSnapshotEntity, state: BusViewState,
        now: Long, allowed: Boolean, startStation: String = ""
    ): DepartureDecision {
        if (!history.isMonitoring || !rule.departureEnabled) return DepartureDecision()
        val old = BusStateEvaluator.restore(history, rule.walkMinutes)
        val first = state.first
        val second = state.second
        // leaveTime describes the route's origin. Never treat it as an ETA for
        // another stop. At the origin some routes never publish an approaching bus.
        if (first.status == WAITING_DEPARTURE || first.status == NOT_STARTED) {
            val slot = BusStateEvaluator.time(first.leaveTime)
            if (slot == null || startStation.isBlank() || startStation.trim() != rule.stationName.trim()) {
                return DepartureDecision()
            }
            val same = history.departureNotifiedFirst &&
                (old.first.status == WAITING_DEPARTURE || old.first.status == NOT_STARTED) &&
                BusStateEvaluator.time(history.leaveTimeText) == slot
            val local = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault())
            val departure = local.toLocalDate().atTime(slot).atZone(local.zone)
            val due = departure.minusMinutes(rule.walkMinutes.toLong()).toInstant().toEpochMilli()
            val fire = allowed && !same && now - due in 0L until 60_000L
            return DepartureDecision(firstSent = same || fire,
                target = if (fire) DepartureTarget.ORIGIN else null)
        }
        val shifted = changed(old.first, first)
        val previousFirst = if (shifted) old.second else old.first
        val newSecond = shifted || changed(old.second, second)
        val firstSent = when {
            !first.inService -> false
            shifted -> history.departureNotifiedSecond && !changed(old.second, first)
            else -> history.departureNotifiedFirst
        }
        val secondSent = second.inService && !newSecond && history.departureNotifiedSecond
        val recent = history.lastSuccessEpochMs > 0 && now - history.lastSuccessEpochMs in 0L..90_000L
        fun due(bus: BusArrival, previous: BusArrival?): Boolean {
            if (bus.status != APPROACHING) return false
            val eta = bus.minutes ?: return false
            if (eta == rule.walkMinutes) return true
            // An ETA can skip the exact minute. Never tell a new subscriber to
            // leave for an already missed bus or send an old alert after an outage.
            return recent && eta in 1 until rule.walkMinutes &&
                previous?.status == APPROACHING && (previous.minutes ?: 0) > rule.walkMinutes
        }
        val target = when {
            !allowed -> null
            state.focusSecond && !secondSent && due(second, old.second.takeUnless { newSecond }) ->
                DepartureTarget.SECOND
            !firstSent && due(first, previousFirst) -> DepartureTarget.FIRST
            else -> null
        }
        return DepartureDecision(firstSent || target == DepartureTarget.FIRST,
            secondSent || target == DepartureTarget.SECOND, target)
    }

    private val BusArrival.inService: Boolean get() =
        status == APPROACHING || status == AT_STATION || status == ARRIVING_SOON || status == NO_DATA

    private fun changed(before: BusArrival, after: BusArrival): Boolean {
        if (after.status != APPROACHING) return false
        if (before.status == AT_STATION || before.status == ARRIVING_SOON) return true
        if (before.status != APPROACHING) return false
        val farther = before.stations != null && after.stations != null &&
            after.stations.toLong() >= before.stations + 2L
        val later = before.minutes != null && after.minutes != null &&
            after.minutes.toLong() >= before.minutes + 4L &&
            (after.stations == null || before.stations == null || after.stations > before.stations)
        return farther || later
    }
}
