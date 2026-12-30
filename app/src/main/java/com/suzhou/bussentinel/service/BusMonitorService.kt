package com.suzhou.bussentinel.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.suzhou.bussentinel.data.Session
import com.suzhou.bussentinel.data.local.RuntimeSnapshotEntity
import com.suzhou.bussentinel.domain.logic.MonitorContinuity
import com.suzhou.bussentinel.domain.logic.Polling
import com.suzhou.bussentinel.graph
import com.suzhou.bussentinel.overlay.FloatingPillController
import com.suzhou.bussentinel.overlay.IslandMode
import com.suzhou.bussentinel.rear.RearController
import com.suzhou.bussentinel.scheduler.AlarmReceiver
import com.suzhou.bussentinel.scheduler.AlarmScheduler
import com.suzhou.bussentinel.ui.MainActivity
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class BusMonitorService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val commands = Mutex()
    private val refresh = Channel<Unit>(Channel.CONFLATED)
    private var active: Session? = null
    private var monitoring: Job? = null
    private var lastStart = 0
    private var foreground = false
    private val power by lazy { getSystemService(PowerManager::class.java) }
    private lateinit var pill: FloatingPillController
    private lateinit var rear: RearController

    override fun onCreate() {
        super.onCreate()
        try {
            ServiceCompat.startForeground(this, NotificationHelper.FOREGROUND_ID,
                graph.notifications.starting(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            foreground = true
        } catch (error: RuntimeException) {
            Log.w("BusService", "Foreground service unavailable", error)
            stopSelf()
            return
        }
        pill = FloatingPillController(this, scope, onRefresh = { refresh.trySend(Unit) },
            onDismiss = { active?.let { finishSession(it, true) } })
        rear = RearController(this, scope)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getLongExtra(AlarmScheduler.ID, 0) ?: 0
        if (!foreground) {
            if (intent?.action == RESUME) graph.notifications.resumeBlocked()
            else if (id > 0) graph.notifications.blocked(id)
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
                    val token = intent?.getLongExtra(AlarmReceiver.TOKEN, 0) ?: 0
                    if ((intent?.action == RESUME || token != 0L) &&
                        !MonitorContinuity.matches(session.snapshot, id, token, System.currentTimeMillis())) {
                        // A delayed command must neither activate nor stop a replacement session.
                        if (active == null) stopSelfResult(startId)
                        return@withLock
                    }
                    val changed = session.token != active?.token || session.rule.id != active?.rule?.id
                    if (changed) activate(session)
                    when (intent?.action) {
                        REFRESH -> if (!changed) refresh.trySend(Unit)
                        RECALL, EXPAND -> if (graph.prefs.data.first().islandEnabled) {
                            if (intent.action == EXPAND) pill.expand() else pill.recall()
                        }
                        SHOW_REAR -> rear.open()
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
        monitoring?.cancel()
        refresh.tryReceive()
        active = session
        graph.runningMonitorToken = session.token
        graph.notifications.clearBlocked()
        pill.start(session.rule)
        rear.start(session.token)
        monitoring = scope.launch {
            launch {
                var notified: RuntimeSnapshotEntity? = null
                var requestedIsland: Boolean? = null
                var islandEnabled: Boolean? = null
                var native = false
                // Observe external stops and live layout preferences without repeatedly posting
                // the same foreground notification while the user is calibrating the camera.
                val rules = graph.dao.observeRules().map { all ->
                    all.firstOrNull { it.id == session.rule.id } ?: session.rule
                }.distinctUntilChanged()
                var lastWalk = session.rule.walkMinutes
                var lastName = session.rule.name
                var lastTitle = ""
                combine(graph.dao.observeRuntime(), graph.prefs.data, rules) { row, prefs, rule ->
                    Triple(row, prefs, rule)
                }.collectLatest { (row, prefs, rule) ->
                    if (!matches(session, row)) {
                        if (row?.isMonitoring != true && active == session) {
                            // Let a newer start command commit before deciding whether to retire.
                            commands.withLock {
                                if (active == session && graph.dao.runtime()?.isMonitoring != true) {
                                    stopSelfResult(lastStart)
                                }
                            }
                        }
                        return@collectLatest
                    }
                    val state = requireNotNull(row)
                    val wantsNative = prefs.islandEnabled && session.rule.enableFloatingPill &&
                        prefs.island.mode == IslandMode.SYSTEM &&
                        XiaomiIsland.support(this@BusMonitorService).available
                    if (notified != state || requestedIsland != wantsNative || islandEnabled != prefs.islandEnabled ||
                        lastWalk != rule.walkMinutes || lastName != rule.name || lastTitle != prefs.notificationTitle) {
                        native = graph.notifications.update(rule, state, prefs.islandEnabled, wantsNative,
                            prefs.notificationTitle)
                        lastTitle = prefs.notificationTitle
                        lastWalk = rule.walkMinutes
                        lastName = rule.name
                        islandEnabled = prefs.islandEnabled
                        notified = state
                        requestedIsland = wantsNative
                    }
                    pill.update(state, prefs, native, rule)
                    val left = state.monitorEndEpochMs - System.currentTimeMillis()
                    delay(left.coerceAtLeast(0))
                    finishSession(session, false)
                }
            }
            launch(Dispatchers.IO) {
                while (isActive) {
                    val started = System.currentTimeMillis()
                    val result = graph.repository.poll(session) ?: break
                    graph.refreshWidgets()
                    val wait = Polling.intervalMs(result.row, power.isInteractive)
                    val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(0)
                    withTimeoutOrNull((wait - elapsed).coerceAtLeast(1_000)) { refresh.receive() }
                }
            }
        }
    }

    private fun matches(session: Session, row: RuntimeSnapshotEntity?) =
        row?.isMonitoring == true && row.subscriptionId == session.rule.id &&
            row.sessionStartEpochMs == session.token

    private fun finishSession(session: Session, today: Boolean) {
        graph.scope.launch { graph.repository.finish(session.rule.id, session.token, today) }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Some launchers remove only the UI task. Keep polling without touching the
        // activity, timer, or alert state. A rear-display dismissal is independent.
        if (rootIntent?.component?.className == MainActivity::class.java.name) {
            active?.token?.let { token ->
                graph.scope.launch { graph.repository.checkAfterLeaving(token) }
                refresh.trySend(Unit)
            }
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::pill.isInitialized) pill.configurationChanged()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        active?.let { finishSession(it, false) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        graph.runningMonitorToken = null
        scope.cancel()
        if (::pill.isInitialized) pill.destroy()
        if (::rear.isInitialized) rear.destroy()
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

        fun intent(context: Context, action: String, id: Long, token: Long = 0) =
            Intent(context, BusMonitorService::class.java).setAction(action)
                .putExtra(AlarmScheduler.ID, id).putExtra(AlarmReceiver.TOKEN, token)

        fun send(context: Context, action: String, id: Long, token: Long = 0): Boolean = try {
            ContextCompat.startForegroundService(context, intent(context, action, id, token))
            true
        } catch (error: RuntimeException) {
            if (error !is IllegalStateException && error !is SecurityException) throw error
            if (action == RESUME) context.graph.notifications.resumeBlocked()
            else context.graph.notifications.blocked(id)
            false
        }
    }
}
