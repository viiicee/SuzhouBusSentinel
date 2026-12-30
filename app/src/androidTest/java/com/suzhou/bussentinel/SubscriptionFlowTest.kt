package com.suzhou.bussentinel

import android.content.Context
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.suzhou.bussentinel.ui.MainActivity
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** UI coverage for an isolated, online emulator. The test deletes only its own new rules. */
@RunWith(AndroidJUnit4::class)
class SubscriptionFlowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val app = context.graph
    private val previous = mutableSetOf<Long>()
    private val title = "站点方向验证"
    private val conflict = "冲突校验"

    @Before fun requireEmulator() {
        check(Build.HARDWARE in listOf("ranchu", "goldfish"))
        runBlocking {
            previous += app.dao.all().map { it.id }
            check(app.dao.runtime()?.isMonitoring != true)
        }
    }

    @After fun cleanup() {
        if (Build.HARDWARE !in listOf("ranchu", "goldfish")) return
        runBlocking {
            app.dao.all().filter { it.id !in previous && it.name in listOf(title, conflict) }
                .forEach { app.repository.delete(it.id) }
        }
    }

    private fun awaitText(label: String, substring: Boolean = false) {
        try {
            ui.waitUntil(timeoutMillis = 18_000) {
                ui.onAllNodesWithText(label, substring = substring).fetchSemanticsNodes().isNotEmpty()
            }
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("等待 $label 超时，界面为 " + ui.onRoot().printToString(maxDepth = 5), e)
        }
        ui.waitForIdle()
    }

    private fun click(label: String) {
        awaitText(label)
        ui.onAllNodesWithText(label).onFirst().performClick()
    }

    private fun addFromLiveSearch(name: String) {
        try {
            ui.waitUntil(timeoutMillis = 15_000) {
                ui.onAllNodes(hasText("新建") or hasText("添加盯车订阅")).fetchSemanticsNodes().isNotEmpty()
            }
        } catch (timeout: ComposeTimeoutException) {
            val vmState = ui.runOnIdle {
                val vm = androidx.lifecycle.ViewModelProvider(ui.activity)[com.suzhou.bussentinel.ui.MainViewModel::class.java]
                "${ui.activity.lifecycle.currentState} rules=${vm.home.value?.rules?.size}"
            }
            throw AssertionError("首页加载超时 $vmState " + ui.onRoot().printToString(maxDepth = 5), timeout)
        }
        ui.onAllNodes(hasText("新建") or hasText("添加盯车订阅")).onFirst().performClick()
        click("星海广场")
        awaitText("星海广场首末站")
        ui.onAllNodesWithText("星海广场首末站").onFirst().performClick()
        awaitText("往 ", true)
        ui.onAllNodesWithText("往 ", substring = true).onFirst().performClick()
        ui.onNodeWithText("下一步 · 配置时间与提醒").assertIsEnabled().performClick()
        awaitText("订阅名称")
        ui.onNode(hasSetTextAction()).assertTextContains("上班")
        ui.onNodeWithText("按开始时间命名").assertIsOn()
        ui.onNode(hasSetTextAction()).performTextReplacement(name)
        ui.onNodeWithText("按开始时间命名").assertIsOff()
        ui.onNodeWithText("自定义").performScrollTo().performClick()
        // Sunday-only rules do not conflict with the example weekday rule used for manual QA.
        for (day in "一二三四五日") {
            val toggle = ui.onNodeWithContentDescription("星期$day")
            toggle.performScrollTo().performClick()
            if (day == '日') toggle.assertIsSelected() else toggle.assertIsNotSelected()
        }
    }

    @Test fun pickDirectionEditRejectOverlapToggleAndDelete() {
        addFromLiveSearch(title)
        ui.onNodeWithText("按站数").performScrollTo().performClick()
        ui.onNodeWithContentDescription("增加提醒阈值").performScrollTo().performClick()
        click("保存")
        awaitText(title)
        awaitText("≤4站提醒", true)
        val created = runBlocking { app.dao.all().single { it.name == title } }
        assertFalse(created.nameFollowsTime)
        assertEquals(64, created.repeatDaysBitmask)
        assertNotNull(created.stationLat)
        assertTrue(created.segmentId.isNotBlank())
        assertEquals("BY_STATIONS", created.alertType)
        assertEquals(4, created.alertThreshold)

        addFromLiveSearch(conflict)
        click("保存")
        awaitText("与「$title」的时间段重叠，请调整时间或关闭其中一条")
        ui.onNodeWithText("启用自动盯车").performScrollTo().performClick()
        click("保存")
        awaitText("我的盯车订阅")
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(conflict))
        awaitText(conflict)
        val other = runBlocking { app.dao.all().single { it.name == conflict } }
        assertFalse(other.isEnabled)

        ui.onNodeWithContentDescription("${conflict}自动盯车").performScrollTo().performClick()
        awaitText("与「$title」的时间段重叠，请调整时间或关闭其中一条")
        assertFalse(runBlocking { app.dao.get(other.id)!!.isEnabled })
        ui.onNodeWithContentDescription("${title}自动盯车").performScrollTo().performClick()
        ui.waitUntil(5000) { runBlocking { app.dao.get(created.id)?.isEnabled == false } }
        ui.onNodeWithContentDescription("${conflict}自动盯车").performScrollTo().performClick()
        ui.waitUntil(5000) { runBlocking { app.dao.get(other.id)?.isEnabled == true } }

        ui.onNodeWithContentDescription("编辑$conflict")
            .performScrollTo().performClick()
        awaitText("编辑盯车规则")
        ui.onNodeWithText("删除此订阅").performScrollTo().performClick()
        click("确认删除")
        ui.waitUntil(5000) { runBlocking { app.dao.get(other.id) == null } }
    }
}
