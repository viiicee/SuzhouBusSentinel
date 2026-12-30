package com.suzhou.bussentinel.scheduler

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.suzhou.bussentinel.graph
import com.suzhou.bussentinel.service.BusMonitorService
import kotlinx.coroutines.launch

internal fun BroadcastReceiver.dispatch(context: Context, task: suspend () -> Unit) {
    val pending = goAsync()
    context.graph.scope.launch {
        try {
            task()
        } catch (e: Exception) {
            Log.w("BusSchedule", "Unable to update monitoring schedule", e)
        } finally {
            pending.finish()
        }
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra(AlarmScheduler.ID, 0)
        if (id <= 0) return
        dispatch(context) {
            val app = context.graph
            when (intent.action) {
                AlarmScheduler.START -> if (app.repository.onAlarm(id)) {
                    BusMonitorService.send(context, BusMonitorService.SCHEDULED, id)
                }
                AlarmScheduler.RECOVER -> {
                    val token = intent.getLongExtra(TOKEN, 0)
                    val afterLeaving = intent.getBooleanExtra(AlarmScheduler.LEAVING, false)
                    if (app.repository.mayResume(id, token, afterLeaving)) {
                        BusMonitorService.send(context, BusMonitorService.RESUME, id, token)
                    }
                }
                AlarmScheduler.RECHECK -> {
                    app.repository.onAlarm(id)
                    app.updateWidgets()
                }
                AlarmScheduler.STOP -> app.repository.finish(id, due = intent.getLongExtra(AlarmScheduler.DUE, -1))
                DISMISS -> app.repository.finish(id, intent.getLongExtra(TOKEN, -1), today = true)
            }
        }
    }

    companion object {
        const val DISMISS = "com.suzhou.bussentinel.DISMISS_TODAY"
        const val TOKEN = "sessionToken"
        fun dismissIntent(context: Context, id: Long, token: Long) =
            Intent(context, AlarmReceiver::class.java).setAction(DISMISS)
                .putExtra(AlarmScheduler.ID, id).putExtra(TOKEN, token)
    }
}
