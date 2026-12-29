package com.suzhou.bussentinel.domain.logic

import com.suzhou.bussentinel.data.api.RouteDto
import com.suzhou.bussentinel.data.local.RuntimeSnapshotEntity
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.domain.model.compactRouteName
import com.suzhou.bussentinel.domain.model.routeTitle
import org.junit.Assert.*
import org.junit.Test

class PolicyTest {
    private val valid = SubscriptionEntity(id = 1, name = "早高峰上班", stationId = "st", stationName = "站", routeId = "r",
        routeName = "1路", segmentId = "a")
    private fun validate(other: SubscriptionEntity) = SubscriptionRules.validate(other, listOf(valid))
    @Test fun overlapOnlyOnSharedDayAndEnabledWindow() {
        val new = valid.copy(id = 2)
        assertEquals("与「早高峰上班」的时间段重叠，请调整时间或关闭其中一条", validate(new))
        assertNull(validate(valid))
        assertNull(validate(new.copy(isEnabled = false)))
        assertNull(validate(new.copy(repeatDaysBitmask = 64)))
        assertNull(validate(new.copy(startTimeMinute = 510, endTimeMinute = 690)))
        assertNotNull(validate(new.copy(startTimeMinute = 509, endTimeMinute = 530)))
    }

    @Test fun allFieldLimitsAreEnforced() {
        listOf(valid.copy(name = " "), valid.copy(name = "一".repeat(17)),
            valid.copy(stationId = ""), valid.copy(routeName = ""), valid.copy(segmentId = ""),
            valid.copy(startTimeMinute = -1), valid.copy(endTimeMinute = 1440),
            valid.copy(startTimeMinute = 510), valid.copy(endTimeMinute = 651),
            valid.copy(repeatDaysBitmask = 0), valid.copy(repeatDaysBitmask = 128),
            valid.copy(walkMinutes = 31), valid.copy(alertThreshold = 0), valid.copy(alertThreshold = 31),
            valid.copy(alertType = "BY_STATIONS", alertThreshold = 11), valid.copy(alertType = "bad")
        ).forEach { assertNotNull(validate(it)) }
        assertNull(validate(valid.copy(name = "一".repeat(16), walkMinutes = 30, alertThreshold = 30)))
        assertNull(validate(valid.copy(startTimeMinute = 0, endTimeMinute = 180, repeatDaysBitmask = 127)))
    }

    @Test fun staleAfterThirdFailurePreservesValuesRecovers() {
        val route = RouteDto(nearbyForecastStation = 3, predictArriveTime = 6,
            nearbyForecastStation2 = 7, nearbyForecastDistance2 = 3100, predictArriveTime2 = 14)
        val current = Polling.success(RuntimeSnapshotEntity(isMonitoring = true), valid, route, 33).row
        val first = Polling.failure(current).row
        val second = Polling.failure(first).row
        val stale = Polling.failure(second).row
        assertFalse(first.isStale)
        assertFalse(second.isStale)
        assertTrue(stale.isStale)
        assertEquals(30000L, Polling.intervalMs(stale, true))
        assertEquals(33L, stale.lastSuccessEpochMs)
        assertEquals(3100, stale.bus2DistanceMeters)
        assertEquals(1, BusStateEvaluator.restore(stale, 5).leaveIn)
        val updated = Polling.success(stale, valid, route, 44)
        assertFalse(updated.alert)
        assertFalse(updated.row.isStale)
        assertEquals(0, updated.row.consecutiveFailures)
    }

    @Test fun compactTitleRetainsBranchAndDeduplicatesDirection() {
        val route = valid.copy(routeName = "1006（星港街东首末站=>星港街东首末站）", endStation = "星港街东首末站")
        assertEquals("1006路 · 站 → 星港街东首末站", route.routeTitle)
        assertEquals("1006路", compactRouteName(" 1006路 (A→B) "))
        assertEquals("1006路", compactRouteName("1006"))
        assertEquals("2路（区间）", compactRouteName("2路（区间）"))
        assertEquals("快线1号", compactRouteName("快线1号"))
    }

    @Test fun blockedOrPreviewNotificationsDoNotConsumeTheFirstEligibleAlert() {
        val bus = RouteDto(nearbyForecastStation = 3, predictArriveTime = 6)
        val preview = Polling.success(RuntimeSnapshotEntity(), valid, bus, 100)
        assertFalse(preview.alert)
        assertFalse(preview.row.alertedForCurrentBus)
        val blocked = Polling.success(preview.row.copy(isMonitoring = true), valid, bus, 200, alertsAllowed = false)
        assertFalse(blocked.alert)
        assertFalse(blocked.row.alertedForCurrentBus)
        val first = Polling.success(blocked.row, valid, bus, 300)
        assertTrue(first.alert)
        val revoked = Polling.success(first.row, valid, bus, 400, alertsAllowed = false)
        assertFalse(Polling.success(revoked.row, valid, bus, 500).alert)
    }

    @Test fun intervalsFollowDisplayAndProximity() {
        val row = RuntimeSnapshotEntity()
        assertEquals(15_000L, Polling.intervalMs(row, true))
        assertEquals(30_000L, Polling.intervalMs(row.copy(bus1Stations = -1), false))
        assertEquals(15_000L, Polling.intervalMs(row.copy(bus1Stations = 0), false))
        assertEquals(15_000L, Polling.intervalMs(row.copy(bus1Stations = 3), false))
        assertEquals(30_000L, Polling.intervalMs(row.copy(bus1Stations = 4), false))
    }
}
