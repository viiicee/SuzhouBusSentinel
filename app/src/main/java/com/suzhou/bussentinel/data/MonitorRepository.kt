package com.suzhou.bussentinel.data

import androidx.room.withTransaction
import com.suzhou.bussentinel.AppContainer
import com.suzhou.bussentinel.data.local.*
import com.suzhou.bussentinel.domain.logic.MonitorContinuity
import com.suzhou.bussentinel.domain.logic.Polling
import com.suzhou.bussentinel.domain.logic.SubscriptionRules
import java.time.LocalDate
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class Session(val rule: SubscriptionEntity, val snapshot: RuntimeSnapshotEntity) {
    val token get() = snapshot.sessionStartEpochMs
}

/** Serializes edits, session changes and scheduled work. Never hold the lock across a network call. */
class MonitorRepository(private val app: AppContainer) {
    private val lock = Mutex()
    private val dao get() = app.dao
    private val scheduler get() = app.scheduler
    private suspend fun snooze(id: Long) = dao.snoozes().firstOrNull { it.subscriptionId == id }?.date

    private suspend fun foregroundEnabled() = app.prefs.data.first().foregroundEnabled

    suspend fun setForegroundEnabled(enabled: Boolean) = lock.withLock {
        app.prefs.foregroundEnabled(enabled)
        if (!enabled) app.notifications.clearBlocked()
        rescheduleLocked(recoverWindow = enabled)
    }

    suspend fun mayResume(id: Long, token: Long, afterLeaving: Boolean = false): Boolean = lock.withLock {
        val row = dao.runtime() ?: return@withLock false
        val now = System.currentTimeMillis()
        val running = app.runningMonitorToken
        val enabled = foregroundEnabled()
        // Screen-off polling can take 30 s. If the 20 s UI check arrived first,
        // restore the normal one-shot job until the next poll renews it.
        if (afterLeaving && enabled && running == token && MonitorContinuity.matches(row, id, token, now)) {
            scheduler.checkContinuity(row)
        }
        MonitorContinuity.canResume(row, id, token, now, enabled, running) &&
            dao.get(id)?.let { row.isTemporaryMode || it.isEnabled } == true
    }

    // Serialize task callbacks with boarding, deleting, switching and disabling.
    // An old task callback cannot reschedule work after the user stops.
    suspend fun checkAfterLeaving(token: Long) = lock.withLock {
        val row = dao.runtime() ?: return@withLock
        if (row.sessionStartEpochMs == token && foregroundEnabled()) {
            scheduler.checkContinuity(row, leaving = true)
        }
    }

    suspend fun save(input: SubscriptionEntity): String? = lock.withLock {
        val candidate = input.copy(name = input.name.trim())
        val original = if (candidate.id > 0) dao.get(candidate.id) else null
        if (candidate.id > 0 && original == null) return@withLock "这条订阅已删除"
        SubscriptionRules.validate(candidate, dao.all())?.let { return@withLock it }
        val current = dao.runtime()
        // Renaming or changing reminders must not end an active commute, restart its
        // timer or clear the deduplication state for the current vehicle.
        if (current?.subscriptionId == candidate.id && current.activeAt(System.currentTimeMillis()) &&
            original?.copy(name = candidate.name, nameFollowsTime = candidate.nameFollowsTime,
                walkMinutes = candidate.walkMinutes, departureReminder = candidate.departureReminder,
                reminderMode = candidate.reminderMode, alertType = candidate.alertType,
                alertThreshold = candidate.alertThreshold) == candidate) {
            dao.upsert(candidate)
            if (!candidate.departureReminder || candidate.walkMinutes == 0) app.notifications.cancelDeparture()
            if (candidate.alertType == "OFF") app.notifications.cancelThreshold()
            app.refreshWidgets()
            return@withLock null
        }
        val id = app.db.withTransaction {
            val assigned = dao.upsert(candidate)
            val id = if (candidate.id == 0L) assigned else candidate.id
            if (current?.subscriptionId == id) dao.write(RuntimeSnapshotEntity())
            id
        }
        if (current?.subscriptionId == id) {
            scheduler.cancelSession()
            app.notifications.cancelAlert()
        }
        planNext()
        app.refreshWidgets()
        null
    }

