package com.suzhou.bussentinel

import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import com.suzhou.bussentinel.data.api.BusJson
import com.suzhou.bussentinel.data.api.RouteDto
import com.suzhou.bussentinel.domain.logic.Polling
import com.suzhou.bussentinel.domain.logic.DepartureTarget
import com.suzhou.bussentinel.data.local.*
import com.suzhou.bussentinel.domain.model.hhmm
import com.suzhou.bussentinel.overlay.FloatingPillController
import com.suzhou.bussentinel.rear.RearDisplays
import com.suzhou.bussentinel.service.BusMonitorService
import com.suzhou.bussentinel.service.NotificationHelper
import com.suzhou.bussentinel.ui.MainActivity
import java.time.ZonedDateTime
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BusDeviceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val app = context.graph
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    @Test fun roomAndPreferencesContracts() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val dao = db.dao()
            val id = dao.upsert(SubscriptionEntity(name = "独立测试", stationLat = 31.31))
            assertTrue(id > 0)
            val rule = dao.get(id)!!
            dao.upsert(rule.copy(name = "已修改", isEnabled = false))
            assertEquals("已修改", dao.observeRules().first().single().name)
            assertFalse(dao.get(id)!!.isEnabled)
            dao.write(RuntimeSnapshotEntity(subscriptionId = id, bus2DistanceMeters = 999))
            assertEquals(999, dao.observeRuntime().first()!!.bus2DistanceMeters)
            dao.snooze(SnoozedDate(id, "2026-10-01"))
            assertEquals(id, dao.snoozes().single().subscriptionId)
            dao.delete(id)
            dao.removeSnooze(id)
            assertTrue(dao.all().isEmpty())
            assertTrue(dao.snoozes().isEmpty())
            assertTrue(app.prefs.data.first().xRatio in 0f..1f)
        } finally { db.close() }
    }

    // A service can publish updated predictions while the editor opens, saves and closes.
    // Verify active collectors and new ones on a file database using production Room defaults.
    @Test fun ruleAndPredictionFlowsCatchUpAcrossRapidResubscriptions() = runBlocking<Unit> {
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val name = "flow-${System.nanoTime()}.db"
        val db = Room.databaseBuilder(context, AppDatabase::class.java, name).build()
        try {
            val dao = db.dao()
            val initial = SubscriptionEntity(name = "上班", nameFollowsTime = true)
            val id = dao.upsert(initial)
            val row = RuntimeSnapshotEntity(subscriptionId = id, isMonitoring = true, sessionStartEpochMs = 1L)
            dao.write(row)
            val observed = combine(dao.observeRules(), dao.observeRuntime()) { rules, state ->
                rules.single() to requireNotNull(state)
            }
            var latest = initial.copy(id = id) to row
            repeat(32) { n ->
                val before = latest
                val next = before.first.copy(name = "下班$n", nameFollowsTime = false) to
                    before.second.copy(lastSuccessEpochMs = n.toLong() + 1L)
                withTimeout(8_000) {
                    val firstEmission = CompletableDeferred<Unit>()
                    val active = async {
                        observed.onEach { firstEmission.complete(Unit) }.first { it == next }
                    }
                    firstEmission.await()
                    val returning = async(Dispatchers.Default) { observed.first { it == next } }
                    val edit = launch(Dispatchers.IO) { dao.upsert(next.first) }
                    dao.write(next.second)
                    edit.join()
                    assertEquals(next, active.await())
                    assertEquals(next, returning.await())
                }
                latest = next
            }
            android.util.Log.i("BusAcceptance", "32 concurrent rule and runtime updates reached both collectors.")
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun separateNotificationChannels() {
        val silent = notifications.getNotificationChannel(NotificationHelper.ONGOING)
        val alert = notifications.getNotificationChannel(NotificationHelper.ALERT)
        assertEquals(NotificationManager.IMPORTANCE_LOW, silent.importance)
        assertNull(silent.sound)
        assertFalse(silent.shouldVibrate())
        assertEquals(NotificationManager.IMPORTANCE_HIGH, alert.importance)
        assertNull(alert.sound)
        assertFalse(alert.shouldVibrate())
    }

    @Test fun temporaryModeExpiresInThirtyMinutesAndStaleStopCannotCloseReplacement() = runBlocking<Unit> {
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val original = app.dao.runtime()
        check(original?.isMonitoring != true)
        val preferences = app.prefs.data.first()
        val rule = SubscriptionEntity(name = "临时会话验证", stationId = "sample", stationName = "测试",
            routeId = "2", routeName = "2路", segmentId = "2-0", isEnabled = false)
        val id = app.dao.upsert(rule)
        try {
            val first = requireNotNull(app.repository.begin(id, temporary = true))
            assertTrue(first.snapshot.isTemporaryMode)
            assertEquals(30 * 60_000L, first.snapshot.monitorEndEpochMs - first.token)
            delay(10)
            val replacement = requireNotNull(app.repository.begin(id, temporary = true))
            assertNotEquals(first.token, replacement.token)
            app.repository.stopByUser(id, first.token)
            assertEquals(replacement.token, app.repository.restore()?.token)
            assertFalse(app.dao.snoozes().any { it.subscriptionId == id })
            app.repository.stopByUser(id, replacement.token)
            assertNull(app.repository.restore())
            assertFalse(app.dao.snoozes().any { it.subscriptionId == id })
            assertEquals(rule.copy(id = id), app.dao.get(id))
        } finally {
            app.repository.delete(id)
            app.dao.write(original ?: RuntimeSnapshotEntity())
            app.prefs.hideUntil(preferences.hiddenUntil)
            app.updateWidgets()
        }
    }

    @Test fun openingDuringDelayedWindowStartsOnlyEligibleRuleAndPreservesItsDeadline() = runBlocking<Unit> {
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val prefs = app.prefs.data.first()
        val original = app.dao.runtime()
        check(original?.isMonitoring != true && prefs.foregroundEnabled)
        val now = ZonedDateTime.now()
        val minute = now.hour * 60 + now.minute
        check(minute < 1438)
        val rule = SubscriptionEntity(name = "延迟补查", stationId = "sample", stationName = "测试",
            routeId = "2", routeName = "2路", segmentId = "2-0", repeatDaysBitmask = 127,
            skipCnHolidays = false, startTimeMinute = (minute - 1).coerceAtLeast(0),
            endTimeMinute = minOf(minute + 10, 1439), alertType = "OFF")
        // No job is queued for this insertion, exactly as after an OS force-stop.
        val id = app.dao.upsert(rule)
        fun jobs() = context.getSystemService(android.app.job.JobScheduler::class.java).allPendingJobs
            .filter { it.service.className == com.suzhou.bussentinel.scheduler.MonitorJobService::class.java.name }
        try {
            val resumed = requireNotNull(app.repository.resumeOnOpen())
            assertEquals(id, resumed.rule.id)
            assertFalse(resumed.snapshot.isTemporaryMode)
            assertEquals(app.calculator.activeEnd(resumed.rule, now), resumed.snapshot.monitorEndEpochMs)
            assertEquals(resumed.token, app.repository.resumeOnOpen()?.token)
            app.repository.rescheduleAll(clockChanged = true)
            assertEquals(resumed.token, app.repository.restore()?.token)
            assertEquals(3, jobs().size)
            app.repository.setForegroundEnabled(false)
            assertNull(app.repository.resumeOnOpen())
            assertTrue(jobs().isEmpty())
            app.repository.setForegroundEnabled(true)
            val restarted = requireNotNull(app.repository.resumeOnOpen())
            assertEquals(resumed.snapshot.monitorEndEpochMs, restarted.snapshot.monitorEndEpochMs)
            app.repository.stopByUser(id, restarted.token)
            assertNull(app.repository.resumeOnOpen())
            assertFalse(app.repository.onScheduledStart(id))
            assertEquals(1, jobs().size)
        } finally {
            app.repository.delete(id)
            app.repository.setForegroundEnabled(true)
            app.prefs.hideUntil(prefs.hiddenUntil)
            app.dao.write(original ?: RuntimeSnapshotEntity())
            app.updateWidgets()
        }
    }

    @Test fun packagedCalendarIsReadable() {
        val calendar = context.assets.open(HolidayCalendar.ASSET).bufferedReader().use {
            HolidayCalendar.fromJson(it.readText())
        }
        assertEquals(62, calendar.holidays.size)
        assertEquals(11, calendar.workdays.size)
    }
}

/** Online acceptance checks run explicitly against an isolated emulator. */
@RunWith(AndroidJUnit4::class)
class LiveCommuteTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val app = context.graph
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    private suspend fun liveRule(): SubscriptionEntity {
        val stations = app.api.search("苏州中心")
        val station = stations.first { it.stationName == "苏州中心北" && it.hint.isNotEmpty() }
        val routes = app.api.routes(station.stationId, station.longitude, station.latitude)
        val route = routes.first { it.segmentId.isNotBlank() && it.routeId.isNotBlank() }
        val matched = app.api.routes(station.stationId, station.longitude, station.latitude, route.segmentId)
        val verified = BusJson.match(matched, route.segmentId, route.routeId)
        assertNotNull(verified)
        assertTrue(verified!!.routeName.isNotBlank())
        return SubscriptionEntity(name = "定时集成验证", stationId = station.stationId, stationName = station.stationName,
            stationRoadHint = station.hint, stationLat = station.latitude, stationLng = station.longitude,
            routeName = route.label, routeId = route.routeId, segmentId = route.segmentId,
            endStation = route.endStation, skipCnHolidays = false, repeatDaysBitmask = 127,
            alertThreshold = 30, walkMinutes = 5)
    }

    @Test fun realEncryptedRoundTrip() = runBlocking {
        val rule = liveRule()
        assertFalse(rule.stationRoadHint.isBlank())
        assertNotNull(rule.stationLat)
        assertNotNull(rule.stationLng)
    }

    @Test fun closingIslandLeavesServiceAndRefreshRunningAndRejectsOldRecall() = runBlocking<Unit> {
        check(Build.HARDWARE in setOf("ranchu", "goldfish") && Settings.canDrawOverlays(context))
        val original = app.dao.runtime()
        check(original?.isMonitoring != true)
        val prefs = app.prefs.data.first()
        val rule = liveRule().copy(name = "灵动岛开关验证", isEnabled = false, alertType = "OFF", departureReminder = false)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        val id = app.dao.upsert(rule)
        val inset = FloatingPillController.occupiedTopPx
        fun card() = notifications.activeNotifications.firstOrNull { it.id == NotificationHelper.FOREGROUND_ID }?.notification
        suspend fun waitForCard(count: Int) = withTimeout(15_000) {
            while (card()?.actions?.size != count) delay(100)
            requireNotNull(card())
        }
        try {
            app.prefs.setIslandEnabled(true)
            assertTrue(BusMonitorService.send(context, BusMonitorService.TEMPORARY, id))
            val row = withTimeout(30_000) {
                app.dao.observeRuntime().filterNotNull().first { it.isMonitoring && it.lastSuccessEpochMs > 0 }
            }
            val recall = waitForCard(3).actions[1].actionIntent
            val edited = rule.copy(id = id, name = "下班", walkMinutes = 7,
                reminderMode = com.suzhou.bussentinel.domain.model.ReminderMode.VIBRATE)
            assertNull(app.repository.save(edited))
            assertEquals(edited, app.repository.restore()?.rule)
            withTimeout(8_000) {
                while (card()?.extras?.getCharSequence(android.app.Notification.EXTRA_TITLE)
                        ?.startsWith("下班 · ") != true) delay(100)
            }
            assertEquals(row.sessionStartEpochMs, app.repository.restore()?.token)
            assertEquals(row.monitorEndEpochMs, app.repository.restore()?.snapshot?.monitorEndEpochMs)
            withTimeout(5_000) { inset.first { it > 0 } }
            app.prefs.setIslandEnabled(false)
            val closed = waitForCard(2)
            withTimeout(5_000) { inset.first { it == 0 } }
            assertEquals(listOf("立即刷新", "结束临时"), closed.actions.map { it.title.toString() })
            recall.send()
            assertTrue(BusMonitorService.send(context, BusMonitorService.EXPAND, id, row.sessionStartEpochMs))
            closed.actions.first().actionIntent.send()
            val refreshed = withTimeout(25_000) {
                app.dao.observeRuntime().filterNotNull().first { it.lastSuccessEpochMs > row.lastSuccessEpochMs }
            }
            assertEquals(row.sessionStartEpochMs, refreshed.sessionStartEpochMs)
            assertTrue(refreshed.isMonitoring)
            assertEquals(0, inset.value)
            assertFalse(app.prefs.data.first().islandEnabled)
            assertEquals(2, card()?.actions?.size)
            app.prefs.setIslandEnabled(true)
            withTimeout(5_000) { inset.first { it > 0 } }
            waitForCard(3).actions.last().actionIntent.send()
            withTimeout(8_000) {
                while (app.dao.runtime()?.isMonitoring == true || card() != null || inset.value > 0) delay(100)
            }
            android.util.Log.i("BusAcceptance", "Island off: old recall ignored, live refresh OK. Reopened and stopped.")
        } finally {
            withContext(NonCancellable) {
                app.repository.delete(id)
                app.dao.write(original ?: RuntimeSnapshotEntity())
                app.prefs.setIslandEnabled(prefs.islandEnabled)
                app.prefs.hideUntil(prefs.hiddenUntil)
                scenario.close()
                app.updateWidgets()
            }
        }
    }

    @Test fun removingMainTaskKeepsPollingNotificationIslandAndRearUntilBoarding() = runBlocking<Unit> {
        check(Build.HARDWARE in setOf("ranchu", "goldfish") && Settings.canDrawOverlays(context))
        check(device.executeShellCommand("settings get global overlay_display_devices").trim() in setOf("", "null"))
        val prefs = app.prefs.data.first()
        val original = app.dao.runtime()
        check(original?.isMonitoring != true && prefs.foregroundEnabled)
        val rule = liveRule().copy(name = "任务移除验收", isEnabled = false, alertType = "OFF", departureReminder = false)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        val id = app.dao.upsert(rule)
        val rear = RearDisplays.visible
        val pill = FloatingPillController.occupiedTopPx
        fun card() = notifications.activeNotifications.singleOrNull {
            it.id == NotificationHelper.FOREGROUND_ID
        }?.notification
        try {
            app.prefs.setIslandEnabled(true)
            app.prefs.rear(true, 34, false)
            app.prefs.rearPersistent(true)
            device.executeShellCommand("settings put global overlay_display_devices 976x596/320")
            withTimeout(10_000) {
                while (RearDisplays.find(context) == null) delay(100)
            }
            assertTrue(BusMonitorService.send(context, BusMonitorService.TEMPORARY, id))
            val before = withTimeout(30_000) {
                app.dao.observeRuntime().filterNotNull().first { it.subscriptionId == id && it.lastSuccessEpochMs > 0 }
            }
            val token = before.sessionStartEpochMs
            val panel = withTimeout(12_000) { rear.filterNotNull().first { !it.preview } }.displayId
            withTimeout(5_000) { pill.first { it > 0 } }
            app.prefs.notificationTitle("上班车况")
            withTimeout(5_000) {
                while (card()?.extras?.getCharSequence(android.app.Notification.EXTRA_TITLE)
                        ?.startsWith("上班车况 · ") != true) delay(100)
            }
            // Android 10 can defer destruction of the main activity while
            // another display holds focus. Bring the launcher to display 0
            // first, as when entering the task switcher from the home screen.
            if (Build.VERSION.SDK_INT == 29) {
                device.executeShellCommand("input -d 0 keyevent KEYCODE_HOME")
                withTimeout(15_000) {
                    while (scenario.state == androidx.lifecycle.Lifecycle.State.RESUMED) delay(100)
                }
            }
            scenario.onActivity { it.finishAndRemoveTask() }
            withTimeout(20_000) {
                while (scenario.state != androidx.lifecycle.Lifecycle.State.DESTROYED) delay(100)
            }
            val removed = System.currentTimeMillis()
            val after = withTimeout(45_000) {
                app.dao.observeRuntime().filterNotNull().first { it.lastSuccessEpochMs > removed }
            }
            assertEquals(before.monitorEndEpochMs, after.monitorEndEpochMs)
            assertEquals(token, after.sessionStartEpochMs)
            assertEquals(token, app.runningMonitorToken)
            assertFalse(app.repository.mayResume(id, token))
            assertTrue(pill.value > 0)
            assertEquals(panel, rear.value?.displayId)
            assertEquals(false, rear.value?.preview)
            assertEquals(3, card()?.actions?.size)
            val manager = context.getSystemService(android.app.ActivityManager::class.java)
            assertFalse(manager.appTasks.any { it.taskInfo.baseActivity?.className == MainActivity::class.java.name })
            android.util.Log.i("BusAcceptance", "Main task removed. Later live poll, title, FGS, island, rear and original deadline verified.")
            requireNotNull(card()).actions.last().actionIntent.send()
            withTimeout(10_000) {
                while (app.runningMonitorToken != null || card() != null || pill.value > 0 || rear.value != null) delay(100)
            }
            assertFalse(app.repository.mayResume(id, token))
            assertNull(app.repository.restore())
            assertFalse(app.dao.snoozes().any { it.subscriptionId == id })
        } finally {
            app.repository.delete(id)
            scenario.close()
            device.executeShellCommand("settings delete global overlay_display_devices")
            app.prefs.rear(prefs.rearEnabled, prefs.cameraPercent, prefs.cameraOnRight)
            app.prefs.rearPersistent(prefs.rearPersistent)
            app.prefs.setIslandEnabled(prefs.islandEnabled)
            app.prefs.hideUntil(prefs.hiddenUntil)
            app.prefs.notificationTitle(prefs.notificationTitle)
            app.dao.write(original ?: RuntimeSnapshotEntity())
            app.updateWidgets()
        }
    }

    @Test fun interruptedServiceRecoversByJobWithoutExtendingOrReactivatingAfterPause() = runBlocking<Unit> {
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val original = app.dao.runtime()
        val prefs = app.prefs.data.first()
        check(original?.isMonitoring != true && prefs.foregroundEnabled)
        val rule = liveRule().copy(name = "恢复验收", isEnabled = false, alertType = "OFF", departureReminder = false)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        val id = app.dao.upsert(rule)
        fun shown() = notifications.activeNotifications.any { it.id == NotificationHelper.FOREGROUND_ID }
        try {
            app.prefs.setIslandEnabled(false)
            assertTrue(BusMonitorService.send(context, BusMonitorService.TEMPORARY, id))
            val row = withTimeout(30_000) {
                app.dao.observeRuntime().filterNotNull().first { it.subscriptionId == id && it.lastSuccessEpochMs > 0 }
            }
            val token = row.sessionStartEpochMs
            val end = row.monitorEndEpochMs
            assertEquals(token, app.runningMonitorToken)
            device.pressHome()
            // Stop the service alone. This precludes START_STICKY and leaves the real
            // scheduled job as the only way to resume. Never issue a restart in this test.
            assertTrue(context.stopService(android.content.Intent(context, BusMonitorService::class.java)))
            withTimeout(8_000) { while (app.runningMonitorToken != null || shown()) delay(100) }
            val lost = System.currentTimeMillis()
            assertTrue(app.repository.mayResume(id, token))
            assertFalse(app.repository.mayResume(id, token + 1))
            assertFalse(app.repository.mayResume(id + 1, token))
            val resumed = withTimeout(180_000) {
                app.dao.observeRuntime().filterNotNull().first { it.lastSuccessEpochMs > lost }
            }
            assertEquals(token, app.runningMonitorToken)
            assertEquals(token, resumed.sessionStartEpochMs)
            assertEquals(end, resumed.monitorEndEpochMs)
            assertTrue(resumed.isTemporaryMode)
            assertTrue(shown())
            assertEquals(0, FloatingPillController.occupiedTopPx.value)
            android.util.Log.i("BusAcceptance", "Job restored service and live query after ${resumed.lastSuccessEpochMs - lost} ms, no timer reset, island off.")
            app.repository.setForegroundEnabled(false)
            withTimeout(8_000) { while (app.runningMonitorToken != null || shown()) delay(100) }
            assertNull(app.repository.restore())
            assertFalse(app.repository.mayResume(id, token))
            assertFalse(app.repository.onScheduledStart(id))
            assertNull(app.repository.begin(id, temporary = true))
            app.repository.setForegroundEnabled(true)
            assertFalse(app.repository.mayResume(id, token))
            assertEquals(rule.copy(id = id), app.dao.get(id))
            assertNull(app.repository.restore())
            assertFalse(shown())
        } finally {
            app.repository.delete(id)
            scenario.close()
            app.prefs.setIslandEnabled(prefs.islandEnabled)
            app.prefs.hideUntil(prefs.hiddenUntil)
            app.repository.setForegroundEnabled(true)
            app.dao.write(original ?: RuntimeSnapshotEntity())
            app.updateWidgets()
        }
    }

    @Test fun directSignalInBackgroundWithNoActivityOrIsland() = runBlocking<Unit> {
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val prefs = app.prefs.data.first()
        val original = app.dao.runtime()
        check(original?.isMonitoring != true && prefs.foregroundEnabled)
        val rule = liveRule().copy(name = "后台出门验收", isEnabled = false, alertType = "OFF", departureReminder = false)
        val id = app.dao.upsert(rule)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            app.prefs.setIslandEnabled(false)
            assertTrue(BusMonitorService.send(context, BusMonitorService.TEMPORARY, id))
            val started = withTimeout(30_000) {
                app.dao.observeRuntime().filterNotNull().first { it.subscriptionId == id && it.lastSuccessEpochMs > 0 }
            }
            scenario.onActivity { it.finishAndRemoveTask() }
            withTimeout(10_000) {
                while (scenario.state != androidx.lifecycle.Lifecycle.State.DESTROYED) delay(100)
            }
            delay(1_000)
            assertEquals(started.sessionStartEpochMs, app.runningMonitorToken)
            assertEquals(0, FloatingPillController.occupiedTopPx.value)
            // Feed a deterministic ETA to the production reminder path. The real
            // foreground service above runs without any threshold of its own.
            val knock = rule.copy(id = id, departureReminder = true)
            val due = Polling.success(started.copy(departureNotifiedFirst = false, departureNotifiedSecond = false),
                knock, RouteDto(nearbyForecastStation = 2, predictArriveTime = 5), System.currentTimeMillis())
            assertEquals(DepartureTarget.FIRST, due.departure)
            assertTrue(withContext(Dispatchers.IO) { app.notifications.deliver(knock, due) })
            withTimeout(2_300) { while (!device.sentinelTrackRunning()) delay(70) }
            delay(3_400)
            assertFalse(device.sentinelTrackRunning())
            android.util.Log.i("BusAcceptance", "Background departure audio verified after task removal. " +
                "FGS active, no overlay, cards=${app.notifications.cardAllowed(departure = true)}")
        } finally {
            app.repository.delete(id)
            withTimeout(8_000) { while (app.runningMonitorToken != null) delay(100) }
            scenario.close()
            app.prefs.setIslandEnabled(prefs.islandEnabled)
            app.prefs.hideUntil(prefs.hiddenUntil)
            app.dao.write(original ?: RuntimeSnapshotEntity())
            app.updateWidgets()
        }
    }

    @Test fun realJobTakesOverAnEarlyTemporaryTripAndLeavesTheOriginalEndTime() = runBlocking<Unit> {
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val original = app.dao.runtime()
        val prefs = app.prefs.data.first()
        check(original?.isMonitoring != true && prefs.foregroundEnabled)
        val candidate = liveRule().copy(name = "临时转定时", alertType = "OFF", departureReminder = false)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        val now = ZonedDateTime.now()
        val start = now.plusSeconds(86).withSecond(0).withNano(0)
        val minute = start.hour * 60 + start.minute
        check(minute in 1..1436 && start.dayOfMonth == now.dayOfMonth)
        val rule = candidate.copy(startTimeMinute = minute, endTimeMinute = minute + 3)
        val id = app.dao.upsert(rule)
        try {
            app.repository.rescheduleAll()
            assertTrue(BusMonitorService.send(context, BusMonitorService.TEMPORARY, id))
            val temp = withTimeout(20_000) {
                app.dao.observeRuntime().filterNotNull().first {
                    it.subscriptionId == id && it.isTemporaryMode && it.lastSuccessEpochMs > 0
                }
            }
            fun ongoing() = notifications.activeNotifications.singleOrNull {
                it.id == NotificationHelper.FOREGROUND_ID
            }?.notification
            withTimeout(5_000) { while (ongoing()?.actions?.lastOrNull()?.title != "结束临时") delay(100) }
            val oldStop = requireNotNull(ongoing()).actions.last().actionIntent
            device.pressHome()
            val due = start.toInstant().toEpochMilli()
            val scheduled = withTimeout(160_000) {
                app.dao.observeRuntime().filterNotNull().first {
                    it.subscriptionId == id && it.isMonitoring && !it.isTemporaryMode && it.lastSuccessEpochMs >= due
                }
            }
            assertNotEquals(temp.sessionStartEpochMs, scheduled.sessionStartEpochMs)
            assertEquals(due + 180_000, scheduled.monitorEndEpochMs)
            withTimeout(10_000) {
                while (app.runningMonitorToken != scheduled.sessionStartEpochMs ||
                    ongoing()?.actions?.lastOrNull()?.title != "已上车(关)") delay(100)
            }
            oldStop.send()
            delay(900)
            assertEquals(scheduled.sessionStartEpochMs, app.repository.restore()?.token)
            assertFalse(app.dao.snoozes().any { it.subscriptionId == id })
            android.util.Log.i("BusAcceptance", "Temporary handoff at ${scheduled.sessionStartEpochMs - due} ms. " +
                "New poll, original end time and stale notification isolation verified.")
        } finally {
            app.repository.delete(id)
            withTimeout(10_000) { while (app.runningMonitorToken != null) delay(100) }
            scenario.close()
            app.prefs.hideUntil(prefs.hiddenUntil)
            app.dao.write(original ?: RuntimeSnapshotEntity())
            app.updateWidgets()
        }
    }

    @Test fun scheduledJobStartsAndEndsWhenAppIsInBackground() = runBlocking<Unit> {
        check(Build.HARDWARE in setOf("ranchu", "goldfish")) { "仅供独立模拟器验证" }
        check(Settings.canDrawOverlays(context) &&
            app.notifications.cardAllowed()) { "请在测试模拟器预先授予通知、悬浮窗权限" }
        check(app.dao.runtime()?.isMonitoring != true) { "请在空闲模拟器上运行" }
        val candidate = liveRule()
        val now = ZonedDateTime.now()
        val start = now.plusSeconds(72).withSecond(0).withNano(0)
        val minute = start.hour * 60 + start.minute
        check(minute in 1..1437 && start.dayOfMonth == now.dayOfMonth) { "不在跨天边界运行此验收" }
        // Isolate the legacy threshold-deduplication assertion from a later departure event.
        val scheduled = candidate.copy(startTimeMinute = minute, endTimeMinute = minute + 2, departureReminder = false)
        val conflicting = app.repository.save(scheduled)
        assertNull(conflicting, conflicting)
        val saved = app.dao.all().first { it.name == scheduled.name && it.createdAtEpochMs == scheduled.createdAtEpochMs }
        try {
            device.pressHome()
            val visibleWidget = device.wait(Until.hasObject(By.descContains("公交到站 · 盯车哨兵")), 3000)
            val due = start.toInstant().toEpochMilli()
            android.util.Log.i("BusAcceptance", "Scheduled ${hhmm(minute)} until ${hhmm(minute + 2)}")
            val first = withTimeout(165_000) {
                app.dao.observeRuntime().filterNotNull().first { it.isMonitoring && it.subscriptionId == saved.id }
            }
            assertFalse(first.isTemporaryMode)
            assertEquals(due + 120_000, first.monitorEndEpochMs)
            assertTrue("Outside scheduled window", first.sessionStartEpochMs in due until first.monitorEndEpochMs)
            android.util.Log.i("BusAcceptance", "Job start delay ${first.sessionStartEpochMs - due} ms, original deadline retained.")
            val updated = withTimeout(32_000) {
                app.dao.observeRuntime().filterNotNull().first { it.isMonitoring && it.lastSuccessEpochMs > 0 }
            }
            assertNotEquals("NO_DATA", updated.bus1Status)
            delay(950)
            val ongoing = notifications.activeNotifications.single { it.id == NotificationHelper.FOREGROUND_ID }
            assertEquals(3, ongoing.notification.actions.size)
            assertEquals(android.app.Notification.VISIBILITY_PUBLIC, ongoing.notification.visibility)
            if (visibleWidget) {
                assertTrue("桌面组件没有进入激活态", device.wait(
                    Until.hasObject(By.textContains("盯车中 · 定时集成验证")), 9000))
            }
            val firstAlert = notifications.activeNotifications.find { it.id == NotificationHelper.ALERT_ID }
            if (updated.alertedForCurrentBus) assertNotNull(firstAlert)
            android.util.Log.i("BusAcceptance", "Running: ${updated.bus1Status}, ${updated.bus1Minutes} min")
            withTimeout(50_000) {
                app.dao.observeRuntime().filterNotNull().first {
                    it.lastSuccessEpochMs > updated.lastSuccessEpochMs && it.isMonitoring
                }
            }
            if (firstAlert != null) {
                assertEquals(firstAlert.postTime, notifications.activeNotifications.single {
                    it.id == NotificationHelper.ALERT_ID
                }.postTime)
            }
            withTimeout(140_000) {
                app.dao.observeRuntime().filterNotNull().first { !it.isMonitoring }
            }
            val stopped = System.currentTimeMillis()
            assertTrue("Deadline exceeded", stopped in first.monitorEndEpochMs..(first.monitorEndEpochMs + 6000))
            withTimeout(5_000) {
                while (notifications.activeNotifications.any { it.id in 71..72 }) delay(100)
            }
            assertNotNull(app.calculator.next(saved, ZonedDateTime.now()))
            assertFalse(app.dao.snoozes().any { it.subscriptionId == saved.id })
            android.util.Log.i("BusAcceptance", "Stopped automatically. Notifications cleared.")
            if (visibleWidget) {
                assertTrue("停服后桌面卡片未休眠", device.wait(
                    Until.hasObject(By.textContains("休眠中")), 12_000))
                assertTrue("停服后桌面卡片未显示下次盯车", device.hasObject(By.textContains("下次盯车")))
                android.util.Log.i("BusAcceptance", "Launcher confirmed widget active -> idle with next schedule.")
            }
        } finally {
            withContext(NonCancellable) {
                app.repository.delete(saved.id)
                app.updateWidgets()
                delay(1500)
            }
        }
    }
}
