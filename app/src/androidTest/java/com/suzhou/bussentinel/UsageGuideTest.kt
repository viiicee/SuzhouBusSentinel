package com.suzhou.bussentinel

import android.os.Build
import android.widget.TextClock
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.suzhou.bussentinel.domain.model.clockText
import com.suzhou.bussentinel.ui.MainActivity
import com.suzhou.bussentinel.ui.MainViewModel
import com.suzhou.bussentinel.ui.Page
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UsageGuideTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val vm get() = ViewModelProvider(ui.activity)[MainViewModel::class.java]

    private fun tap(text: String) {
        ui.onNodeWithText(text).performClick()
        ui.waitForIdle()
    }

    private fun backTo(page: Page) {
        ui.onNodeWithContentDescription("返回").performClick()
        ui.runOnIdle { assertEquals(page, vm.page) }
    }

    private fun checkClock() {
        ui.runOnIdle {
            val clock = requireNotNull(ui.activity.findViewById<TextClock>(R.id.rearClock))
            val time = clock.text.toString()
            assertTrue(clock.isShown && clock.width > 0 && clock.height > 0)
            assertEquals("HH:mm", clock.format12Hour)
            assertEquals("HH:mm", clock.format24Hour)
            val now = System.currentTimeMillis()
            assertTrue(time == clockText(now) || time == clockText(now - 1200))
        }
    }

    @Before fun open() {
        check(Build.HARDWARE in listOf("ranchu", "goldfish"))
        tap("使用教程")
        ui.onNodeWithText("快速上手").assertIsSelected()
    }

    @Test fun startNewRuleAndReturnWithoutWritingOne() {
        val db = ui.activity.graph.dao
        val ids = runBlocking { db.all().map { it.id } }
        ui.onNodeWithText("选对站台和方向").assertIsDisplayed()
        ui.onNodeWithText("新建盯车订阅").performScrollTo().performClick()
        ui.onNodeWithText("选择站点与线路").assertIsDisplayed()
        backTo(Page.GUIDE)
        ui.onNodeWithText("快速上手").assertIsSelected()
        backTo(Page.HOME)
        assertEquals(ids, runBlocking { db.all().map { it.id } })
    }

    @Test fun interactiveExamplesAndFaqSurvivePermissionRoundTripWithoutStartingMonitoring() {
        val app = ui.activity.graph
        assertFalse(runBlocking { app.dao.runtime()?.isMonitoring == true })
        tap("看懂提醒")
        ui.onNodeWithText("还有 1 分出门", substring = true).assertExists()
        tap("3 分钟后到")
        ui.onNodeWithText("还有 9 分出门").assertExists()
        ui.onNodeWithText("怎样设置强提醒？").performScrollTo().performClick()
        ui.onNodeWithText("同一班只响一次", substring = true).assertExists()
        ui.onNodeWithText("检查提醒权限").performScrollTo().performClick()
        ui.onNodeWithText("防杀后台权限体检").assertIsDisplayed()
        backTo(Page.GUIDE)
        ui.onNodeWithText("看懂提醒").assertIsSelected()
        ui.onNodeWithText("3 分钟后到").assertIsSelected()
        ui.onNodeWithText("同一班只响一次", substring = true).assertExists()
        assertFalse(runBlocking { app.dao.runtime()?.isMonitoring == true })
    }

    @Test fun persistentSwitchSurvivesNavigationAndRespectsMasterSwitch() {
        val store = ui.activity.graph.prefs
        val original = runBlocking { store.data.first() }
        try {
            runBlocking {
                store.rear(true, original.cameraPercent, original.cameraOnRight)
                store.rearPersistent(true)
            }
            tap("背屏与胶囊")
            ui.onNodeWithText("划走车况会自动恢复", substring = true).assertExists()
            ui.onNodeWithText("打开背屏设置").performScrollTo().performClick()
            ui.onNodeWithText("背屏常驻").assertIsDisplayed().assertIsOn().performClick()
            ui.waitUntil(5_000) { !runBlocking { store.data.first() }.rearPersistent }
            backTo(Page.GUIDE)
            ui.onNodeWithText("打开背屏设置").performScrollTo().performClick()
            ui.onNodeWithText("背屏常驻").assertIsOff()
            tap("盯车时自动显示")
            ui.waitUntil(5_000) { ui.onAllNodesWithText("背屏常驻").fetchSemanticsNodes().isEmpty() }
            tap("盯车时自动显示")
            ui.waitUntil(5_000) { ui.onAllNodesWithText("背屏常驻").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("背屏常驻").assertIsOff().performClick()
            ui.waitUntil(5_000) { runBlocking { store.data.first() }.rearPersistent }
            assertTrue(runBlocking { store.data.first() }.rearEnabled)
        } finally {
            runBlocking {
                store.rear(original.rearEnabled, original.cameraPercent, original.cameraOnRight)
                store.rearPersistent(original.rearPersistent)
            }
        }
    }

    @Test fun clockIsVisibleInBothPreviewsAndSettingsReturnToCorrectTab() {
        tap("背屏与胶囊")
        checkClock()
        ui.onNodeWithText("打开背屏设置").performScrollTo().performClick()
        ui.onNodeWithText("盯车时自动显示").assertIsDisplayed()
        checkClock()
        backTo(Page.GUIDE)
        ui.onNodeWithText("背屏与胶囊").assertIsSelected()
        ui.onNodeWithText("调整前摄灵动岛").performScrollTo().performClick()
        ui.onNodeWithText("自由悬浮").assertExists()
        backTo(Page.GUIDE)
        ui.onNodeWithText("背屏与胶囊").assertIsSelected()
        backTo(Page.HOME)
        ui.onNodeWithText("使用教程").assertIsDisplayed()
    }
}
