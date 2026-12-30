package com.suzhou.bussentinel.scheduler

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.suzhou.bussentinel.graph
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

/** Only the user's notification action reaches this receiver. */
class MonitorActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DISMISS) return
        val id = intent.getLongExtra(ID, 0)
        val token = intent.getLongExtra(TOKEN, 0)
        if (id <= 0 || token <= 0) return
        dispatch(context) { context.graph.repository.stopByUser(id, token) }
    }

    companion object {
        private const val DISMISS = "com.suzhou.bussentinel.DISMISS_TODAY"
        const val ID = "subscriptionId"
        const val TOKEN = "sessionToken"
        fun dismissIntent(context: Context, id: Long, token: Long) =
            Intent(context, MonitorActionReceiver::class.java).setAction(DISMISS)
                // PendingIntent identity ignores extras. Never retarget a stale notification.
                .setData(Uri.parse("bussentinel://stop/$id/$token"))
                .putExtra(ID, id).putExtra(TOKEN, token)
    }
}
