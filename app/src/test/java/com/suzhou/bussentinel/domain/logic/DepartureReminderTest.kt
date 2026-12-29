package com.suzhou.bussentinel.domain.logic

import com.suzhou.bussentinel.data.api.RouteDto
import com.suzhou.bussentinel.data.local.RuntimeSnapshotEntity
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.domain.logic.DepartureTarget.*
import com.suzhou.bussentinel.domain.model.ReminderMode
import com.suzhou.bussentinel.overlay.IslandContent
import org.junit.Assert.*
import org.junit.Test

class DepartureReminderTest {
    private val rule = SubscriptionEntity(id = 7, walkMinutes = 5, alertThreshold = 8)
    private val start = RuntimeSnapshotEntity(isMonitoring = true, subscriptionId = 7)
    private fun step(
        prior: RuntimeSnapshotEntity, eta: Int?, stops: Int? = 3, next: Int? = null,
        nextStops: Int? = if (next == null) null else 7, config: SubscriptionEntity = rule,
        allowed: Boolean = true, stepMs: Long = 15_000L
    ) = Polling.success(prior, config, RouteDto(nearbyForecastStation = stops, predictArriveTime = eta,
        nearbyForecastStation2 = nextStops, predictArriveTime2 = next),
        prior.lastSuccessEpochMs + stepMs, departuresAllowed = allowed)

    @Test fun separatePreparationAndDepartureOnlyOnceEvenAfterRestore() {
        var row = start
        val events = mutableListOf<String>()
        listOf(12, 8, 7, 6, 5, 5, 4, 5, 6, 5, 3, 2, 1).forEach { eta ->
            val result = step(row, eta)
            if (result.alert) events += "prepare:$eta"
            if (result.departure != null) events += "${result.departure}:$eta"
            row = result.row.copy()
        }
        assertEquals(listOf("prepare:8", "FIRST:5"), events)
        assertTrue(row.departureNotifiedFirst)
    }

    @Test fun skippedMinuteIsCaughtButStartingLateDoesNotProduceAFalseLeaveNow() {
        assertEquals(FIRST, step(step(start, 6).row, 4).departure)
        assertNull(step(start, 4).departure)
        assertNull(step(step(start, 6).row, 4, stepMs = 120_000).departure)
        assertNull(step(step(start, 6).row, 0, 0).departure)
        assertNull(step(step(start, 6).row, null).departure)
    }

    @Test fun secondBusCanBeDueWhileTheIslandStillShowsFirst() {
        val early = step(start, 3, 2, 6, 5)
        val due = step(early.row, 2, 1, 5, 4)
        assertEquals(SECOND, due.departure)
        assertEquals("2分", IslandContent.create(rule, due.row).eta)
        val stopped = step(due.row, 0, 0, 5, 4)
        assertNull(stopped.departure)
        assertEquals("已进站", IslandContent.create(rule, stopped.row).eta)
        val moved = step(stopped.row, 5, 4, 18, 11)
        assertNull(moved.departure)
        assertTrue(moved.row.departureNotifiedFirst)
        assertFalse(moved.row.departureNotifiedSecond)
        assertNull(step(moved.row, 5, 4, 18, 11).departure)
    }

    @Test fun newBusAfterWaitingOrRotationGetsItsOwnDeparture() {
        val first = step(start, 5)
        val waiting = step(first.row, -1, -1)
        assertFalse(waiting.row.departureNotifiedFirst)
        assertEquals(FIRST, step(waiting.row, 5).departure)
        val last = step(first.row, 1, 1, 7, 5)
        val later = step(last.row, 7, 5, 20, 14)
        assertEquals(FIRST, step(later.row, 5, 4).departure)
    }

    @Test fun blockedChannelAndNetworkRetryNeverDuplicateOrConsumeReminder() {
        val blocked = step(start, 5, allowed = false)
        assertTrue(blocked.alert)
        assertFalse(blocked.row.departureNotifiedFirst)
        val permitted = step(blocked.row, 5)
        assertEquals(FIRST, permitted.departure)
        val failed = Polling.failure(permitted.row)
        assertNull(failed.departure)
        val missing = step(failed.row, null, null)
        assertNull(step(missing.row, 5).departure)
        assertNull(step(step(permitted.row, 5, allowed = false).row, 5).departure)
    }

    @Test fun offWalkingDisabledPreviewAndNonRunningStatesStaySilent() {
        assertFalse(SubscriptionEntity(alertType = "OFF").departureReminder)
        assertNull(step(start, 5, config = rule.copy(departureReminder = false)).departure)
        assertNull(step(start, 0, config = rule.copy(walkMinutes = 0)).departure)
        assertNull(step(start.copy(isMonitoring = false), 5).departure)
        for (stops in listOf(null, -1, 0)) assertNull(step(start, 5, stops).departure)
    }

    @Test fun departureOnlyIsIndependentOfThresholdAndMode() {
        for (mode in ReminderMode.entries) {
            val result = step(start, 5, config = rule.copy(alertType = "OFF", reminderMode = mode))
            assertFalse(result.alert)
            assertEquals(FIRST, result.departure)
        }
    }

    @Test fun stationThresholdAndLeaveTimeCanBeReachedTogether() {
        val result = step(start, 5, config = rule.copy(alertType = "BY_STATIONS", alertThreshold = 3))
        assertTrue(result.alert)
        assertEquals(FIRST, result.departure)
        val followUp = step(result.row, 5)
        assertFalse(followUp.alert)
        assertNull(followUp.departure)
    }

    @Test fun whenFirstIsGoneAnUnalertedSecondBusCanStillCrossTheBoundary() {
        val before = step(start, 0, 0, 6, 4)
        val result = step(before.row, 4, 3, 19, 10)
        assertEquals(FIRST, result.departure)
    }
}
