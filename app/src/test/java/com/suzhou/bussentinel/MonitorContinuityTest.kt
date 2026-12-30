package com.suzhou.bussentinel

import com.suzhou.bussentinel.data.local.RuntimeSnapshotEntity
import com.suzhou.bussentinel.domain.logic.MonitorContinuity
import org.junit.Assert.*
import org.junit.Test

class MonitorContinuityTest {
    private val now = 1_800_000_000_000L
    private val token = now - 10 * 60_000L
    private val row = RuntimeSnapshotEntity(isMonitoring = true, isTemporaryMode = true,
        subscriptionId = 16, sessionStartEpochMs = token, monitorEndEpochMs = token + 30 * 60_000L,
        alertedForCurrentBus = true, departureNotifiedFirst = true)

    private fun eligible(
        state: RuntimeSnapshotEntity? = row, id: Long = 16, key: Long = token, time: Long = now,
        enabled: Boolean = true, running: Long? = null,
    ) = MonitorContinuity.canResume(state, id, key, time, enabled, running)

    @Test fun sessionChecksAreLimitedToTheOriginalTimeWindow() {
        assertEquals(now + 20_000L, MonitorContinuity.checkAt(row, now, leaving = true))
        assertEquals(now + 60_000L, MonitorContinuity.checkAt(row, now))
        val end = row.monitorEndEpochMs
        assertEquals(end - 40_000L, MonitorContinuity.checkAt(row, end - 60_000))
        assertNull(MonitorContinuity.checkAt(row, end - 20_000, leaving = true))
        assertTrue(eligible(time = end - 1))
        assertFalse(eligible(time = end))
        assertFalse(eligible(time = end + 1))
        assertEquals(20 * 60_000L, end - now)
    }

    @Test fun aShortScheduledWindowStillGetsOneCheckBeforeTheEnd() {
        val short = row.copy(isTemporaryMode = false, monitorEndEpochMs = now + 50_000L)
        assertEquals(now + 20_000L, MonitorContinuity.checkAt(short, now))
        assertNull(MonitorContinuity.checkAt(short, now + 30_000L))
    }

    @Test fun bothTemporaryAndScheduledCommutesCanReturnAfterProcessLoss() {
        assertTrue(eligible())
        assertTrue(eligible(row.copy(isTemporaryMode = false)))
        assertTrue(eligible(row.copy(isStale = true, consecutiveFailures = 5)))
    }

    @Test fun duplicateStartsAreRejectedEvenWhileSwitchingToAnotherSession() {
        assertFalse(eligible(running = token))
        assertFalse(eligible(running = token + 1))
        assertFalse(eligible(id = 17))
        assertFalse(eligible(key = token - 1))
        assertFalse(eligible(row.copy(sessionStartEpochMs = token + 1)))
    }

    @Test fun explicitStopAndDisabledServiceWinOverPendingCallbacks() {
        assertFalse(eligible(enabled = false))
        assertFalse(eligible(state = null))
        assertFalse(eligible(row.copy(isMonitoring = false)))
        assertFalse(eligible(RuntimeSnapshotEntity(subscriptionId = 16, previewUntilEpochMs = now + 60_000)))
    }

    @Test fun invalidOrIdleSnapshotsCannotScheduleOrRestore() {
        for (invalid in listOf(null, row.copy(isMonitoring = false), row.copy(subscriptionId = null),
            row.copy(subscriptionId = 0), row.copy(sessionStartEpochMs = 0), row.copy(monitorEndEpochMs = now))) {
            assertNull(MonitorContinuity.checkAt(invalid, now))
            assertNull(MonitorContinuity.checkAt(invalid, now, leaving = true))
            assertFalse(eligible(invalid, id = invalid?.subscriptionId ?: 0, key = invalid?.sessionStartEpochMs ?: 0))
        }
    }
}
