package com.suzhou.bussentinel.rear

import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import com.suzhou.bussentinel.graph
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

object RearDisplays {
    private val window = MutableStateFlow<RearWindow?>(null)
    internal val visible = window.asStateFlow()

    internal fun shown(current: RearWindow) { window.value = current }
    internal fun hidden(current: RearWindow) { window.compareAndSet(current, null) }

    fun find(context: Context): RearPanel? {
        val manager = context.getSystemService(DisplayManager::class.java)
        val emulator = Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish"
        return manager.displays.asSequence().filter { it.isValid }.mapNotNull { display ->
            runCatching {
                RearPanel(display.displayId, display.name, display.mode.physicalWidth, display.mode.physicalHeight)
            }.getOrNull()
        }.firstOrNull { RearDisplayPolicy.matches(it, Build.MANUFACTURER, emulator) }
    }

    fun launch(context: Context, screen: RearPanel, preview: Boolean): Boolean {
        if (screen.id <= Display.DEFAULT_DISPLAY || find(context)?.id != screen.id) return false
        val intent = Intent(context, RearActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            .putExtra("panelId", screen.id).putExtra("preview", preview)
        return try {
            if (!context.getSystemService(ActivityManager::class.java).isActivityStartAllowedOnDisplay(context, screen.id, intent)) return false
            val options = ActivityOptions.makeBasic().setLaunchDisplayId(screen.id)
            context.startActivity(intent, options.toBundle())
            true
        } catch (error: RuntimeException) {
            Log.i("BusRear", "Rear activity unavailable: ${error.javaClass.simpleName}")
            false
        }
    }
}

class RearController(private val context: Context, private val scope: CoroutineScope) :
    DisplayManager.DisplayListener {
    private val displays = context.getSystemService(DisplayManager::class.java)
    private val panels = MutableStateFlow<Int?>(null)
    private var token = 0L
    private var watcher: Job? = null

    fun start(token: Long) {
        if (token <= 0L) return
        watcher?.cancel()
        if (this.token == 0L) displays.registerDisplayListener(this, Handler(Looper.getMainLooper()))
        this.token = token
        scan()
        watcher = scope.launch {
            val graph = context.graph
            val modes = combine(graph.dao.observeRuntime(), graph.prefs.data) { row, prefs ->
                rearMode(token, row, prefs, System.currentTimeMillis())
            }.distinctUntilChanged()
            watchRearSession(panels, modes, RearDisplays.visible) { panel, restoring ->
                launchIfActive(token, panel, restoring)
            }
        }
    }

    fun open() {
        val session = token
        val panel = panels.value ?: return
        scope.launch { launchIfActive(session, panel, restoring = false) }
    }

    private suspend fun launchIfActive(session: Long, panel: Int, restoring: Boolean): Boolean {
        // The user can stop, switch subscriptions, disable persistence or let the session
        // expire while the delay is running, even before Room emits the next snapshot.
        val prefs = context.graph.prefs.data.first()
        val row = context.graph.dao.runtime()
        currentCoroutineContext().ensureActive()
        val mode = rearMode(session, row, prefs, System.currentTimeMillis())
        if (token != session || mode == RearMode.OFF || (restoring && mode != RearMode.PERSISTENT)) return false
        val window = RearDisplays.visible.value
        if (window?.displayId == panel && !window.preview) return false
        val target = awakePanel()?.takeIf { it.id == panel } ?: return false
        return RearDisplays.launch(context, target, preview = false)
    }

    private fun awakePanel() = RearDisplays.find(context)?.takeIf {
        displays.getDisplay(it.id)?.state == Display.STATE_ON
    }

    private fun scan() { panels.value = awakePanel()?.id }

    override fun onDisplayAdded(displayId: Int) { if (displayId != Display.DEFAULT_DISPLAY) scan() }
    override fun onDisplayRemoved(displayId: Int) { if (displayId != Display.DEFAULT_DISPLAY) scan() }
    override fun onDisplayChanged(displayId: Int) { if (displayId != Display.DEFAULT_DISPLAY) scan() }

    fun destroy() {
        watcher?.cancel()
        watcher = null
        if (token != 0L) displays.unregisterDisplayListener(this)
        token = 0L
        panels.value = null
    }
}
