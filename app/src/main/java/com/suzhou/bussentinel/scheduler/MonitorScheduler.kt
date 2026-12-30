package com.suzhou.bussentinel.scheduler

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.os.PersistableBundle
import android.util.Log
import com.suzhou.bussentinel.data.local.RuntimeSnapshotEntity
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.domain.logic.MonitorContinuity
import com.suzhou.bussentinel.domain.logic.NextAlarmCalculator
import java.time.ZonedDateTime
import java.util.concurrent.ConcurrentHashMap

/** Only one next start, one recovery check and one expiry cleanup for the whole app.
 *  Jobs survive process death. BootReceiver rebuilds the plan from Room after reboot.
 *  The OS can batch or defer jobs, so every callback must revalidate its window. */
class MonitorScheduler(context: Context, private val calculator: NextAlarmCalculator) {
    private val manager = context.getSystemService(JobScheduler::class.java)
    private val component = ComponentName(context, MonitorJobService::class.java)
    private val executing = ConcurrentHashMap.newKeySet<Int>()

    internal fun started(jobId: Int) { executing.add(jobId) }
    internal fun finished(jobId: Int) { executing.remove(jobId) }

    fun scheduleNext(
        rules: List<SubscriptionEntity>, suppressed: Map<Long, String>, recoverCurrent: Boolean,
    ) {
        val now = ZonedDateTime.now()
        val next = rules.asSequence().filter { it.isEnabled }.map { rule ->
            val snooze = suppressed[rule.id]
            val current = recoverCurrent && calculator.activeEnd(rule, now, snooze) != null
            val due = if (current) now.plusSeconds(2) else calculator.next(rule, now, snooze) ?: now.plusDays(13)
            rule.id to due.toInstant().toEpochMilli()
        }.minByOrNull { it.second }
        if (next == null) cancel(START) else submit(START, next.first, next.second)
    }

    fun stopAt(id: Long, end: Long) = submit(END, id, end)

    fun checkContinuity(row: RuntimeSnapshotEntity, leaving: Boolean = false) {
        val now = System.currentTimeMillis()
        val at = MonitorContinuity.checkAt(row, now, leaving) ?: return
        submit(CHECK, row.subscriptionId ?: return, at, row.sessionStartEpochMs, leaving)
    }

    // JobScheduler deadlines use elapsed time. Rebuild them when the wall
    // clock changes, even if the calculated local time has the same epoch.
    fun resetSchedule() {
        cancel(START)
        cancelSession()
    }

    fun cancelSession() {
        cancel(CHECK)
        cancel(END)
    }

    // Reusing an executing job ID would stop its JobService mid-operation.
    // Use a separate slot for the next invocation, and leave WorkManager IDs alone.
    private fun slots(kind: Int) = (BASE + kind * 4) until (BASE + kind * 4 + 4)
    private fun cancel(kind: Int) {
        for (slot in slots(kind)) if (slot !in executing) {
            runCatching {
                if (manager.getPendingJob(slot)?.service == component) manager.cancel(slot)
            }.onFailure { Log.w("BusSchedule", "Could not cancel pending job", it) }
        }
    }

    // Called under the repository mutex. Android queues this work, never a repeating timer.
    private fun submit(kind: Int, id: Long, at: Long, token: Long = 0L, leaving: Boolean = false) {
        try {
            val candidates = slots(kind).filter { it !in executing }
            val pending = candidates.firstNotNullOfOrNull { slot ->
                manager.getPendingJob(slot)?.takeIf { it.service == component }
            }
            if (pending != null && pending.extras.getLong(MonitorActionReceiver.ID) == id &&
                pending.extras.getLong(MonitorActionReceiver.TOKEN) == token) {
                val previous = pending.extras.getLong(DUE)
                if (previous == at) return
                // Avoid replacing a healthy job on every poll. Keep the short
                // check when the user has just left the main window.
                val left = previous - System.currentTimeMillis()
                if (kind == CHECK && !leaving && left > 0 &&
                    (pending.extras.getBoolean(LEAVING) || left > 30_000L && previous <= at)) return
            }
            val slot = pending?.id ?: candidates.firstOrNull { manager.getPendingJob(it) == null } ?: return
            val extras = PersistableBundle().apply {
                putInt(KIND, kind)
                putLong(MonitorActionReceiver.ID, id)
                putLong(MonitorActionReceiver.TOKEN, token)
                putLong(DUE, at)
                putBoolean(LEAVING, leaving)
            }
            val delay = (at - System.currentTimeMillis()).coerceAtLeast(0L)
            val job = JobInfo.Builder(slot, component)
                .setExtras(extras)
                .setMinimumLatency(delay)
                .setOverrideDeadline(delay + 5_000L)
                .build()
            if (manager.schedule(job) != JobScheduler.RESULT_SUCCESS) {
                Log.w("BusSchedule", "JobScheduler declined job kind $kind")
            }
        } catch (error: RuntimeException) {
            Log.w("BusSchedule", "Unable to queue monitoring job", error)
        }
    }

    companion object {
        private const val BASE = 0x53420000
        internal const val START = 1
        internal const val CHECK = 2
        internal const val END = 3
        internal const val KIND = "kind"
        internal const val DUE = "due"
        internal const val LEAVING = "leaving"
    }
}
