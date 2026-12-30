package com.suzhou.bussentinel

import android.content.Context
import android.os.Build
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.suzhou.bussentinel.data.local.*
import com.suzhou.bussentinel.domain.model.hhmm
import com.suzhou.bussentinel.ui.*
import java.time.ZonedDateTime
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

/** A real online AVD. Only the rule created by the test may be removed. */
@RunWith(AndroidJUnit4::class)
class LiveLookupFlowTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app = ApplicationProvider.getApplicationContext<Context>().graph
    private val dao = app.dao
    private lateinit var vm: MainViewModel
    private lateinit var prefs: UserPrefs
    private var created: Long? = null
    private var initial: RuntimeSnapshotEntity? = null

    @Before fun setup() {
        check(Build.HARDWARE in listOf("ranchu", "goldfish"))
        vm = ui.runOnIdle { ViewModelProvider(ui.activity)[MainViewModel::class.java] }
        runBlocking {
            initial = dao.runtime()
            prefs = app.prefs.data.first()
            check(initial?.isMonitoring != true && prefs.foregroundEnabled)
        }
    }

    @After fun cleanup() {
        val id = created ?: return
        runBlocking {
            app.repository.delete(id)
            withTimeout(8_000) { while (app.runningMonitorToken != null) delay(80) }
            dao.write(initial ?: RuntimeSnapshotEntity())
            app.prefs.hideUntil(prefs.hiddenUntil)
            app.updateWidgets()
        }
    }

    private fun tap(label: String) {
        ui.waitUntil(18_000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodesWithText(label).onFirst().performClick()
    }

    private fun tapOnHome(label: String) {
        ui.waitUntil(8_000) { ui.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(label))
        tap(label)
    }

    private fun back() {
        ui.onNodeWithContentDescription("返回").performClick()
        ui.waitForIdle()
    }

    private fun board() {
        ui.waitUntil(20_000) { ui.onAllNodesWithTag("board-time").fetchSemanticsNodes().isNotEmpty() }
        ui.waitForIdle()
        ui.onAllNodesWithText("最近").onFirst().assertIsDisplayed()
    }

    private fun createRule(inWindow: Boolean): SubscriptionEntity = runBlocking {
        val station = app.api.search("苏州中心").first { it.stationName == "苏州中心北" }
        val route = app.api.routes(station.stationId, station.longitude, station.latitude).first {
            it.segmentId.isNotBlank() && it.routeId.isNotBlank()
        }
        val now = ZonedDateTime.now()
        val start = now.hour * 60 + now.minute + if (inWindow) 0 else 12
        check(start <= 1424)
        val rule = SubscriptionEntity(name = "查车和定时验收", alertType = "OFF", enableFloatingPill = false,
            startTimeMinute = start, endTimeMinute = start + 15, skipCnHolidays = false, repeatDaysBitmask = 127)
            .withTarget(station, route)
        val id = dao.upsert(rule)
        created = id
        if (inWindow) dao.snooze(SnoozedDate(id, now.toLocalDate().toString()))
        app.repository.rescheduleAll()
        rule.copy(id = id)
    }

    @Test fun stationSearchFilterRefreshAndDraftDoNotWriteOrStartMonitoring() {
        val rules = runBlocking { dao.all() }
        val dates = runBlocking { dao.snoozes() }
        tap("实时查车")
        tap("苏州中心")
        tap("苏州中心北")
        board()
        val initialTime = requireNotNull(vm.lookup.state.value.updatedAt)
        val route = vm.lookup.state.value.routes.first()
        val station = requireNotNull(vm.lookup.state.value.station)
        val filter = ui.onNodeWithTag("route-filter")
        filter.performTextInput("无此线路")
        ui.onNodeWithText("没有匹配的线路").assertIsDisplayed()
        filter.performTextReplacement(route.endStation.ifBlank { route.label })
        filter.performImeAction()
        val selected = vm.lookup.state.value.visibleRoutes.first()
        ui.onNodeWithContentDescription("刷新车况").performClick()
        ui.waitUntil(20_000) { (vm.lookup.state.value.updatedAt ?: 0L) > initialTime }
        tap("添加订阅")
        ui.runOnIdle {
            assertEquals(Page.EDIT, vm.page)
            assertEquals(station.stationId, vm.draft.stationId)
            assertEquals(selected.segmentId, vm.draft.segmentId)
            assertEquals(0L, vm.draft.id)
        }
        back()
        board()
        assertEquals(selected.segmentId, vm.lookup.state.value.visibleRoutes.first().segmentId)
        back()
        ui.onNodeWithText("选择上车站台").assertExists()
        back()
        ui.runOnIdle { assertEquals(Page.HOME, vm.page) }
        tap("实时查车")
        ui.onNodeWithText("最近查看").assertIsDisplayed()
        tap(station.stationName)
        board()
        assertEquals(station.stationId, vm.lookup.state.value.station?.stationId)
        back()
        tap("清空")
        ui.onNodeWithText("最近查看").assertDoesNotExist()
        back()
        runBlocking {
            assertEquals(initial, dao.runtime())
            assertEquals(rules, dao.all())
            assertEquals(dates, dao.snoozes())
            assertNull(app.runningMonitorToken)
        }
    }

    @Test fun shortcutAndLookupDuringTemporaryMonitoringLeaveTodaysPlanIntact() {
        val rule = createRule(inWindow = false)
        tapOnHome("立即临时盯车")
        ui.waitUntil(12_000) { app.runningMonitorToken != null }
        val first = runBlocking { requireNotNull(dao.runtime()) }
        assertTrue(first.isTemporaryMode)
        tapOnHome("查车")
        board()
        assertEquals(rule.segmentId, vm.lookup.state.value.visibleRoutes.single().segmentId)
        tap("查看全站线路")
        ui.onNodeWithTag("route-filter").assertIsDisplayed()
        tap("换站")
        ui.waitUntil(20_000) { vm.lookup.state.value.stations.isNotEmpty() }
        ui.onNodeWithContentDescription("清空站名").performClick()
        tap("星海广场")
        tap("星海广场首末站")
        board()
        val during = runBlocking { requireNotNull(dao.runtime()) }
        assertEquals(first.sessionStartEpochMs, app.runningMonitorToken)
        assertEquals(first.sessionStartEpochMs, during.sessionStartEpochMs)
        assertEquals(first.monitorEndEpochMs, during.monitorEndEpochMs)
        back()
        back()
        tapOnHome("结束临时盯车")
        ui.waitUntil(8_000) { app.runningMonitorToken == null }
        val expected = "下次定时盯车 今天 ${hhmm(rule.startTimeMinute)}"
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(expected))
        ui.onNodeWithText(expected).assertIsDisplayed()
        assertFalse(runBlocking { dao.snoozes().any { it.subscriptionId == rule.id } })
        assertEquals(rule, runBlocking { dao.get(rule.id) })
    }

    @Test fun restoreButtonResumesTheOriginalWindowEvenAfterAnotherStop() {
        val rule = createRule(inWindow = true)
        val due = app.calculator.activeEnd(rule, ZonedDateTime.now())
        repeat(2) {
            tapOnHome("恢复今日计划")
            ui.waitUntil(12_000) { app.runningMonitorToken != null }
            val current = runBlocking { requireNotNull(dao.runtime()) }
            assertFalse(current.isTemporaryMode)
            assertEquals(due, current.monitorEndEpochMs)
            tapOnHome("已上车 · 停止")
            ui.waitUntil(10_000) { app.runningMonitorToken == null }
            assertTrue(runBlocking { dao.snoozes().any { it.subscriptionId == rule.id } })
        }
    }
}
