package com.suzhou.bussentinel

import android.app.job.JobScheduler
import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.suzhou.bussentinel.data.local.*
import com.suzhou.bussentinel.scheduler.*
import java.time.ZonedDateTime
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DailyPlanTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val app = context.graph
    private val repo = app.repository
    private val dao = app.dao
    private val now get() = ZonedDateTime.now()
    private val today get() = now.toLocalDate().toString()
    private val minute get() = now.hour * 60 + now.minute

    private fun startJob() = context.getSystemService(JobScheduler::class.java).allPendingJobs.singleOrNull {
        it.service.className == MonitorJobService::class.java.name &&
            it.extras.getInt(MonitorScheduler.KIND) == MonitorScheduler.START
    }?.extras

    private fun runIsolated(offset: Int = 0, test: suspend (SubscriptionEntity) -> Unit) = runBlocking<Unit> {
        check(Build.HARDWARE in listOf("ranchu", "goldfish"))
        val previous = dao.runtime()
        val prefs = app.prefs.data.first()
        check(previous?.isMonitoring != true && prefs.foregroundEnabled)
        check(minute + offset < 1427) { "在当天非跨午夜时段运行" }
        val start = minute + offset
        val rule = SubscriptionEntity(name = "今日计划验收", stationId = "sample", stationName = "上车站",
            routeId = "2", routeName = "2路", segmentId = "2-a", repeatDaysBitmask = 127,
            skipCnHolidays = false, startTimeMinute = start, endTimeMinute = start + 10, alertType = "OFF")
        val id = dao.upsert(rule)
        try {
            test(rule.copy(id = id))
        } finally {
            repo.delete(id)
            withTimeout(8_000) { while (app.runningMonitorToken != null) delay(60) }
            if (!app.prefs.data.first().foregroundEnabled) repo.setForegroundEnabled(true)
            app.prefs.hideUntil(prefs.hiddenUntil)
            dao.write(previous ?: RuntimeSnapshotEntity())
            app.updateWidgets()
        }
    }

    @Test fun earlyTemporaryStopPreservesTodayJobAndUndoRepairsOldVersionDismissal() = runIsolated(8) { rule ->
        val id = rule.id
        val due = requireNotNull(app.calculator.next(rule, now)).toInstant().toEpochMilli()
        repo.rescheduleAll()
        assertEquals(due, startJob()?.getLong(MonitorScheduler.DUE))
        val temporary = requireNotNull(repo.begin(id, true))
        assertTrue(repo.stopByUser(id, temporary.token))
        assertFalse(dao.snoozes().any { it.subscriptionId == id })
        assertNull(repo.restore())
        assertEquals(due, startJob()?.getLong(MonitorScheduler.DUE))
        // Simulate an in-place upgrade from a version that incorrectly dismissed the entire day.
        dao.snooze(SnoozedDate(id, today))
        repo.rescheduleAll()
        assertTrue(requireNotNull(startJob()).getLong(MonitorScheduler.DUE) > due)
        val another = requireNotNull(repo.begin(id, true))
        repo.stopByUser(id, another.token)
        assertTrue(dao.snoozes().any { it.subscriptionId == id && it.date == today })
        assertTrue(repo.restoreToday(id))
        assertFalse(repo.restoreToday(id))
        assertNull(repo.resumeOnOpen())
        assertEquals(due, startJob()?.getLong(MonitorScheduler.DUE))
        assertEquals(rule, dao.get(id))
    }

    @Test fun scheduleOnlyDismissesTodayAndUndoResumesToItsOriginalDeadline() = runIsolated { rule ->
        val session = requireNotNull(repo.resumeOnOpen())
        assertFalse(session.snapshot.isTemporaryMode)
        assertTrue(repo.stopByUser(rule.id, session.token))
        assertTrue(dao.snoozes().any { it.subscriptionId == rule.id && it.date == today })
        assertNull(repo.resumeOnOpen())
        assertTrue(repo.restoreToday(rule.id))
        val resumed = requireNotNull(repo.resumeOnOpen())
        assertFalse(resumed.snapshot.isTemporaryMode)
        assertNotEquals(session.token, resumed.token)
        assertEquals(session.snapshot.monitorEndEpochMs, resumed.snapshot.monitorEndEpochMs)
        assertFalse(repo.stopByUser(rule.id, session.token))
        assertEquals(resumed.token, repo.restore()?.token)
        assertFalse(dao.snoozes().any { it.subscriptionId == rule.id })
    }

    @Test fun undoDoesNotEnableDisabledRulesOrGlobalServiceOrTouchAnotherDate() = runIsolated { rule ->
        val id = rule.id
        val old = SnoozedDate(id, now.minusDays(1).toLocalDate().toString())
        dao.snooze(old)
        assertFalse(repo.restoreToday(id))
        assertTrue(dao.snoozes().contains(old))
        repo.setForegroundEnabled(false)
        dao.snooze(SnoozedDate(id, today))
        assertTrue(repo.restoreToday(id))
        assertFalse(app.prefs.data.first().foregroundEnabled)
        assertNull(repo.resumeOnOpen())
        assertNull(startJob())
        dao.upsert(rule.copy(isEnabled = false))
        repo.setForegroundEnabled(true)
        dao.snooze(SnoozedDate(id, today))
        assertTrue(repo.restoreToday(id))
        assertEquals(false, dao.get(id)?.isEnabled)
        assertNull(repo.resumeOnOpen())
        assertFalse(repo.restoreToday(-1))
    }

    @Test fun expiredAndAutomaticStopsNeverCreateDismissals() = runIsolated { rule ->
        val regular = requireNotNull(repo.resumeOnOpen())
        val expired = regular.snapshot.copy(monitorEndEpochMs = System.currentTimeMillis() - 1)
        dao.write(expired)
        assertTrue(repo.stopByUser(rule.id, regular.token))
        assertFalse(dao.snoozes().any { it.subscriptionId == rule.id })
        val temporary = requireNotNull(repo.begin(rule.id, true))
        val due = System.currentTimeMillis() - 1
        dao.write(temporary.snapshot.copy(monitorEndEpochMs = due))
        assertFalse(repo.finish(rule.id, due = due - 1))
        assertTrue(repo.finish(rule.id, due = due))
        assertFalse(dao.snoozes().any { it.subscriptionId == rule.id })
        val scheduled = requireNotNull(repo.resumeOnOpen())
        assertFalse(scheduled.snapshot.isTemporaryMode)
        assertEquals(regular.snapshot.monitorEndEpochMs, scheduled.snapshot.monitorEndEpochMs)
    }

    @Test fun sameRouteHandoffRetainsAlertsAndDisarmsTheStaleNotification() = runIsolated { rule ->
        val id = rule.id
        val manual = requireNotNull(repo.begin(id, true))
        val snapshot = manual.snapshot.copy(departureNotifiedFirst = true, alertedForCurrentBus = true)
        dao.write(snapshot)
        val before = app.notifications.ongoing(rule, snapshot).actions.last()
        assertEquals("结束临时", before.title)
        assertTrue(repo.onScheduledStart(id))
        val next = requireNotNull(repo.begin(id, false))
        assertFalse(next.snapshot.isTemporaryMode)
        assertEquals(app.calculator.activeEnd(rule, now), next.snapshot.monitorEndEpochMs)
        assertNotEquals(manual.token, next.token)
        assertTrue(next.snapshot.departureNotifiedFirst && next.snapshot.alertedForCurrentBus)
        val after = app.notifications.ongoing(rule, next.snapshot).actions.last()
        assertNotEquals(before.actionIntent, after.actionIntent)
        before.actionIntent.send()
        delay(800)
        assertEquals(next.token, repo.restore()?.token)
        after.actionIntent.send()
        withTimeout(6_000) { dao.observeRuntime().filterNotNull().first { !it.isMonitoring } }
        assertTrue(dao.snoozes().any { it.subscriptionId == id && it.date == today })
    }

    @Test fun anotherTemporaryRouteDefersOnlyUntilItEnds() = runIsolated { rule ->
        val other = dao.upsert(rule.copy(id = 0, name = "临时旁路", isEnabled = false))
        try {
            val current = requireNotNull(repo.begin(other, true))
            assertTrue(repo.onScheduledStart(rule.id))
            assertEquals(current.token, repo.begin(rule.id, false)?.token)
            assertTrue(repo.stopByUser(other, current.token))
            val pending = requireNotNull(startJob())
            assertEquals(rule.id, pending.getLong(MonitorActionReceiver.ID))
            assertTrue(pending.getLong(MonitorScheduler.DUE) <= System.currentTimeMillis() + 3_000)
            val resumed = requireNotNull(repo.resumeOnOpen())
            assertEquals(rule.id, resumed.rule.id)
            assertFalse(resumed.snapshot.isTemporaryMode)
        } finally { repo.delete(other) }
    }
}
