package com.suzhou.bussentinel

import android.app.ActivityManager
import android.content.Intent
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.suzhou.bussentinel.ui.MainActivity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BackgroundControlsTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.graph
    private fun prefs() = runBlocking { app.prefs.data.first() }

    @Before fun openSettings() {
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        check(runBlocking { app.dao.runtime()?.isMonitoring != true })
        check(prefs().foregroundEnabled && prefs().hideFromRecents)
        ui.onNodeWithText("权限").performClick()
        ui.onNodeWithText("后台运行").assertIsDisplayed()
    }

    private fun awaitHidden(hidden: Boolean) {
        val activity = ui.activity
        val manager = activity.getSystemService(ActivityManager::class.java)
        ui.waitUntil(7_000) {
            val task = manager.appTasks.map { it.taskInfo }.singleOrNull { it.taskId == activity.taskId }
            task != null && (task.baseIntent.flags and Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS != 0) == hidden
        }
        assertEquals(hidden, prefs().hideFromRecents)
    }

    @Test fun togglesAreIndependentAndTurningOffNeedsConfirmation() {
        val graph = app
        val before = runBlocking { graph.dao.all() }
        try {
            val service = ui.onNodeWithText("前台服务")
            val hidden = ui.onNodeWithText("隐藏后台")
            service.assertIsOn()
            hidden.assertIsOn().performClick()
            awaitHidden(false)
            service.assertIsOn().performClick()
            ui.onNodeWithText("取消").performClick()
            service.assertIsOn().performClick()
            ui.onNodeWithText("关闭并暂停").performClick()
            ui.waitUntil(5_000) { !prefs().foregroundEnabled }
            service.assertIsOff()
            hidden.assertIsOff()
            ui.onNodeWithContentDescription("返回").performClick()
            ui.onNodeWithText("自动盯车已暂停").assertIsDisplayed()
            ui.onNodeWithText("权限").performClick()
            hidden.performClick()
            awaitHidden(true)
            service.assertIsOff().performClick()
            ui.waitUntil(5_000) { prefs().foregroundEnabled }
            hidden.assertIsOn()
            assertEquals(before, runBlocking { graph.dao.all() })
            assertNull(graph.runningMonitorToken)
        } finally {
            runBlocking {
                graph.prefs.hideFromRecents(true)
                graph.repository.setForegroundEnabled(true)
            }
        }
    }

    @Test fun longPressEditsOnlyTitleAndEmptyValueRestoresSubscriptionName() {
        val graph = app
        val previous = prefs()
        fun edit() {
            ui.onNodeWithText("前台服务").performScrollTo().performTouchInput { longClick() }
            ui.onNodeWithText("盯车通知标题").assertIsDisplayed()
        }
        try {
            edit()
            ui.onNode(hasSetTextAction()).performTextReplacement("  通勤车况  ")
            ui.onNodeWithText("保存").performClick()
            ui.waitUntil(5_000) { prefs().notificationTitle == "通勤车况" }
            assertEquals(previous.copy(notificationTitle = "通勤车况"), prefs())
            ui.onNodeWithContentDescription("返回").performClick()
            ui.onNodeWithText("权限").performClick()
            edit()
            ui.onNode(hasSetTextAction()).assertTextContains("通勤车况")
            ui.onNodeWithText("恢复默认").performClick()
            ui.onNodeWithText("保存").performClick()
            ui.waitUntil(5_000) { prefs().notificationTitle.isEmpty() }
            ui.onNodeWithText("前台服务").assertIsOn()
        } finally {
            runBlocking { graph.prefs.notificationTitle(previous.notificationTitle) }
        }
    }
}
