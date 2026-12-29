package com.suzhou.bussentinel.rear

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.suzhou.bussentinel.data.local.RuntimeSnapshotEntity
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.data.local.UserPrefs
import com.suzhou.bussentinel.graph
import com.suzhou.bussentinel.service.BusMonitorService
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Kept in a separate task. A ROM redirecting the launch to the main screen gets no UI. */
class RearActivity : ComponentActivity() {
    private var contents by mutableStateOf<RearContents?>(null)
    private var rearWindow: RearWindow? = null
    private var observe: Job? = null
    private var closePreview: Job? = null
    @Suppress("DEPRECATION")
    private val screenId get() = if (Build.VERSION.SDK_INT >= 30) display?.displayId
        else windowManager.defaultDisplay.displayId

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!onCorrectDisplay(intent)) return
        enableEdgeToEdge()
        setShowWhenLocked(true)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        setContent {
            contents?.let { current ->
                key(current.row.sessionStartEpochMs, current.preview) {
                    RearCard(current,
                        onRefresh = {
                            BusMonitorService.send(this, BusMonitorService.REFRESH, current.rule.id,
                                current.row.sessionStartEpochMs)
                        },
                        onStop = {
                            if (current.preview) finishAndRemoveTask()
                            else graph.scope.launch {
                                graph.repository.finish(current.rule.id, current.row.sessionStartEpochMs, today = true)
                            }
                        })
                }
            }
        }
        bind(intent)
    }

    private fun onCorrectDisplay(input: Intent): Boolean {
        val id = screenId
        if (id == null || id == Display.DEFAULT_DISPLAY || id != input.getIntExtra("panelId", -1) ||
            id != RearDisplays.find(this)?.id) {
            finishAndRemoveTask()
            return false
        }
        return true
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (onCorrectDisplay(intent)) bind(intent)
    }

    private fun bind(input: Intent) {
        observe?.cancel()
        closePreview?.cancel()
        val preview = input.getBooleanExtra("preview", false)
        if (preview) closePreview = lifecycleScope.launch { delay(15_000); finishAndRemoveTask() }
        observe = lifecycleScope.launch {
            combine(graph.dao.observeRules(), graph.dao.observeRuntime(), graph.prefs.data) { rules, row, prefs ->
                val rule = rules.firstOrNull { it.id == row?.subscriptionId }
                when {
                    preview -> RearContents.sample(prefs)
                    !prefs.rearEnabled || row?.activeAt(System.currentTimeMillis()) != true || rule == null -> null
                    else -> RearContents(rule, row, prefs)
                }
            }.collect { value ->
                contents = value
                if (value == null) finishAndRemoveTask()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!isFinishing && onCorrectDisplay(intent)) {
            val current = RearWindow(intent.getIntExtra("panelId", -1), intent.getBooleanExtra("preview", false))
            rearWindow = current
            RearDisplays.shown(current)
        }
    }

    override fun onStop() {
        // Pausing for a dialog or a tap on the front screen need not hide the rear
        // window. A stopped activity really left. Never clear a newer window's claim.
        rearWindow?.let(RearDisplays::hidden)
        rearWindow = null
        super.onStop()
    }
}

data class RearContents(
    val rule: SubscriptionEntity,
    val row: RuntimeSnapshotEntity,
    val prefs: UserPrefs,
    val preview: Boolean = false,
) {
    companion object {
        fun sample(prefs: UserPrefs) = RearContents(
            SubscriptionEntity(routeName = "2路", stationName = "星海广场", endStation = "灵岩山"),
            RuntimeSnapshotEntity(bus1Status = "APPROACHING", bus1Minutes = 6, bus1Stations = 3,
                bus2Status = "APPROACHING", bus2Minutes = 14, bus2Stations = 7,
                lastSuccessEpochMs = System.currentTimeMillis()), prefs, true
        )
    }
}
