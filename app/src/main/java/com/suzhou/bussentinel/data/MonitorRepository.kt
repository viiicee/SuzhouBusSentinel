package com.suzhou.bussentinel.data

import androidx.room.withTransaction
import com.suzhou.bussentinel.AppContainer
import com.suzhou.bussentinel.data.local.*
import com.suzhou.bussentinel.domain.logic.Polling
import com.suzhou.bussentinel.domain.logic.SubscriptionRules
import java.time.LocalDate
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class Session(val rule: SubscriptionEntity, val snapshot: RuntimeSnapshotEntity) {
    val token get() = snapshot.sessionStartEpochMs
}

/** Serializes edits, session changes and alarms. Never hold the lock across a network call. */
class MonitorRepository(private val app: AppContainer) {
    private val lock = Mutex()
    private val dao get() = app.dao
    private val alarms get() = app.alarms
    private suspend fun snooze(id: Long) = dao.snoozes().firstOrNull { it.subscriptionId == id }?.date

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
            alarms.cancelStop(id)
            app.notifications.cancelAlert()
        }
        alarms.schedule(candidate.copy(id = id), snooze(id))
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
        alarms.cancelStart(id)
        alarms.cancelStop(id)
        app.refreshWidgets()
    }

    suspend fun rescheduleAll(reboot: Boolean = false, clockChanged: Boolean = false) = lock.withLock {
        val row = dao.runtime()
        val now = System.currentTimeMillis()
        val rule = row?.subscriptionId?.let { dao.get(it) }
        val end = if (rule != null && clockChanged && !row.isTemporaryMode)
            app.calculator.activeEnd(rule, ZonedDateTime.now(), snooze(rule.id)) else row?.monitorEndEpochMs
        val clear = row?.isMonitoring == true && (reboot || rule == null || end == null || end <= now)
        if (clear) {
            dao.write(RuntimeSnapshotEntity())
            row?.subscriptionId?.let { alarms.cancelStop(it) }
            app.notifications.cancelAlert()
        } else if (row?.isMonitoring == true && rule != null && end != null) {
            if (end != row.monitorEndEpochMs) dao.write(row.copy(monitorEndEpochMs = end))
            alarms.stopAt(rule.id, end)
        }
        val suppressed = dao.snoozes().associate { it.subscriptionId to it.date }
        dao.all().forEach {
            alarms.schedule(it, suppressed[it.id], (clockChanged || reboot) && (clear || row?.isMonitoring != true))
        }
        app.refreshWidgets()
    }

    suspend fun onAlarm(id: Long): Boolean = lock.withLock {
        val rule = dao.get(id) ?: return@withLock false
        val snooze = snooze(id)
        alarms.schedule(rule, snooze)
        app.calculator.activeEnd(rule, ZonedDateTime.now(), snooze) != null
    }

    suspend fun restore(): Session? = lock.withLock { active() }

    private suspend fun active(): Session? {
        val state = dao.runtime()?.takeIf { it.activeAt(System.currentTimeMillis()) } ?: return null
        val rule = state.subscriptionId?.let { dao.get(it) } ?: return null
        return Session(rule, state)
    }

    suspend fun begin(id: Long, temporary: Boolean): Session? = lock.withLock {
        val previous = active()
        val rule = dao.get(id) ?: return@withLock previous
        val now = System.currentTimeMillis()
        if (!temporary && previous != null) {
            // An explicit 30-minute session wins over an automatic window.
            if (previous.snapshot.isTemporaryMode || previous.rule.id == id) return@withLock previous
        }
        val end = if (temporary) now + 30 * 60_000L else
            app.calculator.activeEnd(rule, ZonedDateTime.now(), snooze(id)) ?: return@withLock previous
        val baseline = previous?.takeIf { it.rule.id == id }?.snapshot ?: RuntimeSnapshotEntity()
        val fresh = baseline.copy(isMonitoring = true, isTemporaryMode = temporary, subscriptionId = id,
            monitorEndEpochMs = end, sessionStartEpochMs = maxOf(now, baseline.sessionStartEpochMs + 1))
        previous?.let { alarms.cancelStop(it.rule.id) }
        app.notifications.cancelAlert()
        app.prefs.hideUntil(0)
        dao.write(fresh)
        alarms.stopAt(id, end)
        app.refreshWidgets()
        Session(rule, fresh)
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
        alarms.cancelStop(id)
        dao.get(id)?.let { alarms.schedule(it, snooze(id)) }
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
                else Polling.success(latest, rule, route, now,
                    alertsAllowed = app.notifications.alertsAllowed(rule.reminderMode),
                    departuresAllowed = app.notifications.alertsAllowed(rule.reminderMode, departure = true))
            dao.write(result.row)
            // Delivery and stop operations share this lock. A late network reply
            // cannot post over the user's stop, or use an obsolete alert mode.
            if (result.row.activeAt(System.currentTimeMillis()) && (result.alert || result.departure != null)) {
                if (!app.notifications.deliver(rule, result)) {
                    // A channel or POST_NOTIFICATIONS can change between check and notify.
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
