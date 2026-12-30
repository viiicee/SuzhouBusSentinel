package com.suzhou.bussentinel

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.ui.MainActivity
import com.suzhou.bussentinel.ui.MainViewModel
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise Android task reuse, not just relaunching a freshly constructed ActivityScenario. */
@RunWith(AndroidJUnit4::class)
class TaskResumeTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)

    @Before fun requireIsolatedEmulator() {
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
    }

    @Suppress("DEPRECATION")
    private fun assertVisibleTask(activity: MainActivity) {
        ui.runOnIdle {
            assertSame(activity, ui.activity)
            assertEquals(Lifecycle.State.RESUMED, activity.lifecycle.currentState)
            assertEquals(1f, activity.window.attributes.alpha, 0f)
            assertTrue(activity.window.decorView.isShown)
            val info = activity.packageManager.getActivityInfo(ComponentName(activity, MainActivity::class.java), 0)
            assertEquals(ActivityInfo.LAUNCH_SINGLE_TASK, info.launchMode)
            val tasks = activity.getSystemService(ActivityManager::class.java).appTasks
                .map { it.taskInfo }.filter { it.baseActivity?.className == MainActivity::class.java.name }
            assertEquals(1, tasks.size)
            assertEquals(activity.taskId, tasks.single().taskId)
            assertTrue(tasks.single().baseIntent.flags and Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS != 0)
        }
    }

    private fun assertRendered() {
        val shot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        val pixels = if (shot.config == Bitmap.Config.HARDWARE) shot.copy(Bitmap.Config.ARGB_8888, false) else shot
        try {
            // Ignore status and gesture bars. A black window can still expose a valid semantics tree.
            var low = 255
            var high = 0
            for (y in pixels.height / 10 until pixels.height * 9 / 10 step 7) {
                for (x in pixels.width / 12 until pixels.width * 11 / 12 step 7) {
                    val rgb = pixels.getPixel(x, y)
                    val value = ((rgb shr 16 and 255) + (rgb shr 8 and 255) + (rgb and 255)) / 3
                    low = minOf(low, value)
                    high = maxOf(high, value)
                }
            }
            assertTrue("Black or blank app window: $low..$high", high - low > 45)
        } finally {
            if (pixels !== shot) pixels.recycle()
            shot.recycle()
        }
    }

    private fun reopen(activity: MainActivity, viaOverview: Boolean) {
        if (viaOverview) {
            device.pressRecentApps()
            SystemClock.sleep(850)
            instrumentation.runOnMainSync { assertEquals(1f, activity.window.attributes.alpha, 0f) }
            // Android 17 can keep the activity RESUMED with input routed to the launcher.
            val livePreview = ui.runOnUiThread {
                Build.VERSION.SDK_INT >= 37 && !activity.isInMultiWindowMode &&
                    activity.lifecycle.currentState == Lifecycle.State.RESUMED && !activity.hasWindowFocus()
            }
            if (livePreview) {
                ui.onNodeWithTag("overview-privacy").assertExists()
                Log.i("BusAcceptance", "Live launcher preview covered while activity remained resumed.")
            }
        }
        device.pressHome()
        // Package visibility can make UiDevice.launcherPackageName unavailable on API 30+.
        // Verify the actual task transition without granting any launcher queries.
        assertTrue("App still on screen", device.wait(Until.gone(By.pkg(activity.packageName)), 8_000))
        val deadline = SystemClock.uptimeMillis() + 8_000
        while (ui.runOnUiThread { activity.lifecycle.currentState } != Lifecycle.State.CREATED &&
            SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(50)
        }
        assertEquals(Lifecycle.State.CREATED, ui.runOnUiThread { activity.lifecycle.currentState })
        device.waitForIdle(1_500)
        instrumentation.runOnMainSync { assertEquals(1f, activity.window.attributes.alpha, 0f) }
        val component = ComponentName(activity, MainActivity::class.java).flattenToShortString()
        val status = device.executeShellCommand("am start -W -a android.intent.action.MAIN " +
            "-c android.intent.category.LAUNCHER -f 0x10200000 -n $component")
        assertTrue(status, status.contains("Status: ok"))
        assertTrue(device.wait(Until.hasObject(By.pkg(activity.packageName)), 8_000))
        ui.waitForIdle()
        device.waitForIdle(1_500)
        assertVisibleTask(activity)
        ui.onNodeWithTag("overview-privacy").assertDoesNotExist()
        assertRendered()
    }

    @Test fun repeatedLauncherTapsAndOverviewReturnToAnInteractiveScreen() {
        val original = ui.activity
        repeat(3) { n ->
            reopen(original, viaOverview = n == 1)
            ui.onNodeWithText("使用教程").performClick()
            ui.onNodeWithText("快速上手").assertIsDisplayed()
            if (n == 2) {
                reopen(original, viaOverview = false)
                ui.onNodeWithText("快速上手").assertIsDisplayed()
            }
            device.pressBack()
            ui.onNodeWithText("使用教程").assertIsDisplayed()
        }
        Log.i("BusAcceptance", "Four warm launches, same single excluded task, full opacity and responsive guide.")
    }

    @Test fun editingAndOpenTimePickerSurviveBackgroundAndRelaunch() {
        val original = ui.activity
        ui.runOnIdle {
            ViewModelProvider(original)[MainViewModel::class.java].edit(
                SubscriptionEntity(stationName = "测试", routeName = "89路"))
        }
        ui.onNode(hasSetTextAction()).performTextReplacement("下班买菜")
        ui.onNodeWithText("开始时间").performScrollTo().performClick()
        ui.onNodeWithContentDescription("小时").assertIsDisplayed()
        ui.onNodeWithTag("overview-privacy").assertDoesNotExist()
        reopen(original, viaOverview = true)
        ui.onNodeWithContentDescription("小时").assertIsDisplayed()
        ui.onNodeWithText("取消").performClick()
        ui.onNode(hasSetTextAction()).assertTextContains("下班买菜")
        ui.onNodeWithText("按开始时间命名").assertIsOff()
        assertRendered()
        Log.i("BusAcceptance", "Open time wheel and custom name kept on task return.")
    }
}
