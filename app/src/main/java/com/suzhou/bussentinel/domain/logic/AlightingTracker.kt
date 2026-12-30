package com.suzhou.bussentinel.domain.logic

import com.suzhou.bussentinel.data.api.RealtimeBusDto

data class AlightingSession(
    val routeName: String,
    val segmentId: String,
    val busNo: String,
    val busName: String,
    val targetStationId: String,
    val targetStationName: String,
    val targetStationSort: Int,
    val leadStations: Int = 1,
    val lastStationName: String? = null,
    val lastStationNo: Int? = null,
    val remainingStations: Int? = null,
    val alerted: Boolean = false,
    val arrived: Boolean = false,
    val updateFailed: Boolean = false,
)

data class AlightingEvaluation(
    val session: AlightingSession,
    val shouldAlertNow: Boolean,
    val shouldAutoStop: Boolean,
)

/**
 * Pure state machine for zero-GPS alighting reminders.
 * Tracks a single boarded bus by [AlightingSession.busNo] using real-time segment GPS data
 * and triggers a one-shot alert when remaining stops <= [AlightingSession.leadStations].
 */
object AlightingEvaluator {
    fun evaluate(current: AlightingSession, buses: List<RealtimeBusDto>): AlightingEvaluation {
        val bus = buses.firstOrNull {
            it.busNo.equals(current.busNo, ignoreCase = true) ||
                (current.busName.isNotBlank() && it.busName.equals(current.busName, ignoreCase = true))
        } ?: return AlightingEvaluation(current.copy(updateFailed = false), shouldAlertNow = false, shouldAutoStop = false)

        val currentNo = bus.arriveStationNo
        if (currentNo == null) {
            return AlightingEvaluation(
                current.copy(lastStationName = bus.arriveStationName ?: current.lastStationName, updateFailed = false),
                shouldAlertNow = false,
                shouldAutoStop = false,
            )
        }

        val remaining = (current.targetStationSort - currentNo).coerceAtLeast(0)
        val passed = currentNo > current.targetStationSort
        val reached = currentNo >= current.targetStationSort
        val trigger = !current.alerted && remaining <= current.leadStations

        val updated = current.copy(
            lastStationName = bus.arriveStationName?.takeIf { it.isNotBlank() } ?: current.lastStationName,
            lastStationNo = currentNo,
            remainingStations = remaining,
            alerted = current.alerted || trigger,
            arrived = reached,
            updateFailed = false,
        )
        return AlightingEvaluation(
            session = updated,
            shouldAlertNow = trigger,
            shouldAutoStop = passed,
        )
    }
}
