package com.suzhou.bussentinel

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.suzhou.bussentinel.data.api.RouteDto
import com.suzhou.bussentinel.data.local.RuntimeSnapshotEntity
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.domain.logic.DepartureTarget
import com.suzhou.bussentinel.domain.logic.Polling
import com.suzhou.bussentinel.domain.model.ReminderMode
import com.suzhou.bussentinel.ui.MainActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

internal fun UiDevice.sentinelTrackRunning(): Boolean {
    return executeShellCommand("dumpsys audio").lineSequence().any {
        it.contains("${Process.myUid()}/${Process.myPid()}") && it.contains("USAGE_NOTIFICATION") &&
            it.contains("state:started", ignoreCase = true)
    }
}

/** Runs even with POST_NOTIFICATIONS denied on an isolated emulator. */
@RunWith(AndroidJUnit4::class)
class DirectReminderSignalTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val reminders = context.graph.notifications
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val audio = context.getSystemService(AudioManager::class.java)

    // Some Android 10 system images provide IVibratorService without a motor.
    @Suppress("DEPRECATION")
    private fun hasMotor() = if (Build.VERSION.SDK_INT >= 31) {
        context.getSystemService(VibratorManager::class.java).defaultVibrator.hasVibrator()
    } else context.getSystemService(Vibrator::class.java).hasVibrator()

    private fun activeTrack() = device.sentinelTrackRunning()

    private fun waitForTrack(expected: Boolean) {
        val until = SystemClock.elapsedRealtime() + 1_800
        while (SystemClock.elapsedRealtime() < until) {
            if (activeTrack() == expected) return
            SystemClock.sleep(75)
        }
        throw AssertionError("AudioTrack started=$expected not observed for this application")
    }

    @Test fun directPreviewModesAndStopUseTheDevicePlayerAndMotor() {
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        check(audio.getStreamVolume(AudioManager.STREAM_NOTIFICATION) > 0)
        ActivityScenario.launch(MainActivity::class.java).use {
            try {
                val motor = hasMotor()
                Log.i("BusAcceptance", "Device reports hasVibrator=$motor")
                for (mode in ReminderMode.entries) {
                    val output = reminders.testReminder(mode)
                    if (mode.vibrate && !motor) {
                        assertTrue("Missing unavailable-vibrator feedback", output.issue?.contains("振动") == true)
                    } else assertNull(output.issue)
                    assertEquals(mode.sound, output.sound)
                    assertEquals(mode.vibrate && motor, output.vibration)
                    assertEquals(mode.sound || mode.vibrate && motor, output.started)
                    waitForTrack(mode.sound)
                    Log.i("BusAcceptance", "Direct $mode. Playback=${output.sound}, motor request=${output.vibration}, cards=${reminders.cardAllowed()}")
                    reminders.cancelTest()
                    waitForTrack(false)
                }
            } finally { reminders.cancelTest() }
        }
    }

    @Test fun arrivalAndDeparturePlaybackDoesNotRequireCardsAndCannotBeCutOffByAPreview() {
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        ActivityScenario.launch(MainActivity::class.java).use {
            val rule = SubscriptionEntity(id = 71, stationName = "苏州中心北", routeName = "28路")
            val now = System.currentTimeMillis()
            val active = RuntimeSnapshotEntity(isMonitoring = true, subscriptionId = rule.id,
                sessionStartEpochMs = now, monitorEndEpochMs = now + 60_000)
            val route = RouteDto(nearbyForecastStation = 3, predictArriveTime = 8)
            try {
                val early = Polling.success(active, rule, route, now)
                assertTrue(early.alert)
                assertTrue(reminders.deliver(rule, early))
                waitForTrack(true)
                reminders.cancelThreshold()
                waitForTrack(false)
                val five = route.copy(predictArriveTime = 5)
                val due = Polling.success(early.row, rule, five, now + 10_000)
                assertEquals(DepartureTarget.FIRST, due.departure)
                assertTrue(reminders.deliver(rule, due))
                waitForTrack(true)
                assertFalse(reminders.testReminder(ReminderMode.VIBRATE).started)
                reminders.cancelTest()
                assertTrue(activeTrack())
                assertFalse(reminders.deliver(rule, Polling.success(due.row, rule, five, now + 20_000)))
                SystemClock.sleep(3_400)
                waitForTrack(false)
                val expired = due.copy(row = due.row.copy(monitorEndEpochMs = now - 1))
                assertFalse(reminders.deliver(rule, expired))
                Log.i("BusAcceptance", "Local 8 and 5 min audio, preview exclusion, duplicate suppression and end verified. Cards=${reminders.cardAllowed()}")
            } finally {
                reminders.cancelTest()
                reminders.cancelAlert()
            }
        }
    }
}
