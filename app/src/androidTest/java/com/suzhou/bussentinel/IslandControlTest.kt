package com.suzhou.bussentinel

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import android.provider.Settings
import android.view.View
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.suzhou.bussentinel.data.local.*
import com.suzhou.bussentinel.overlay.*
import com.suzhou.bussentinel.rear.RearActivity
import com.suzhou.bussentinel.service.XiaomiIsland
import com.suzhou.bussentinel.ui.MainActivity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class IslandControlTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.graph
    private val rule = SubscriptionEntity(id = 14, stationName = "苏州中心南", routeName = "814", walkMinutes = 5)
    private val initial = RuntimeSnapshotEntity(subscriptionId = 14, sessionStartEpochMs = 1,
        lastSuccessEpochMs = System.currentTimeMillis(), bus1Status = "APPROACHING",
        bus1Minutes = 3, bus1Stations = 2, bus1DistanceMeters = 800,
        bus2Status = "APPROACHING", bus2Minutes = 14, bus2Stations = 7)
    private val inset get() = FloatingPillController.occupiedTopPx.value
    private fun read() = runBlocking { app.prefs.data.first() }

    @Before fun isolatedEmulator() {
        check(Build.HARDWARE in listOf("ranchu", "goldfish") && Settings.canDrawOverlays(ui.activity))
        check(!runBlocking { app.dao.runtime()?.isMonitoring == true })
    }

    private fun withPreferences(block: (UserPrefsStore) -> Unit) {
        val original = read()
        val store = app.prefs
        try {
            runBlocking { store.setIslandEnabled(true) }
            block(store)
        } finally {
            runBlocking {
                store.island(original.island)
                if (original.island.mode == IslandMode.FLOATING) store.position(original.xRatio, original.yOffsetDp)
                store.setIslandEnabled(original.islandEnabled)
                store.hideUntil(original.hiddenUntil)
            }
        }
    }

    private fun openSettings() {
        ui.onNodeWithText("设置前摄灵动岛").performScrollTo().performClick()
        ui.onNodeWithText("显示灵动岛").assertIsDisplayed()
    }

    @Test fun masterSwitchRemovesPreviewAndOverlayRequirementButKeepsPlacement() = withPreferences { store ->
        val placement = IslandPlacement(IslandMode.CAMERA, verticalDp = 3, gapDp = 6)
        runBlocking {
            store.island(placement)
            store.hideUntil(System.currentTimeMillis() + 600_000)
        }
        val before = read()
        ui.onNodeWithText("权限").performClick()
        ui.onNodeWithText("悬浮窗").assertExists()
        openSettings()
        ui.waitUntil(5_000) { inset > 0 }
        ui.onNodeWithText("显示灵动岛").assertIsOn().performClick()
        ui.waitUntil(5_000) { !read().islandEnabled && inset == 0 }
        ui.onNodeWithText("自由悬浮").assertDoesNotExist()
        assertEquals(before.copy(islandEnabled = false, hiddenUntil = 0), read())
        ui.onNodeWithContentDescription("返回").performClick()
        ui.onNodeWithText("悬浮窗").assertDoesNotExist()
        ui.onNodeWithText("灵动岛已关闭", substring = true).assertExists()
        openSettings()
        ui.onNodeWithText("显示灵动岛").assertIsOff().performClick()
        ui.waitUntil(5_000) { read().islandEnabled && inset > 0 }
        ui.onNodeWithText("固定在顶部中央").assertIsSelected()
        assertEquals(before.copy(hiddenUntil = 0), read())
        ui.onNodeWithContentDescription("返回").performClick()
        ui.onNodeWithText("悬浮窗").assertExists()
        ui.waitUntil(5_000) { inset == 0 }
    }

    private fun <T : View> visible(id: Int): T = WindowInspector.getGlobalWindowViews()
        .firstNotNullOfOrNull { root -> root.findViewById<T>(id)?.takeIf { it.isShown } }
        ?: error("Missing overlay view $id")

    private fun label(id: Int) = visible<TextView>(id).text.toString()

    private fun withController(block: (FloatingPillController) -> Unit) {
        val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
        val controller = ui.runOnIdle {
            FloatingPillController(ui.activity, scope, {}, { fail("Closing the island must not end the commute") })
                .also { it.start(rule) }
        }
        try {
            block(controller)
        } finally {
            ui.runOnIdle { controller.destroy() }
            scope.cancel()
        }
        assertEquals(0, inset)
    }

    @Test fun cameraAndFreePillKeepMissedBusThroughStationStopAndOnlyThenSwitch() = withController { pill ->
        val camera = UserPrefs(island = IslandPlacement(IslandMode.CAMERA))
        val free = camera.copy(island = IslandPlacement(IslandMode.FLOATING))
        val stopped = initial.copy(bus1Status = "AT_STATION", bus1Minutes = 0, bus1Stations = 0)
        val next = initial.copy(bus1Minutes = 10, bus1Stations = 5, bus2Minutes = 22)
        for ((row, expected) in listOf(initial to "3分", stopped to "已进站", next to "10分")) {
            ui.runOnIdle { pill.update(row, camera, false) }
            ui.runOnIdle {
                assertEquals(expected, label(R.id.islandArrival))
                pill.update(row, free, false)
            }
            ui.runOnIdle {
                val text = label(R.id.compactLabel)
                assertTrue(text, text.contains(expected) && !text.contains("下班"))
                assertFalse(text, text.contains("${row.bus2Minutes}分"))
            }
        }
        ui.runOnIdle { pill.update(initial, camera, false); pill.expand() }
        ui.runOnIdle {
            assertEquals("3分", label(R.id.islandArrival))
            assertTrue(label(R.id.firstBus).contains("可能赶不上"))
            assertTrue(label(R.id.nextBus).contains("14分"))
            assertTrue(label(R.id.leaveAdvice).contains("下一班"))
        }
    }

    @Test fun tenMinuteHideIsReversibleButCloseSurvivesRecallAndNewMonitoring() = withPreferences { store ->
        withController { pill ->
            val prefs = read().copy(island = IslandPlacement(IslandMode.FLOATING))
            ui.runOnIdle { pill.update(initial, prefs, false); pill.expand() }
            ui.runOnIdle { visible<View>(R.id.hidePill).performClick() }
            ui.waitUntil(5_000) { inset == 0 && read().hiddenUntil > System.currentTimeMillis() }
            assertTrue(read().islandEnabled)
            ui.runOnIdle { pill.recall() }
            ui.waitUntil(5_000) { inset > 0 && read().hiddenUntil == 0L }
            ui.runOnIdle { pill.expand() }
            ui.runOnIdle { visible<View>(R.id.disableIsland).performClick() }
            ui.waitUntil(5_000) { inset == 0 && !read().islandEnabled }
            val off = read()
            assertEquals(0L, off.hiddenUntil)
            ui.runOnIdle {
                pill.update(initial, off, false)
                pill.recall()
                pill.expand()
                pill.configurationChanged()
                assertEquals(0, inset)
                pill.start(rule)
                pill.update(initial, off, false)
                assertEquals(0, inset)
            }
            runBlocking { store.setIslandEnabled(true) }
            val on = read()
            ui.runOnIdle {
                pill.update(initial, on, false)
                assertTrue(inset > 0)
                pill.start(rule.copy(enableFloatingPill = false))
                pill.update(initial, on, false)
                assertEquals(0, inset)
                pill.recall()
                assertTrue(inset > 0)
            }
        }
    }

    @Test fun disabledNotificationOnlyOffersRefreshAndStop() {
        val card = app.notifications.ongoing(rule, initial, islandEnabled = false)
        assertEquals(listOf("立即刷新", "已上车(关)"), card.actions.map { it.title.toString() })
        assertFalse(card.extras.containsKey(XiaomiIsland.PARAM))
        assertNotNull(card.contentIntent)
    }

    @Suppress("DEPRECATION")
    @Test fun launcherAndRearAreExcludedFromRecentsWhileTheActivityStaysOpen() {
        ui.runOnIdle {
            val activity = ui.activity
            for (type in listOf(MainActivity::class.java, RearActivity::class.java)) {
                val info = activity.packageManager.getActivityInfo(ComponentName(activity, type), 0)
                assertTrue(type.name, info.flags and ActivityInfo.FLAG_EXCLUDE_FROM_RECENTS != 0)
            }
            val info = activity.getSystemService(ActivityManager::class.java).appTasks
                .map { it.taskInfo }.single { it.taskId == activity.taskId }
            assertEquals(activity.packageName, info.baseIntent.component?.packageName)
            assertTrue(info.baseIntent.flags and Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS != 0)
            assertFalse(activity.isFinishing)
        }
    }
}
