package com.suzhou.bussentinel.rear

import com.suzhou.bussentinel.data.local.RuntimeSnapshotEntity
import com.suzhou.bussentinel.data.local.UserPrefs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/** Identity belongs to a single window, even if two activities briefly share a panel. */
internal class RearWindow(val displayId: Int, val preview: Boolean)

internal enum class RearMode { OFF, AUTOMATIC, PERSISTENT }

internal fun rearMode(token: Long, row: RuntimeSnapshotEntity?, prefs: UserPrefs, now: Long): RearMode {
    if (!prefs.rearEnabled || token <= 0 || row?.sessionStartEpochMs != token ||
        row.subscriptionId == null || !row.activeAt(now)) return RearMode.OFF
    return if (prefs.rearPersistent) RearMode.PERSISTENT else RearMode.AUTOMATIC
}

private data class RearState(val panel: Int?, val mode: RearMode, val showingLive: Boolean)

/**
 * A successful startActivity call only means Android accepted the request. A visible,
 * non-preview window is the acknowledgement. Every state change cancels pending work.
 */
internal suspend fun watchRearSession(
    panels: Flow<Int?>, modes: Flow<RearMode>, windows: Flow<RearWindow?>,
    open: suspend (panel: Int, restoring: Boolean) -> Boolean
) {
    var previous: RearState? = null
    var rapidReturns = 0
    var dismissed = false
    combine(panels, modes, windows) { panel, mode, window ->
        RearState(panel, mode, window != null && window.displayId == panel && !window.preview)
    }.distinctUntilChanged().collectLatest { state ->
        val old = previous
        previous = state
        val panel = state.panel
        // With persistence off, a dismissal must also survive sleep/wake and a new
        // display id. A manual recall or explicitly enabling the feature resets it.
        if (state.mode != RearMode.AUTOMATIC || state.showingLive) dismissed = false
        else if (panel != null && old?.panel == panel &&
            (old.showingLive || old.mode == RearMode.PERSISTENT)) dismissed = true
        if (dismissed || panel == null || panel <= 0 || state.mode == RearMode.OFF) {
            rapidReturns = 0
            return@collectLatest
        }
        if (state.showingLive) {
            // A ROM may immediately hide each new task. Only a stable window resets the limit.
            delay(650)
            rapidReturns = 0
            return@collectLatest
        }

        val connected = old != null && old.panel != panel
        val restoring = old != null && !connected && old.mode != RearMode.OFF
        if (restoring) {
            if (state.mode != RearMode.PERSISTENT || rapidReturns >= 4) return@collectLatest
            // Ignore a brief transition (rotation, task migration, system UI).
            delay(if (rapidReturns < 2) 900 else 2_500)
            rapidReturns++
        } else if (connected) {
            // Android may still be detaching the old singleTask window from its display.
            rapidReturns = 0
            delay(850)
        }
        if (!open(panel, restoring)) return@collectLatest
        // One retry for a lost request, cancelled as soon as the window is visible.
        if (connected || state.mode == RearMode.PERSISTENT) {
            delay(2_200)
            open(panel, restoring)
        }
    }
}
