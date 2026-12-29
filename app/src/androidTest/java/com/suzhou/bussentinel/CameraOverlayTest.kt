package com.suzhou.bussentinel

import android.app.Notification
import android.content.Context
import android.graphics.Color
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.WindowManager
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.suzhou.bussentinel.data.local.RuntimeSnapshotEntity
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.data.local.UserPrefs
import com.suzhou.bussentinel.overlay.*
import com.suzhou.bussentinel.service.XiaomiIsland
import com.suzhou.bussentinel.ui.MainActivity
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.roundToInt

/** Verify the actual WindowManager layer, including the area that sits over the status bar. */
@RunWith(AndroidJUnit4::class)
class CameraOverlayTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext

    private fun assertIsland(frame: IslandFrame) {
        instrumentation.waitForIdleSync()
        SystemClock.sleep(320)
        val screenshot = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            val split = frame.left + frame.wing
            val right = split + frame.gap
            val pad = frame.height / 5
            var route = 0
            var time = 0
            var center = 0
            for (x in frame.left + pad until frame.left + frame.width - pad) {
                for (y in frame.top + pad until frame.bottom - pad) {
                    val p = screenshot.getPixel(x, y)
                    if (maxOf(Color.red(p), Color.blue(p), Color.green(p)) < 16) continue
                    when {
                        x < split -> route++
                        x >= right -> time++
                        else -> center++
                    }
                }
            }
            assertEquals("Text must not touch the camera zone: $frame", 0, center)
            assertTrue("Missing line number: $frame", route > 35)
            assertTrue("Missing ETA: $frame", time > 35)
        } finally { screenshot.recycle() }
    }

    @Test fun overlayCentersAroundCutoutFollowsAdjustmentsAndReleasesTheInset() {
        check(Build.HARDWARE in listOf("ranchu", "goldfish") && Settings.canDrawOverlays(context))
        val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
        val metrics = ui.runOnIdle {
            val activity = ui.activity
            val display = activity.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)!!
            DisplayGeometry.read(activity.getSystemService(WindowManager::class.java), display,
                activity.resources.displayMetrics.density)
        }
        val controller = ui.runOnIdle { FloatingPillController(ui.activity, scope, {}, {}) }
        try {
            // Use the real reported hole on a cutout AVD and the manual anchor on a flat display.
            val prefs = if (metrics.frame(IslandPlacement()) != null) UserPrefs()
                else UserPrefs(island = IslandPlacement(IslandMode.CAMERA))
            val frame = requireNotNull(metrics.frame(prefs.island))
            ui.runOnIdle { controller.preview(prefs) }
            assertIsland(frame)
            assertEquals(frame.bottom + (2 * metrics.density).roundToInt(),
                FloatingPillController.occupiedTopPx.value)
            val moved = prefs.island.copy(verticalDp = 4, gapDp = 6)
            ui.runOnIdle { controller.preview(prefs.copy(island = moved)) }
            val shifted = requireNotNull(metrics.frame(moved))
            assertIsland(shifted)
            assertTrue(shifted.centerY > frame.centerY && shifted.gap > frame.gap)
            ui.runOnIdle { controller.preview(prefs.copy(island = IslandPlacement(IslandMode.FLOATING))) }
            assertTrue(FloatingPillController.occupiedTopPx.value > metrics.status)
            ui.runOnIdle { controller.preview(prefs) }
            assertIsland(frame)
        } finally {
            ui.runOnIdle { controller.destroy() }
            scope.cancel()
        }
        assertEquals(0, FloatingPillController.occupiedTopPx.value)
    }

    @Test fun hyperOsExtensionContainsPictureAndTheOriginalStopAction() {
        val rule = SubscriptionEntity(id = 42L, routeName = "814路", stationName = "苏州中心南")
        val row = RuntimeSnapshotEntity(subscriptionId = 42L, sessionStartEpochMs = 1L)
        val item: Notification = context.graph.notifications.ongoing(rule, row)
        assertFalse(item.extras.containsKey(XiaomiIsland.PARAM))
        XiaomiIsland.attach(context, item, rule, row)
        assertTrue(requireNotNull(item.extras.getString(XiaomiIsland.PARAM)).contains("param_island"))
        assertTrue(item.extras.getBundle("miui.focus.pics")!!.containsKey(XiaomiIsland.BUS))
        @Suppress("DEPRECATION")
        val action = item.extras.getBundle("miui.focus.actions")!!.getParcelable<Notification.Action>(XiaomiIsland.STOP)
        assertEquals("已上车", action?.title)
        assertEquals(item.actions.last().actionIntent, action?.actionIntent)
        assertEquals(3, item.actions.size)
    }
}
