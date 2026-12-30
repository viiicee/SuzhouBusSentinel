package com.suzhou.bussentinel.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.suzhou.bussentinel.data.Session
import com.suzhou.bussentinel.domain.logic.MonitorContinuity
import com.suzhou.bussentinel.graph
import com.suzhou.bussentinel.scheduler.MonitorActionReceiver
import com.suzhou.bussentinel.ui.MainActivity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class BusMonitorService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val commands = Mutex()
    private var loop: MonitorLoop? = null
    private var lastStart = 0
    private var foreground = false

    override fun onCreate() {
        super.onCreate()
        try {
            ServiceCompat.startForeground(this, NotificationHelper.FOREGROUND_ID,
                graph.notifications.starting(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            foreground = true
        } catch (error: RuntimeException) {
            Log.w("BusService", "Foreground service unavailable", error)
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getLongExtra(MonitorActionReceiver.ID, 0) ?: 0
        if (!foreground) {
            if (intent?.getBooleanExtra(FROM_JOB, false) != true) {
                if (intent?.action == RESUME) graph.notifications.resumeBlocked()
                else if (id > 0) graph.notifications.blocked(id)
            }
            stopSelf(startId)
            return START_NOT_STICKY
        }
        lastStart = startId
        scope.launch {
            commands.withLock {
                try {
                    val repository = graph.repository
                    val session = withContext(Dispatchers.IO) {
                        when (intent?.action) {
                            TEMPORARY -> repository.begin(id, temporary = true)
                            SCHEDULED -> repository.begin(id, temporary = false)
                            else -> repository.restore()
                        }
                    }
                    if (session == null) {
                        stopSelfResult(startId)
                        return@withLock
                    }
                    val token = intent?.getLongExtra(MonitorActionReceiver.TOKEN, 0) ?: 0
                    if ((intent?.action == RESUME || token != 0L) &&
                        !MonitorContinuity.matches(session.snapshot, id, token, System.currentTimeMillis())) {
                        if (loop == null) stopSelfResult(startId)
                        return@withLock
                    }
                    val previous = loop?.session
                    val changed = session.token != previous?.token || session.rule.id != previous.rule.id ||
                        loop?.finished?.isCompleted != false
                    if (changed) activate(session)
                    when (intent?.action) {
                        REFRESH -> if (!changed) loop?.refreshNow()
                        RECALL, EXPAND -> if (graph.prefs.data.first().islandEnabled) {
                            if (intent.action == EXPAND) loop?.pill?.expand() else loop?.pill?.recall()
                        }
                        SHOW_REAR -> loop?.rear?.open()
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.e("BusService", "Cannot initialize monitoring", error)
                    stopSelfResult(startId)
                }
            }
        }
        return START_STICKY
    }

    private fun activate(session: Session) {
        val next = MonitorLoop(this, session, backgroundJob = false)
        loop = next
        next.start()
        scope.launch {
            next.finished.await()
            commands.withLock {
                if (loop === next) stopSelfResult(lastStart)
            }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (rootIntent?.component?.className == MainActivity::class.java.name) {
            loop?.let { current ->
                graph.scope.launch { graph.repository.checkAfterLeaving(current.session.token) }
                current.refreshNow()
            }
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        loop?.pill?.configurationChanged()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        loop?.session?.let { session ->
            graph.scope.launch { graph.repository.finish(session.rule.id, session.token) }
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        loop?.close()
        if (foreground) stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val TEMPORARY = "com.suzhou.bussentinel.TEMPORARY"
        const val SCHEDULED = "com.suzhou.bussentinel.SCHEDULED"
        const val RESUME = "com.suzhou.bussentinel.RESUME"
        const val REFRESH = "com.suzhou.bussentinel.REFRESH"
        const val RECALL = "com.suzhou.bussentinel.RECALL"
        const val EXPAND = "com.suzhou.bussentinel.EXPAND"
        const val SHOW_REAR = "com.suzhou.bussentinel.SHOW_REAR"
        private const val FROM_JOB = "fromJob"

        fun intent(context: Context, action: String, id: Long, token: Long = 0) =
            Intent(context, BusMonitorService::class.java).setAction(action)
                .putExtra(MonitorActionReceiver.ID, id).putExtra(MonitorActionReceiver.TOKEN, token)

        fun send(context: Context, action: String, id: Long, token: Long = 0, fromJob: Boolean = false): Boolean = try {
            val request = intent(context, action, id, token).putExtra(FROM_JOB, fromJob)
            ContextCompat.startForegroundService(context, request)
            true
        } catch (error: RuntimeException) {
            if (error !is IllegalStateException && error !is SecurityException) throw error
            if (!fromJob) {
                if (action == RESUME) context.graph.notifications.resumeBlocked()
                else context.graph.notifications.blocked(id)
            }
            false
        }
    }
}
