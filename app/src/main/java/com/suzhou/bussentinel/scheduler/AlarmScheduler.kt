package com.suzhou.bussentinel.scheduler

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.domain.logic.NextAlarmCalculator
import java.time.ZonedDateTime

class AlarmScheduler(
    private val context: Context,
    private val calculator: NextAlarmCalculator,
) {
    private val manager = context.getSystemService(AlarmManager::class.java)

    fun exactAllowed() = Build.VERSION.SDK_INT < 31 || manager.canScheduleExactAlarms()

    fun schedule(rule: SubscriptionEntity, snooze: String?, recoverCurrent: Boolean = false) {
        cancelStart(rule.id)
        if (!rule.isEnabled) return
        val now = ZonedDateTime.now()
        val next = calculator.next(rule, now, snooze)
        when {
            recoverCurrent && calculator.activeEnd(rule, now, snooze) != null ->
                set(START, rule.id, System.currentTimeMillis() + 3000)
            next != null -> set(START, rule.id, next.toInstant().toEpochMilli())
            // A weekly rule can be blocked for two weeks. Re-evaluate without waking a service.
            else -> set(RECHECK, rule.id, now.plusDays(13).toInstant().toEpochMilli())
        }
    }

    private fun operation(action: String, id: Long, due: Long = 0): PendingIntent {
        val intent = Intent(context, AlarmReceiver::class.java)
            .setAction(action)
            .setData(Uri.parse("sentinel://alarms/$id"))
            .putExtra(ID, id).putExtra(DUE, due)
        return PendingIntent.getBroadcast(context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun set(action: String, id: Long, time: Long) {
        val op = operation(action, id, time)
        if (exactAllowed()) {
            try {
                manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, op)
                return
            } catch (_: SecurityException) {
                // Permission can change between the check and the binder call.
            }
        }
        manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, op)
    }

    fun stopAt(id: Long, end: Long) = set(STOP, id, end)
    fun cancelStop(id: Long) = manager.cancel(operation(STOP, id))
    fun cancelStart(id: Long) {
        manager.cancel(operation(START, id))
        manager.cancel(operation(RECHECK, id))
    }

    companion object {
        const val START = "com.suzhou.bussentinel.ACTION_START_MONITOR"
        const val STOP = "com.suzhou.bussentinel.ACTION_STOP_MONITOR"
        const val RECHECK = "com.suzhou.bussentinel.RECHECK"
        const val ID = "subscriptionId"
        const val DUE = "due"
    }
}
