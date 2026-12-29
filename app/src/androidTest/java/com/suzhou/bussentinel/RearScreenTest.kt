package com.suzhou.bussentinel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.widget.TextClock
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.UiDevice
import com.suzhou.bussentinel.data.local.RuntimeSnapshotEntity
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.domain.model.clockText
import com.suzhou.bussentinel.rear.RearActivity
import com.suzhou.bussentinel.rear.RearController
import com.suzhou.bussentinel.rear.RearDisplays
import com.suzhou.bussentinel.ui.MainActivity
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Only run on an isolated AVD. A fixed arrival pair makes camera clearance reproducible. */
@RunWith(AndroidJUnit4::class)
class RearScreenTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val app = context.graph
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private fun shell(command: String) = device.executeShellCommand(command).trim()

    private data class ClockSample(val displayId: Int, val text: String, val bounds: Rect)

    private suspend fun capture(
        width: Int, height: Int, onRight: Boolean, suffix: String = ""
    ): ClockSample {
        val id = withTimeout(12_000) {
            var stable: Int? = null
            var since = 0L
            // Require a stable window on the new display, including after any task migration.
            while (stable == null || android.os.SystemClock.elapsedRealtime() - since < 950L) {
                delay(100)
                val panel = RearDisplays.find(context)
                val target = panel?.takeIf { it.width == width && it.height == height }?.id
                val ready = withContext(Dispatchers.Main) {
                    val resumed = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    target != null && RearDisplays.visible.value?.displayId == target &&
                        resumed.filterIsInstance<RearActivity>().any { activity ->
                            val view = activity.window.decorView
                            view.display?.displayId == target && view.width == width && view.height == height &&
                                view.isShown && !activity.isFinishing
                        }
                }
                if (!ready || stable != target) since = android.os.SystemClock.elapsedRealtime()
                stable = if (ready) target else null
            }
            requireNotNull(stable)
        }
        assertNotEquals(0, id)
        val result = CompletableDeferred<Int>()
        val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val sample = withContext(Dispatchers.Main) {
            val resumed = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
            val activity = resumed.filterIsInstance<RearActivity>().single()
            assertEquals(id, activity.window.decorView.display.displayId)
            assertEquals(width, activity.window.decorView.width)
            assertEquals(height, activity.window.decorView.height)
            val clock = requireNotNull(activity.findViewById<TextClock>(R.id.rearClock))
            assertTrue("Clock is not visible", clock.isShown && clock.width > 0 && clock.height > 0)
            val time = clock.text.toString()
            val now = System.currentTimeMillis()
            assertTrue("Unexpected local time $time",
                time == clockText(now) || time == clockText(now - 1200L))
            val pos = IntArray(2)
            clock.getLocationInWindow(pos)
            val bounds = Rect(pos[0], pos[1], pos[0] + clock.width, pos[1] + clock.height)
            assertTrue(Rect(0, 0, width, height).contains(bounds))
            PixelCopy.request(activity.window, image, { result.complete(it) }, Handler(Looper.getMainLooper()))
            ClockSample(id, time, bounds)
        }
        assertEquals(PixelCopy.SUCCESS, withTimeout(5_000) { result.await() })
        val filename = "rear-${width}x${height}-" + (if (onRight) "right" else "left") + suffix + ".png"
        File(context.filesDir, filename).outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val pixels = IntArray(width * height)
        image.getPixels(pixels, 0, width, 0, 0, width, height)
        image.recycle()
        var lit = 0
        var obscured = 0
        var clockPixels = 0
        pixels.forEachIndexed { index, pixel ->
            if ((pixel and 0xffffff) != 0) {
                lit++
                val x = index % width
                if (sample.bounds.contains(x, index / width)) clockPixels++
                if (if (onRight) x >= width * .66 else x < width * .34) obscured++
            }
        }
        assertTrue("Missing rear card content", lit > width * height / 100)
        assertEquals("Content overlaps the reserved camera area", 0, obscured)
        assertTrue("The time is not rendered in ${sample.bounds}",
            clockPixels > sample.bounds.width() * sample.bounds.height() / 20)
        android.util.Log.i("BusAcceptance", "Secondary display $id, $filename, $lit lit pixels, camera area clear, " +
            "time ${sample.text}, $clockPixels clock pixels")
        return sample
    }

    private fun withPanel(
        block: suspend (RuntimeSnapshotEntity, ActivityScenario<MainActivity>) -> Unit
    ) = runBlocking<Unit> {
        check(Build.HARDWARE in setOf("ranchu", "goldfish")) { "Only for an isolated Android emulator" }
        check(shell("settings get global overlay_display_devices") in setOf("null", ""))
        val previous = app.dao.runtime()
        check(previous?.isMonitoring != true)
        val prefs = app.prefs.data.first()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val controller = RearController(context, scope)
        val rule = SubscriptionEntity(name = "背屏验收", stationId = "fixture", stationName = "星海广场",
            routeName = "2路", routeId = "2", segmentId = "2-0", endStation = "灵岩山首末站", isEnabled = false)
        val id = app.dao.upsert(rule)
        val now = System.currentTimeMillis()
        val row = RuntimeSnapshotEntity(isMonitoring = true, isTemporaryMode = true, subscriptionId = id,
            monitorEndEpochMs = now + 180_000, sessionStartEpochMs = now, lastSuccessEpochMs = now - 17 * 60_000L,
            bus1Status = "APPROACHING", bus1Minutes = 6, bus1Stations = 3,
            bus2Status = "APPROACHING", bus2Minutes = 14, bus2Stations = 7)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { primary ->
                app.prefs.rear(true, 34, false)
                app.prefs.rearPersistent(true)
                app.dao.write(row)
                withContext(Dispatchers.Main) { controller.start(now) }
                shell("settings put global overlay_display_devices 976x596/320")
                block(row, primary)
            }
        } finally {
            withContext(Dispatchers.Main) { controller.destroy() }
            scope.cancel()
            shell("settings delete global overlay_display_devices")
            app.prefs.rear(prefs.rearEnabled, prefs.cameraPercent, prefs.cameraOnRight)
            app.prefs.rearPersistent(prefs.rearPersistent)
            app.repository.delete(id)
            app.dao.write(previous ?: RuntimeSnapshotEntity())
            app.updateWidgets()
        }
    }

    private suspend fun dismiss(back: Boolean = false) {
        val window = requireNotNull(RearDisplays.visible.value)
        if (back) {
            shell("input -d ${window.displayId} keyevent BACK")
        } else withContext(Dispatchers.Main) {
            val activities = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
            activities.filterIsInstance<RearActivity>().single().finishAndRemoveTask()
        }
        withTimeout(5_000) { RearDisplays.visible.first { it == null } }
    }

    private suspend fun assertStaysClosed(reason: String) {
        withTimeout(5_000) { RearDisplays.visible.first { it == null } }
        val reopened = withTimeoutOrNull(3_600) { RearDisplays.visible.first { it != null } }
        assertNull("Reopened after $reason", reopened)
        android.util.Log.i("BusAcceptance", "Rear stayed closed after $reason")
    }

    @Test fun persistentCardReturnsAfterBackAndTaskRemovalOnTheSameScreen() = withPanel { row, primary ->
        val before = capture(976, 596, false, "-before")
        var primaryTask = -1
        primary.onActivity { primaryTask = it.taskId }
        repeat(5) { attempt ->
            val original = requireNotNull(RearDisplays.visible.value)
            assertFalse(original.preview)
            dismiss(back = attempt == 0)
            val start = android.os.SystemClock.elapsedRealtime()
            val restored = withTimeout(8_000) { RearDisplays.visible.first { it != null } }
            val elapsed = android.os.SystemClock.elapsedRealtime() - start
            assertNotSame(original, restored)
            assertFalse(requireNotNull(restored).preview)
            val after = capture(976, 596, false, "-return-$attempt")
            assertEquals(before.displayId, after.displayId)
            assertEquals(row, app.dao.runtime())
            primary.onActivity {
                assertEquals(0, it.window.decorView.display.displayId)
                assertEquals(primaryTask, it.taskId)
                assertFalse(it.isFinishing)
            }
            android.util.Log.i("BusAcceptance",
                "Rear return $attempt on display ${after.displayId} in $elapsed ms, same session and primary task")
        }
        app.repository.finish(requireNotNull(row.subscriptionId), row.sessionStartEpochMs, today = true)
        assertStaysClosed("boarding")
    }

    @Test fun persistenceCanBeTurnedOffAndBackOnDuringMonitoring() = withPanel { row, _ ->
        val panel = capture(976, 596, false, "-enabled")
        dismiss()
        app.prefs.rearPersistent(false)
        assertStaysClosed("disabling persistence during recovery")
        assertEquals(row, app.dao.runtime())
        app.prefs.rearPersistent(true)
        assertEquals(panel.displayId, capture(976, 596, false, "-enabled-again").displayId)
        app.prefs.rear(false, 34, false)
        assertStaysClosed("disabling rear display")
        assertEquals(row, app.dao.runtime())
        app.prefs.rear(true, 34, false)
        assertEquals(panel.displayId, capture(976, 596, false, "-shown-again").displayId)
        dismiss()
        app.repository.finish(requireNotNull(row.subscriptionId), row.sessionStartEpochMs)
        assertStaysClosed("stopping during recovery")
    }

    @Test fun optOutSurvivesDisplayReplacementAndStillAllowsManualRecall() = withPanel { row, _ ->
        capture(976, 596, false, "-automatic")
        app.prefs.rearPersistent(false)
        delay(250)
        dismiss()
        assertStaysClosed("ordinary dismissal with persistence off")
        shell("settings put global overlay_display_devices 904x572/320")
        assertStaysClosed("reconnecting with persistence off and card dismissed")
        val panel = requireNotNull(RearDisplays.find(context))
        withContext(Dispatchers.Main) { assertTrue(RearDisplays.launch(context, panel, preview = false)) }
        assertEquals(panel.id, capture(904, 572, false, "-manual").displayId)
        assertEquals(row, app.dao.runtime())
        app.repository.finish(requireNotNull(row.subscriptionId), row.sessionStartEpochMs)
        withTimeout(5_000) { RearDisplays.visible.first { it == null } }
    }

    @Test fun expiredSessionAndDismissedPreviewDoNotReturn() = withPanel { row, _ ->
        capture(976, 596, false, "-expiring")
        dismiss()
        app.dao.write(row.copy(monitorEndEpochMs = System.currentTimeMillis() + 400))
        assertStaysClosed("session expiry during recovery")
        app.repository.finish(requireNotNull(row.subscriptionId), row.sessionStartEpochMs)
        val panel = requireNotNull(RearDisplays.find(context))
        withContext(Dispatchers.Main) { assertTrue(RearDisplays.launch(context, panel, preview = true)) }
        capture(976, 596, false, "-demo")
        assertTrue(requireNotNull(RearDisplays.visible.value).preview)
        dismiss()
        assertStaysClosed("dismissing the preview")
    }

    @Test fun reconnectsToResizedRearScreenAndRespectsBothCameraPositions() = withPanel { row, _ ->
        val before = capture(976, 596, false)
        // No database writes and no bus polling. Verify real minute rollover on the rear window.
        withTimeout(68_000) {
            while (clockText(System.currentTimeMillis()) == before.text) delay(250)
        }
        val after = capture(976, 596, false, "-minute")
        assertNotEquals(before.text, after.text)
        assertEquals(before.displayId, after.displayId)
        assertEquals(row.lastSuccessEpochMs, app.dao.runtime()?.lastSuccessEpochMs)
        assertNotEquals(clockText(row.lastSuccessEpochMs), after.text)
        shell("input -d ${after.displayId} tap 690 276")
        capture(976, 596, false, "-controls")
        shell("input -d ${after.displayId} tap 699 234")
        app.dao.write(row.copy(bus1Minutes = 3))
        app.prefs.rear(true, 34, true)
        shell("settings put global overlay_display_devices 800x480/240")
        capture(800, 480, true)
        app.prefs.rear(true, 34, false)
        shell("settings put global overlay_display_devices 904x572/320")
        capture(904, 572, false)
        app.repository.finish(requireNotNull(row.subscriptionId), row.sessionStartEpochMs)
        withTimeout(5_000) { RearDisplays.visible.first { it == null } }
    }
}
