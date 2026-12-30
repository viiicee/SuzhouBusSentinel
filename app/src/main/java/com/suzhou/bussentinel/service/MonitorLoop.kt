package com.suzhou.bussentinel.service

import android.content.Context
import android.os.PowerManager
import android.util.Log
import com.suzhou.bussentinel.data.Session
import com.suzhou.bussentinel.data.local.RuntimeSnapshotEntity
import com.suzhou.bussentinel.domain.logic.Polling
import com.suzhou.bussentinel.graph
import com.suzhou.bussentinel.overlay.FloatingPillController
import com.suzhou.bussentinel.overlay.IslandMode
import com.suzhou.bussentinel.rear.RearController
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*

/** The foreground service and a system-assigned job share exactly one poller.
 *  Ownership changes only on the main thread. A handoff keeps the Room session. */
internal class MonitorLoop(
    private val context: Context, val session: Session, val backgroundJob: Boolean,
) {
    private val graph = context.graph
    private val power = context.getSystemService(PowerManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate +
        CoroutineExceptionHandler { _, error ->
            Log.e("BusMonitor", "Monitoring interrupted", error)
            graph.scope.launch(Dispatchers.Main) { close() }
        })
    private val refresh = Channel<Unit>(Channel.CONFLATED)
    val finished = CompletableDeferred<Unit>()
    val pill = FloatingPillController(context, scope, onRefresh = ::refreshNow,
        onDismiss = { graph.scope.launch { graph.repository.finish(session.rule.id, session.token, true) } })
    val rear = RearController(context, scope)

    fun refreshNow() { refresh.trySend(Unit) }

    fun start() {
        val previous = graph.activeLoop
        graph.activeLoop = this
        previous?.close()
        graph.notifications.clearBlocked()
        pill.start(session.rule)
        rear.start(session.token)
        scope.launch { observe() }
        scope.launch(Dispatchers.IO) {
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

    private suspend fun observe() {
        var notified: RuntimeSnapshotEntity? = null
        var requestedIsland: Boolean? = null
        var islandEnabled: Boolean? = null
        var native = false
        val rules = graph.dao.observeRules().map { all ->
            all.firstOrNull { it.id == session.rule.id } ?: session.rule
        }.distinctUntilChanged()
        var lastWalk = session.rule.walkMinutes
        var lastName = session.rule.name
        var lastTitle = ""
        combine(graph.dao.observeRuntime(), graph.prefs.data, rules) { row, prefs, rule ->
            Triple(row, prefs, rule)
        }.collectLatest { (row, prefs, rule) ->
            if (row?.isMonitoring != true || row.subscriptionId != session.rule.id ||
                row.sessionStartEpochMs != session.token || !prefs.foregroundEnabled) {
                close()
                return@collectLatest
            }
            val wantsNative = prefs.islandEnabled && rule.enableFloatingPill &&
                prefs.island.mode == IslandMode.SYSTEM && XiaomiIsland.support(context).available
            if (notified != row || requestedIsland != wantsNative || islandEnabled != prefs.islandEnabled ||
                lastWalk != rule.walkMinutes || lastName != rule.name || lastTitle != prefs.notificationTitle) {
                native = graph.notifications.update(rule, row, prefs.islandEnabled, wantsNative, prefs.notificationTitle)
                lastTitle = prefs.notificationTitle
                lastWalk = rule.walkMinutes
                lastName = rule.name
                islandEnabled = prefs.islandEnabled
                notified = row
                requestedIsland = wantsNative
            }
            pill.update(row, prefs, native, rule)
            delay((row.monitorEndEpochMs - System.currentTimeMillis()).coerceAtLeast(0))
            graph.scope.launch {
                graph.repository.finish(session.rule.id, session.token, due = row.monitorEndEpochMs)
            }
        }
    }

    fun close() {
        if (finished.isCompleted) return
        scope.cancel()
        pill.destroy()
        rear.destroy()
        if (graph.activeLoop === this) graph.activeLoop = null
        finished.complete(Unit)
    }
}
