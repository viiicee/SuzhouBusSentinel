package com.suzhou.bussentinel.overlay

import com.suzhou.bussentinel.data.api.RouteDto
import com.suzhou.bussentinel.domain.logic.Polling
import com.suzhou.bussentinel.data.local.RuntimeSnapshotEntity
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.service.XiaomiIsland
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class IslandContentTest {
    private val rule = SubscriptionEntity(id = 1, stationName = "苏州中心南", routeName = "814")
    private val live = RuntimeSnapshotEntity(subscriptionId = 1, bus1Status = "APPROACHING",
        bus1Minutes = 12, bus1Stations = 6, lastSuccessEpochMs = 123, monitorEndEpochMs = 100_000L)

    @Test fun loadingOrFailedQueriesNeverAdvertiseAStaleArrival() {
        val initial = IslandContent.create(rule, live.copy(lastSuccessEpochMs = 0L))
        assertEquals("查询中", initial.eta)
        val retry = IslandContent.create(rule, live.copy(bus1Minutes = 6, consecutiveFailures = 1))
        assertEquals("重试中", retry.eta)
        assertFalse(retry.urgent)
        assertFalse(retry.title.contains("6分"))
        assertEquals("暂无信息", IslandContent.create(rule, live.copy(bus1Status = "NO_DATA")).eta)
    }

    @Test fun handlesFirstBusUrgencyPendingDepartureAndTimeWithSeconds() {
        val normal = IslandContent.create(rule, live)
        assertEquals("814路", normal.route)
        assertEquals("12分", normal.eta)
        val missed = live.copy(bus1Minutes = 3, bus2Status = "APPROACHING", bus2Minutes = 14)
        assertEquals("3分", IslandContent.create(rule, missed).eta)
        assertEquals("3分", IslandContent.create(rule.copy(walkMinutes = 0), missed).eta)
        val urgent = IslandContent.create(rule, live.copy(bus1Minutes = 6))
        assertTrue(urgent.urgent)
        assertTrue(urgent.eta.contains("出门"))
        assertFalse(IslandContent.create(rule, missed.copy(bus2Minutes = 5)).urgent)
        val waiting = live.copy(bus1Status = "WAITING_DEPARTURE", leaveTimeText = "08:23:00")
        assertEquals("08:23", IslandContent.create(rule, waiting).eta)
        assertEquals("3分", IslandContent.create(rule, live.copy(bus1Minutes = 3, leaveTimeText = "08:23")).eta)
        assertEquals("已进站", IslandContent.create(rule, live.copy(bus1Status = "AT_STATION")).eta)
    }

    @Test fun walkingAdviceForTheSecondBusNeverReplacesTheFirst() {
        for (minutes in listOf(5, 6, 7, 14)) {
            val missed = live.copy(bus1Minutes = 3, bus1Stations = 2, bus2Status = "APPROACHING",
                bus2Minutes = minutes, bus2Stations = 7, leaveTimeText = "08:23")
            val info = IslandContent.create(rule.copy(walkMinutes = 5), missed)
            assertEquals("3分", info.eta)
            assertEquals("3分 · 2站", info.compact)
            assertEquals("814路 · 3分 · 2站", info.title)
            assertTrue(info.description.contains("可能赶不上"))
            assertTrue(info.description.contains("下一班 ${minutes}分"))
            assertTrue(info.live)
            assertFalse(info.urgent)
        }
    }

    @Test fun tracksTheFirstBusThroughArrivalUntilTheFeedRotates() {
        var row = live
        fun receive(minutes: Int, stops: Int, meters: Int, next: Int, eta: String, compact: String) {
            val feed = RouteDto(nearbyForecastStation = stops, nearbyForecastDistance = meters,
                predictArriveTime = minutes, nearbyForecastStation2 = 9, predictArriveTime2 = next)
            row = Polling.success(row, rule, feed, row.lastSuccessEpochMs + 15_000L).row
            val info = IslandContent.create(rule, row)
            assertEquals(eta, info.eta)
            assertEquals(compact, info.compact)
            assertFalse(info.urgent)
            val p = params(row)
            assertEquals("814路 · $eta", p.getValue("ticker").jsonPrimitive.content)
            assertEquals(p.getValue("ticker"), p.getValue("aodTitle"))
            val big = p.getValue("param_island").jsonObject.getValue("bigIslandArea").jsonObject
            assertEquals(eta, big.getValue("textInfo").jsonObject.getValue("title").jsonPrimitive.content)
            assertEquals(info.title, p.getValue("baseInfo").jsonObject.getValue("title").jsonPrimitive.content)
        }
        receive(3, 2, 800, 14, "3分", "3分 · 2站")
        receive(0, 1, 130, 12, "1分内", "1分内 · 1站")
        receive(0, 0, 51, 11, "快进站", "即将进站")
        receive(0, 0, 0, 11, "已进站", "已进站")
        receive(0, 0, 0, 10, "已进站", "已进站")
        receive(10, 6, 3100, 23, "10分", "10分 · 6站")
    }

    @Test fun departureTimeOnlyTakesOverAfterTheApproachingBusIsGone() {
        val feed = RouteDto(nearbyForecastStation = 0, nearbyForecastDistance = 0, predictArriveTime = 0,
            leaveTime = "08:23:00", nearbyForecastStation2 = -1)
        val stopped = Polling.success(live, rule, feed, 1_000L).row
        val waiting = Polling.success(stopped, rule, feed.copy(nearbyForecastStation = -1), 16_000L).row
        assertEquals("已进站", IslandContent.create(rule, stopped).eta)
        assertEquals("08:23", IslandContent.create(rule, waiting).eta)
        assertEquals("待发 08:23", IslandContent.create(rule, waiting).compact)
        assertFalse(IslandContent.create(rule, waiting).live)
    }

    @Test fun failuresAndMissingFirstBusDoNotPromoteSecondBus() {
        var row = live.copy(bus1Minutes = 3, bus2Status = "APPROACHING", bus2Minutes = 6, bus2Stations = 4)
        repeat(3) {
            row = Polling.failure(row).row
            val info = IslandContent.create(rule, row)
            assertEquals("重试中", info.eta)
            assertFalse(info.urgent || info.live)
            assertFalse(info.title.contains("6分"))
        }
        assertTrue(row.isStale)
        for (feed in listOf(RouteDto(), RouteDto(nearbyForecastStation2 = 4, predictArriveTime2 = 6))) {
            val info = IslandContent.create(rule, Polling.success(row, rule, feed, 20_000L).row)
            assertEquals("暂无信息", info.eta)
            assertFalse(info.urgent || info.live)
            assertFalse(info.compact.contains("6分"))
        }
    }

    @Test fun nativeModeRequiresBothProtocolAndPermission() {
        assertFalse(XiaomiIsland.Support(2, true).available)
        assertFalse(XiaomiIsland.Support(3, false).available)
        assertTrue(XiaomiIsland.Support(3, true).available)
    }

    private fun params(row: RuntimeSnapshotEntity = live) =
        Json.parseToJsonElement(XiaomiIsland.payload(rule, row, 10_000L)).jsonObject.getValue("param_v2").jsonObject

    @Test fun templateHasSeparateRouteAndArrivalAndReferencesNotificationResources() {
        val p = params()
        assertEquals(1, p.getValue("protocol").jsonPrimitive.int)
        assertEquals("bus", p.getValue("business").jsonPrimitive.content)
        assertFalse(p.getValue("filterWhenNoPermission").jsonPrimitive.boolean)
        val island = p.getValue("param_island").jsonObject
        val big = island.getValue("bigIslandArea").jsonObject
        val left = big.getValue("imageTextInfoLeft").jsonObject
        assertEquals("814路", left.getValue("textInfo").jsonObject.getValue("title").jsonPrimitive.content)
        assertEquals("12分", big.getValue("textInfo").jsonObject.getValue("title").jsonPrimitive.content)
        for (image in listOf(left, island.getValue("smallIslandArea").jsonObject)) {
            assertEquals(XiaomiIsland.BUS, image.getValue("picInfo").jsonObject.getValue("pic").jsonPrimitive.content)
        }
        val action = p.getValue("hintInfo").jsonObject.getValue("actionInfo").jsonObject
        assertEquals(XiaomiIsland.STOP, action.getValue("action").jsonPrimitive.content)
    }

    @Test fun templateUsesSecondsForTheIslandButMinutesForNotifications() {
        for ((remaining, expected) in listOf(-1L to 1, 1L to 1, 60_001L to 61, 90_000L to 90, 99_999_999L to 10800)) {
            val p = params(live.copy(monitorEndEpochMs = 10_000L + remaining))
            assertEquals((expected + 59) / 60, p.getValue("timeout").jsonPrimitive.int)
            assertEquals(expected, p.getValue("param_island").jsonObject.getValue("islandTimeout").jsonPrimitive.int)
        }
    }

    @Test fun unusualRouteAndStationStringsStayWithinTheLocalProtocolBudget() {
        val big = "临时公交线路（加班车）".repeat(200)
        val raw = XiaomiIsland.payload(rule.copy(routeName = big, stationName = big), live, 0)
        assertTrue(raw.toByteArray().size <= 3072)
        assertTrue(Json.parseToJsonElement(raw).jsonObject.containsKey("param_v2"))
    }
}