    suspend fun delete(id: Long) = lock.withLock {
        app.db.withTransaction {
            dao.delete(id)
            dao.removeSnooze(id)
            if (dao.runtime()?.subscriptionId == id) {
                dao.write(RuntimeSnapshotEntity())
                app.notifications.cancelAlert()
            }
        }
        if (dao.runtime()?.isMonitoring != true) scheduler.cancelSession()
        planNext()
        app.refreshWidgets()
    }

    suspend fun rescheduleAll(reboot: Boolean = false, clockChanged: Boolean = false) = lock.withLock {
        if (clockChanged) scheduler.resetSchedule()
        rescheduleLocked(reboot, clockChanged)
    }

    /** While the user has the app open, do not wait for a deferred background job.
     *  Reuse any valid session, including an explicit temporary commute. */
    suspend fun resumeOnOpen(): Session? = lock.withLock {
        rescheduleLocked()
        if (!foregroundEnabled()) return@withLock null
        active()?.let { return@withLock it }
        val now = ZonedDateTime.now()
        val suppressed = dao.snoozes().associate { it.subscriptionId to it.date }
        val rule = dao.all().firstOrNull {
            app.calculator.activeEnd(it, now, suppressed[it.id]) != null
        } ?: return@withLock null
        beginLocked(rule.id, temporary = false)
    }

    private suspend fun rescheduleLocked(
        reboot: Boolean = false, clockChanged: Boolean = false, recoverWindow: Boolean = false,
    ) {
        val row = dao.runtime()
        val enabled = foregroundEnabled()
        val now = System.currentTimeMillis()
        val rule = row?.subscriptionId?.let { dao.get(it) }
        val end = if (rule != null && clockChanged && !row.isTemporaryMode)
            app.calculator.activeEnd(rule, ZonedDateTime.now(), snooze(rule.id)) else row?.monitorEndEpochMs
        val clear = row?.isMonitoring == true && (!enabled || reboot || rule == null || end == null || end <= now)
        if (clear) {
            dao.write(RuntimeSnapshotEntity())
            scheduler.cancelSession()
            app.notifications.cancelAlert()
        } else if (row?.isMonitoring == true && rule != null && end != null) {
            val current = row.copy(monitorEndEpochMs = end)
            if (current != row) dao.write(current)
            scheduler.stopAt(rule.id, end)
            if (clockChanged || app.runningMonitorToken == null) scheduler.checkContinuity(current)
        }
        if (!enabled) scheduler.cancelSession()
        planNext((recoverWindow || clockChanged || reboot) && (clear || row?.isMonitoring != true))
        app.refreshWidgets()
    }

    private suspend fun planNext(recoverCurrent: Boolean = false) {
        val rules = if (foregroundEnabled()) dao.all() else emptyList()
        val suppressed = dao.snoozes().associate { it.subscriptionId to it.date }
        scheduler.scheduleNext(rules, suppressed, recoverCurrent)
    }

    suspend fun onScheduledStart(id: Long): Boolean = lock.withLock {
        if (!foregroundEnabled()) return@withLock false
        val rule = dao.get(id)
        val inWindow = rule != null && app.calculator.activeEnd(rule, ZonedDateTime.now(), snooze(id)) != null
        // If the OS delayed this job past a window, consider the current one.
        planNext(recoverCurrent = !inWindow && active() == null)
        inWindow
    }

    suspend fun restore(): Session? = lock.withLock { if (foregroundEnabled()) active() else null }

    private suspend fun active(): Session? {
        val state = dao.runtime()?.takeIf { it.activeAt(System.currentTimeMillis()) } ?: return null
        val rule = state.subscriptionId?.let { dao.get(it) } ?: return null
        if (!state.isTemporaryMode && !rule.isEnabled) return null
        return Session(rule, state)
    }

    suspend fun begin(id: Long, temporary: Boolean): Session? = lock.withLock {
        beginLocked(id, temporary)
    }

