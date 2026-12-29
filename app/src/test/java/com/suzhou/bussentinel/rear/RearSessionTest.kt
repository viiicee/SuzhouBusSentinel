package com.suzhou.bussentinel.rear

import com.suzhou.bussentinel.data.local.RuntimeSnapshotEntity
import com.suzhou.bussentinel.data.local.UserPrefs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RearSessionTest {
    private val panel = MutableStateFlow<Int?>(1)
    private val mode = MutableStateFlow(RearMode.PERSISTENT)
    private val visible = MutableStateFlow<RearWindow?>(null)
    private val requests = mutableListOf<Pair<Int, Boolean>>()
    private val live = RearWindow(1, preview = false)

    private fun TestScope.start(allowed: Boolean = true) {
        backgroundScope.launch {
            watchRearSession(panel, mode, visible) { id, restore ->
                requests.add(id to restore)
                allowed
            }
        }
        runCurrent()
    }

    @Test fun existingInstallDefaultsToPersistentOnlyForAnActiveMatchingSession() {
        val row = RuntimeSnapshotEntity(isMonitoring = true, subscriptionId = 37,
            sessionStartEpochMs = 100, monitorEndEpochMs = 200)
        val prefs = UserPrefs()
        assertEquals(RearMode.PERSISTENT, rearMode(100, row, prefs, 199))
        assertEquals(RearMode.AUTOMATIC, rearMode(100, row, prefs.copy(rearPersistent = false), 199))
        assertEquals(RearMode.OFF, rearMode(100, row, prefs.copy(rearEnabled = false), 199))
        assertEquals(RearMode.OFF, rearMode(100, row, prefs, 200))
        assertEquals(RearMode.OFF, rearMode(99, row, prefs, 130))
        assertEquals(RearMode.OFF, rearMode(0, row, prefs, 130))
        assertEquals(RearMode.OFF, rearMode(100, null, prefs, 130))
        assertEquals(RearMode.OFF, rearMode(100, row.copy(subscriptionId = null), prefs, 130))
        assertEquals(RearMode.OFF, rearMode(100, row.copy(isMonitoring = false), prefs, 130))
    }

    @Test fun repeatedDismissalsBringBackTheSamePanelWithoutPollingWhileVisible() = runTest {
        start()
        assertEquals(listOf(1 to false), requests)
        repeat(7) { index ->
            visible.value = live
            advanceTimeBy(if (index == 0) 60_000 else 750)
            assertEquals(index + 1, requests.size)
            visible.value = null
            advanceTimeBy(899)
            assertEquals(index + 1, requests.size)
            advanceTimeBy(2)
            assertEquals(index + 2, requests.size)
            assertEquals(1 to true, requests.last())
        }
    }

    @Test fun transientLossAndWindowReplacementDoNotRelaunch() = runTest {
        visible.value = live
        start()
        visible.value = null
        advanceTimeBy(500)
        visible.value = RearWindow(1, preview = false)
        runCurrent()
        assertFalse(visible.compareAndSet(live, null))
        advanceTimeBy(12_000)
        assertTrue(requests.isEmpty())
    }

    @Test fun disablingOrStoppingCancelsEvenAnImminentReturn() = runTest {
        visible.value = live
        start()
        visible.value = null
        advanceTimeBy(899)
        mode.value = RearMode.AUTOMATIC
        advanceTimeBy(10_000)
        assertTrue(requests.isEmpty())
        mode.value = RearMode.PERSISTENT
        advanceTimeBy(901)
        assertEquals(listOf(1 to true), requests)
        mode.value = RearMode.OFF
        advanceTimeBy(10_000)
        assertEquals(1, requests.size)
    }

    @Test fun sleepingAndRemovedDisplaysCancelWorkAndNewPanelIsCheckedOnce() = runTest {
        visible.value = live
        start()
        visible.value = null
        advanceTimeBy(500)
        panel.value = null
        advanceTimeBy(5_000)
        panel.value = 0
        advanceTimeBy(5_000)
        panel.value = 2
        advanceTimeBy(250)
        panel.value = 3
        advanceTimeBy(849)
        assertTrue(requests.isEmpty())
        advanceTimeBy(2)
        assertEquals(listOf(3 to false), requests)
        visible.value = RearWindow(3, preview = false)
        advanceTimeBy(10_000)
        assertEquals(1, requests.size)
    }

    @Test fun previewCanCloseWhileIdleAndIsReplacedWhenMonitoringStarts() = runTest {
        mode.value = RearMode.OFF
        visible.value = RearWindow(1, preview = true)
        start()
        visible.value = null
        advanceTimeBy(30_000)
        assertTrue(requests.isEmpty())
        visible.value = RearWindow(1, preview = true)
        mode.value = RearMode.PERSISTENT
        runCurrent()
        assertEquals(listOf(1 to false), requests)
        visible.value = live
        advanceTimeBy(30_000)
        assertEquals(1, requests.size)
    }

    @Test fun automaticWithoutPersistenceOpensOnceAndStaysDismissed() = runTest {
        mode.value = RearMode.AUTOMATIC
        start()
        visible.value = live
        advanceTimeBy(3_000)
        visible.value = null
        advanceTimeBy(60_000)
        panel.value = null
        advanceTimeBy(3_000)
        panel.value = 2
        advanceTimeBy(3_000)
        assertEquals(listOf(1 to false), requests)
        mode.value = RearMode.PERSISTENT
        advanceTimeBy(1_000)
        assertEquals(2 to true, requests.last())
    }

    @Test fun explicitRejectionNeverRetries() = runTest {
        start(allowed = false)
        advanceTimeBy(30_000)
        assertEquals(listOf(1 to false), requests)
    }

    @Test fun lostAcknowledgementGetsOnlyOneRetry() = runTest {
        start()
        advanceTimeBy(60_000)
        assertEquals(listOf(1 to false, 1 to false), requests)
    }

    @Test fun repeatedImmediateEvictionsAreLimitedUntilStableAgain() = runTest {
        visible.value = live
        start()
        repeat(8) {
            visible.value = null
            advanceTimeBy(2_600)
            visible.value = live
            advanceTimeBy(100)
        }
        assertEquals(4, requests.size)
        advanceTimeBy(2_000)
        visible.value = null
        advanceTimeBy(1_000)
        assertEquals(5, requests.size)
    }
}
