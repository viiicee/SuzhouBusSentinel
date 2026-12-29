package com.suzhou.bussentinel

import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.suzhou.bussentinel.data.api.RouteDto
import com.suzhou.bussentinel.data.local.RuntimeSnapshotEntity
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.domain.logic.DepartureTarget
import com.suzhou.bussentinel.domain.logic.Polling
import com.suzhou.bussentinel.domain.model.ReminderMode
import com.suzhou.bussentinel.service.NotificationHelper
import com.suzhou.bussentinel.ui.MainActivity
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** Uses the installed notification channels, not a mock NotificationManager. */
@RunWith(AndroidJUnit4::class)
class DepartureNotificationTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.graph
    private val manager get() = ui.activity.getSystemService(NotificationManager::class.java)
    private val rule = SubscriptionEntity(id = 251, name = "出门提醒验证", routeName = "28路", routeId = "28",
        segmentId = "28-1", stationId = "st", stationName = "苏州中心北", isEnabled = false)
    private val active = RuntimeSnapshotEntity(subscriptionId = rule.id, isMonitoring = true,
        sessionStartEpochMs = System.currentTimeMillis(), monitorEndEpochMs = System.currentTimeMillis() + 60_000)
    private fun notification(id: Int) = manager.activeNotifications.firstOrNull { it.id == id }
    private fun await(id: Int, title: String): Notification {
        ui.waitUntil(8_000) {
            notification(id)?.notification?.extras?.getString(Notification.EXTRA_TITLE)?.contains(title) == true
        }
        // activeNotifications also returns enqueued items. Keep the posted
        // alert alive through SystemUI dispatch, audio delay and all three pulses.
        SystemClock.sleep(3_200)
        return requireNotNull(notification(id)).notification
    }
    private fun poll(row: RuntimeSnapshotEntity, minutes: Int, next: Int = 14, target: SubscriptionEntity = rule) =
        Polling.success(row, target, RouteDto(nearbyForecastStation = 2, predictArriveTime = minutes,
            nearbyForecastStation2 = 5, predictArriveTime2 = next), System.currentTimeMillis())

    @Before fun isolated() {
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        check(runBlocking { app.dao.runtime()?.isMonitoring != true })
        check(app.notifications.alertsAllowed())
    }

    @After fun cleanup() {
        if (Build.HARDWARE in setOf("ranchu", "goldfish")) {
            manager.cancel(NotificationHelper.TEST_ID)
            app.notifications.cancelAlert()
        }
    }

    @Test fun systemChannelsHaveIndependentSoundAndVibrationPatterns() {
        val ids = mutableSetOf<String>()
        for (mode in ReminderMode.entries) {
            val id = NotificationHelper.channel(mode)
            assertTrue(ids.add(id))
            val channel = manager.getNotificationChannel(id)
            assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.importance)
            assertEquals(mode.vibrate, channel.shouldVibrate())
            assertEquals(mode.sound, channel.sound != null)
            if (mode.vibrate) assertArrayEquals(longArrayOf(0, 350, 160, 500, 160, 500), channel.vibrationPattern)
            val early = manager.getNotificationChannel(NotificationHelper.channel(mode, departure = false))
            assertEquals(mode.vibrate, early.shouldVibrate())
            assertEquals(mode.sound, early.sound != null)
            Log.i("BusAcceptance", "Reminder $mode: sound=${channel.sound != null}, vibrate=${channel.shouldVibrate()}")
        }
        val ongoing = manager.getNotificationChannel(NotificationHelper.ONGOING)
        assertFalse(ongoing.shouldVibrate())
        assertNull(ongoing.sound)
    }

    @Test fun thresholdAtEightThenDepartureAtFiveUsesAnotherNotificationOnlyOnce() {
        val early = poll(active, 8)
        assertTrue(app.notifications.deliver(rule, early))
        await(NotificationHelper.ALERT_ID, "28路快到")
        val five = poll(early.row, 5)
        assertEquals(DepartureTarget.FIRST, five.departure)
        assertTrue(app.notifications.deliver(rule, five))
        val item = await(NotificationHelper.DEPARTURE_ID, "现在出门")
        assertEquals(NotificationHelper.channel(ReminderMode.BOTH), item.channelId)
        assertEquals(Notification.CATEGORY_REMINDER, item.category)
        assertTrue(item.extras.getString(Notification.EXTRA_TEXT)!!.contains("步行 5 分钟"))
        assertEquals("已上车(停)", item.actions.single().title.toString())
        ui.waitUntil(5_000) { notification(NotificationHelper.ALERT_ID) == null }
        val whenSent = notification(NotificationHelper.DEPARTURE_ID)!!.postTime
        assertFalse(app.notifications.deliver(rule, poll(five.row, 5)))
        assertEquals(whenSent, notification(NotificationHelper.DEPARTURE_ID)?.postTime)
        Log.i("BusAcceptance", "8 min preparation then 5 min departure, duplicate suppressed.")
    }

    @Test fun simultaneousHitsPostOnlyOneDepartureAndNextBusIsIdentified() {
        val vibration = rule.copy(reminderMode = ReminderMode.VIBRATE)
        val both = poll(active, 5, target = vibration)
        assertTrue(both.alert && both.departure != null)
        assertTrue(app.notifications.deliver(vibration, both))
        val departure = await(NotificationHelper.DEPARTURE_ID, "现在出门")
        assertEquals(NotificationHelper.channel(ReminderMode.VIBRATE), departure.channelId)
        assertNull(notification(NotificationHelper.ALERT_ID))
        app.notifications.cancelAlert()
        ui.waitUntil(5_000) { notification(NotificationHelper.DEPARTURE_ID) == null }
        val ringing = rule.copy(reminderMode = ReminderMode.RING, alertType = "OFF")
        val next = poll(active, 2, next = 5, target = ringing)
        assertEquals(DepartureTarget.SECOND, next.departure)
        assertTrue(app.notifications.deliver(ringing, next))
        val item = await(NotificationHelper.DEPARTURE_ID, "现在出门")
        assertEquals(NotificationHelper.channel(ReminderMode.RING), item.channelId)
        assertTrue(item.extras.getString(Notification.EXTRA_TEXT)!!.contains("下一班约 5 分钟到"))
        assertNull(notification(NotificationHelper.ALERT_ID))
        Log.i("BusAcceptance", "Simultaneous triggers coalesced. Next bus identified correctly.")
    }

    @Test fun editorTestsRealModeAndPersistsDepartureOnlyWithoutStartingService() {
        val graph = app
        val id = runBlocking { graph.dao.upsert(rule.copy(id = 0)) }
        try {
            fun open() {
                ui.waitUntil(8_000) { ui.onAllNodesWithContentDescription("编辑${rule.name}").fetchSemanticsNodes().isNotEmpty() }
                ui.onNodeWithContentDescription("编辑${rule.name}").performScrollTo().performClick()
                ui.onNodeWithText("出门提醒").performScrollTo().assertIsOn()
            }
            open()
            ui.onNodeWithText("响铃加振动").performScrollTo().assertIsSelected()
            ui.onNodeWithText("关闭").performScrollTo().performClick()
            ui.onNodeWithText("仅振动").performScrollTo().performClick()
            ui.onNodeWithText("试一下").performScrollTo().performClick()
            val test = await(NotificationHelper.TEST_ID, "出门提醒测试 · 仅振动")
            assertEquals(NotificationHelper.channel(ReminderMode.VIBRATE), test.channelId)
            assertEquals(6_000L, test.timeoutAfter)
            assertTrue(test.actions.isNullOrEmpty())
            assertFalse(runBlocking { graph.dao.runtime()?.isMonitoring == true })
            assertEquals(ReminderMode.BOTH, runBlocking { graph.dao.get(id)!!.reminderMode })
            manager.cancel(NotificationHelper.TEST_ID)
            ui.onNodeWithText("保存").performClick()
            ui.waitUntil(8_000) { runBlocking { graph.dao.get(id)?.reminderMode == ReminderMode.VIBRATE } }
            assertEquals("OFF", runBlocking { graph.dao.get(id)!!.alertType })
            open()
            ui.onNodeWithText("仅振动").performScrollTo().assertIsSelected()
            ui.onNodeWithText("出门提醒").performScrollTo().performClick()
            ui.onNodeWithText("提醒方式").assertDoesNotExist()
            ui.onNodeWithText("保存").performClick()
            ui.waitUntil(8_000) { !runBlocking { graph.dao.get(id)!!.departureReminder } }
        } finally {
            runBlocking { graph.repository.delete(id) }
        }
    }
}