    private suspend fun beginLocked(id: Long, temporary: Boolean): Session? {
        if (!foregroundEnabled()) return null
        val previous = active()
        val rule = dao.get(id) ?: return previous
        val now = System.currentTimeMillis()
        if (!temporary && previous != null) {
            // An explicit 30-minute session wins over an automatic window.
            if (previous.snapshot.isTemporaryMode || previous.rule.id == id) return previous
        }
        val end = if (temporary) now + 30 * 60_000L else
            app.calculator.activeEnd(rule, ZonedDateTime.now(), snooze(id)) ?: return previous
        val baseline = previous?.takeIf { it.rule.id == id }?.snapshot ?: RuntimeSnapshotEntity()
        val fresh = baseline.copy(isMonitoring = true, isTemporaryMode = temporary, subscriptionId = id,
            monitorEndEpochMs = end, sessionStartEpochMs = maxOf(now, baseline.sessionStartEpochMs + 1))
        scheduler.cancelSession()
        app.notifications.cancelAlert()
        app.prefs.hideUntil(0)
        dao.write(fresh)
        scheduler.stopAt(id, end)
        scheduler.checkContinuity(fresh)
        app.refreshWidgets()
        return Session(rule, fresh)
    }

    suspend fun finish(id: Long, token: Long? = null, today: Boolean = false, due: Long? = null) = lock.withLock {
        val row = dao.runtime() ?: return@withLock
        if (!row.isMonitoring || row.subscriptionId != id) return@withLock
        if (token != null && token != row.sessionStartEpochMs) return@withLock
        if (due != null && (due != row.monitorEndEpochMs || System.currentTimeMillis() < due)) return@withLock
        app.db.withTransaction {
            if (today) dao.snooze(SnoozedDate(id, LocalDate.now().toString()))
            dao.write(RuntimeSnapshotEntity())
        }
        scheduler.cancelSession()
        planNext()
        app.notifications.cancelAlert()
        // The stop broadcast must stay alive until Glance has accepted the idle update.
        app.updateWidgets()
    }

    suspend fun poll(session: Session): Polling.Result? {
        val route = try {
            Polling.query(app.api, session.rule)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        return lock.withLock {
            val latest = dao.runtime()?.takeIf { it.sessionStartEpochMs == session.token &&
                it.subscriptionId == session.rule.id && it.activeAt(System.currentTimeMillis()) }
                ?: return@withLock null
            val rule = dao.get(session.rule.id) ?: return@withLock null
            val now = System.currentTimeMillis()
            if (!latest.activeAt(now)) return@withLock null
            val result = if (route == null) Polling.failure(latest)
                else Polling.success(latest, rule, route, now)
            dao.write(result.row)
            scheduler.checkContinuity(result.row)
            // Delivery and stop operations share this lock. A late network reply
            // cannot post over the user's stop, or use an obsolete alert mode.
            if (result.row.activeAt(System.currentTimeMillis()) && (result.alert || result.departure != null)) {
                if (!app.notifications.deliver(rule, result)) {
                    // Preserve eligibility if both local output and the optional card failed.
                    val blocked = Polling.success(latest, rule, requireNotNull(route), now, alertsAllowed = false)
                    dao.write(blocked.row)
                    return@withLock blocked
                }
            }
            result
        }
    }

    /** A widget tap while idle is not a monitoring session and can never fire an alert. */
    suspend fun preview(id: Long): Boolean {
        val rule = dao.get(id) ?: return false
        if (dao.runtime()?.isMonitoring == true) return false
        val route = try {
            Polling.query(app.api, rule)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        return lock.withLock {
            if (dao.runtime()?.isMonitoring == true || dao.get(id) != rule) return@withLock false
            val now = System.currentTimeMillis()
            val initial = RuntimeSnapshotEntity(subscriptionId = id, previewUntilEpochMs = now + 60_000)
            dao.write(if (route != null) Polling.success(initial, rule, route, now).row
                else initial.copy(isStale = true, consecutiveFailures = 1))
            true
        }
    }
}
