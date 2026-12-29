package com.suzhou.bussentinel.domain.logic

import com.suzhou.bussentinel.data.api.RouteDto
import com.suzhou.bussentinel.data.local.RuntimeSnapshotEntity
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import org.junit.Assert.*
import org.junit.Test

class AlertDeduplicatorTest {
    private val rule = SubscriptionEntity(id = 1)
    private val initial = RuntimeSnapshotEntity(isMonitoring = true)
    private fun step(previous: RuntimeSnapshotEntity, minutes: Int?, stops: Int? = 3, config: SubscriptionEntity = rule) =
        Polling.success(previous, config, RouteDto(nearbyForecastStation = stops, predictArriveTime = minutes), 1)

    @Test fun exactSequenceAndClosestTime() {
        var row = initial
        val fire = listOf(false, true, false, false, false, false, true)
        val tracked = listOf(null, 8, 7, 5, 1, null, 8)
        listOf(10, 8, 7, 5, 1, 12, 8).forEachIndexed { index, minutes ->
            val result = step(row, minutes)
            row = result.row
            assertEquals("at $minutes", fire[index], result.alert)
            assertEquals(tracked[index], row.lastAlertedMinutes)
            assertEquals(tracked[index] != null, row.alertedForCurrentBus)
        }
    }

    @Test fun stationThresholdAndTwoStopJump() {
        val config = rule.copy(alertType = "BY_STATIONS", alertThreshold = 3)
        assertFalse(step(initial, 1, 4, config).alert)
        val first = step(initial, 12, 3, config)
        assertTrue(first.alert)
        assertTrue(step(first.row, 12, 4, config).row.alertedForCurrentBus)
        assertFalse(step(first.row, 12, 5, config).row.alertedForCurrentBus)
    }

    @Test fun missingAndWaitingResetButNetworkFailureDoesNot() {
        val alerted = step(initial, 8).row
        assertFalse(step(alerted, 0, -1).row.alertedForCurrentBus)
        assertFalse(step(alerted, 0, null).row.alertedForCurrentBus)
        assertTrue(Polling.failure(alerted).row.alertedForCurrentBus)
    }

    @Test fun arrivingTreatedAsZeroOffNeverAlerts() {
        assertTrue(step(initial, 50, 0).alert)
        assertTrue(step(initial, 0, 0).alert)
        assertFalse(step(initial, 0, 0, rule.copy(alertType = "OFF")).alert)
        assertFalse(step(initial, 0, -1).alert)
        assertFalse(step(initial.copy(isMonitoring = false), 1).alert)
    }

    @Test fun resetTracksSmallestMinuteAndExactFourMinuteChange() {
        val close = step(step(initial, 8).row, 1).row
        assertTrue(step(close, 4).row.alertedForCurrentBus)
        val reset = step(close, 5)
        assertFalse(reset.alert)
        assertFalse(reset.row.alertedForCurrentBus)
        assertTrue(step(reset.row, 4).alert)
    }
}
