package com.suzhou.bussentinel

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.ui.MainActivity
import com.suzhou.bussentinel.ui.MainViewModel
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimeWheelTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val vm get() = ViewModelProvider(ui.activity)[MainViewModel::class.java]
    private fun hours() = ui.onNodeWithContentDescription("小时")
    private fun minutes() = ui.onNodeWithContentDescription("分钟")
    private fun set(label: String, value: Int) {
        ui.onNodeWithContentDescription(label).performSemanticsAction(SemanticsActions.SetProgress) {
            it(value.toFloat())
        }
        ui.waitForIdle()
    }

    private fun editorTimes(a: Int, b: Int) {
        ui.runOnIdle {
            assertEquals(a, vm.draft.startTimeMinute)
            assertEquals(b, vm.draft.endTimeMinute)
        }
    }

    @Before fun prepare() {
        check(Build.HARDWARE in listOf("ranchu", "goldfish"))
        ui.runOnIdle {
            vm.edit(SubscriptionEntity(stationName = "测试", routeName = "814路"))
        }
        ui.waitForIdle()
    }

    @Test fun scrollInBothDirectionsSwitchEndpointAndCancel() {
        ui.onNodeWithText("开始时间").performScrollTo().performClick()
        hours().assertRangeInfoEquals(androidx.compose.ui.semantics.ProgressBarRangeInfo(7f, 0f..23f, 22))
        minutes().performTouchInput {
            swipe(Offset(center.x, height * .74f), Offset(center.x, height * .34f), durationMillis = 520)
        }
        ui.waitForIdle()
        val later = minutes().fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo].current
        check(later > 50f)
        minutes().performTouchInput {
            swipe(Offset(center.x, height * .31f), Offset(center.x, height * .71f), durationMillis = 520)
        }
        ui.waitForIdle()
        val earlier = minutes().fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo].current
        check(earlier < later)
        set("分钟", 55)
        ui.onNodeWithText("结束").performClick()
        set("分钟", 35)
        ui.onNodeWithText("开始").performClick()
        ui.onNode(hasText("开始") and hasText("07:55")).assertIsSelected()
        ui.onNode(hasText("结束") and hasText("08:35")).assertIsNotSelected()
        ui.onNodeWithText("取消").performClick()
        ui.onNodeWithContentDescription("分钟").assertDoesNotExist()
        editorTimes(470, 510)
    }

    @Test fun enforcesSameDayAndMaxDurationAndAppliesBothTimesTogether() {
        ui.onNodeWithText("结束时间").performScrollTo().performClick()
        ui.onNodeWithText("结束").assertIsSelected()
        set("小时", 0)
        ui.onNodeWithText("结束时间须晚于开始时间").assertIsDisplayed()
        ui.onNodeWithText("确定").assertIsNotEnabled()
        set("小时", 7)
        set("分钟", 50)
        ui.onNodeWithText("确定").assertIsNotEnabled()
        set("小时", 10)
        set("分钟", 51)
        ui.onNodeWithText("单次最长 3 小时").assertIsDisplayed()
        ui.onNodeWithText("确定").assertIsNotEnabled()
        ui.onNodeWithText("开始").performClick()
        set("分钟", 51)
        ui.onNodeWithText("共 180 分钟").assertIsDisplayed()
        editorTimes(470, 510)
        ui.onNodeWithText("确定").assertIsEnabled().performClick()
        ui.onNodeWithContentDescription("小时").assertDoesNotExist()
        editorTimes(471, 651)
    }

    @Test fun rotationKeepsTheMinuteAndTheActiveEndpoint() {
        ui.onNodeWithText("结束时间").performScrollTo().performClick()
        set("分钟", 44)
        val original = ui.activity.requestedOrientation
        val initial = ui.activity.resources.configuration.orientation
        val landscape = initial == Configuration.ORIENTATION_PORTRAIT
        try {
            ui.runOnIdle {
                ui.activity.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                    else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            ui.waitUntil(8_000) {
                runCatching { ui.activity.resources.configuration.orientation != initial }.getOrDefault(false)
            }
            ui.waitForIdle()
            ui.onNode(hasText("结束") and hasText("08:44")).assertIsSelected()
            ui.onNodeWithText("共 54 分钟").assertIsDisplayed()
            ui.onNodeWithText("开始").performClick()
            ui.onNode(hasText("开始") and hasText("07:50")).assertIsSelected()
            ui.onNodeWithText("确定").performClick()
            editorTimes(470, 524)
        } finally {
            ui.runOnUiThread { ui.activity.requestedOrientation = original }
            ui.waitUntil(8_000) {
                runCatching { ui.activity.resources.configuration.orientation == initial }.getOrDefault(false)
            }
        }
    }
}
