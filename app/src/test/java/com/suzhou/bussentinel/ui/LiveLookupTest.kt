package com.suzhou.bussentinel.ui

import com.suzhou.bussentinel.data.api.*
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import java.net.UnknownHostException
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveLookupTest {
    private val north = StationDto("s1", "东门", 31.31, 120.68, "东路", "北")
    private val south = north.copy(stationId = "s2", stationDirect = "南")
    private val first = RouteDto("9", "9", "9-a", endStation = "火车站", predictArriveTime = 3)
    private val reverse = first.copy(segmentId = "9-b", endStation = "汽车南站")
    private val other = RouteDto("90", "90路(南门=>北门)", "90-b", endStation = "北门")
    private val rule = SubscriptionEntity().withTarget(north, first)

    private inner class Fake : BusApi {
        val searches = mutableListOf<String>()
        val requests = mutableListOf<String>()
        var searchBlock: suspend (String) -> List<StationDto> = { listOf(north, south) }
        var routesBlock: suspend (String) -> List<RouteDto> = { listOf(first, reverse, other) }

        override suspend fun search(name: String): List<StationDto> {
            searches.add(name)
            return searchBlock(name)
        }

        override suspend fun routes(stationId: String, lng: Double?, lat: Double?, segmentId: String?): List<RouteDto> {
            assertEquals(north.longitude, lng)
            assertEquals(north.latitude, lat)
            assertNull(segmentId)
            requests.add(stationId)
            return routesBlock(stationId)
        }
    }

    private val api = Fake()
    private fun TestScope.lookup() =
        LiveLookup(backgroundScope, { api }, StandardTestDispatcher(testScheduler)) { 1_000L + currentTime }

    @Test fun searchTrimsAndDoesNotStartRoutePollingUntilTheStationIsChosen() = runTest {
        val board = lookup()
        board.setVisible(true)
        board.search("  ")
        runCurrent()
        assertTrue(api.searches.isEmpty())
        board.search("  东门  ")
        advanceTimeBy(50_000)
        assertEquals(listOf("东门"), api.searches)
        assertEquals(listOf(north, south), board.state.value.stations)
        assertTrue(api.requests.isEmpty())
        board.select(south)
        runCurrent()
        assertEquals(listOf("s2"), api.requests)
        board.changeStation()
        advanceTimeBy(50_000)
        assertNull(board.state.value.station)
        assertEquals(listOf(north, south), board.state.value.stations)
        assertEquals(1, api.requests.size)
    }

    @Test fun onlyVisibleBoardRefreshesAndManualRefreshRestartsTheInterval() = runTest {
        val board = lookup()
        board.open(rule)
        advanceTimeBy(20_000)
        assertTrue(api.requests.isEmpty())
        board.setVisible(true)
        board.setVisible(true)
        advanceTimeBy(14_999)
        assertEquals(1, api.requests.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, api.requests.size)
        advanceTimeBy(5_000)
        board.refresh()
        runCurrent()
        assertEquals(3, api.requests.size)
        advanceTimeBy(14_999)
        assertEquals(3, api.requests.size)
        board.setVisible(false)
        advanceTimeBy(60_000)
        assertEquals(3, api.requests.size)
        board.setVisible(true)
        runCurrent()
        assertEquals(4, api.requests.size)
        assertEquals(1_000L + currentTime, board.state.value.updatedAt)
    }

    @Test fun staleRepliesCannotReplaceAnotherStationOrAnEditedQuery() = runTest {
        val board = lookup()
        board.setVisible(true)
        api.searchBlock = { withContext(NonCancellable) { delay(500); listOf(north) } }
        board.search("东")
        runCurrent()
        board.changeQuery("城南")
        advanceTimeBy(1_000)
        assertEquals(LookupState(query = "城南"), board.state.value)
        api.routesBlock = { id ->
            if (id == "s1") withContext(NonCancellable) { delay(8_000); listOf(first) } else listOf(reverse)
        }
        board.select(north)
        runCurrent()
        board.select(south)
        advanceTimeBy(9_000)
        assertEquals(south, board.state.value.station)
        assertEquals(listOf(reverse), board.state.value.visibleRoutes)
        assertNull(board.state.value.error)
    }

    @Test fun shortcutNeverSubstitutesOppositeDirectionAndFilteringIsLocal() = runTest {
        val board = lookup()
        board.open(rule)
        board.setVisible(true)
        runCurrent()
        assertEquals(listOf(first), board.state.value.visibleRoutes)
        assertEquals("东路 · 北", board.state.value.station?.hint)
        api.routesBlock = { listOf(reverse, other) }
        board.refresh()
        runCurrent()
        assertTrue(board.state.value.visibleRoutes.isEmpty())
        board.filter(" 9路 ")
        assertEquals(listOf(reverse), board.state.value.visibleRoutes)
        board.filter("北门")
        assertEquals(listOf(other), board.state.value.visibleRoutes)
        board.filter("9")
        assertEquals(listOf(reverse, other), board.state.value.visibleRoutes)
        board.filter("无此站")
        assertTrue(board.state.value.visibleRoutes.isEmpty())
        board.filter("")
        assertEquals(2, board.state.value.visibleRoutes.size)
        assertEquals(2, api.requests.size)
        board.changeStation()
        runCurrent()
        assertEquals(listOf("东门"), api.searches)
        assertNull(board.state.value.target)
    }

    @Test fun errorKeepsLastSuccessfulUpdateAndCanRecoverWithoutLosingTheFilter() = runTest {
        val board = lookup()
        board.setVisible(true)
        board.select(north)
        runCurrent()
        board.filter("9路")
        val initial = board.state.value
        api.routesBlock = { throw UnknownHostException() }
        advanceTimeBy(15_001)
        val failed = board.state.value
        assertEquals(initial.routes, failed.routes)
        assertEquals(initial.updatedAt, failed.updatedAt)
        assertTrue(failed.error.orEmpty().contains("检查网络"))
        api.routesBlock = { listOf(first, first, RouteDto(), other) }
        board.refresh()
        runCurrent()
        val fresh = board.state.value
        assertNull(fresh.error)
        assertEquals(listOf(first, other), fresh.routes)
        assertEquals(listOf(first), fresh.visibleRoutes)
        assertEquals(1_000L + currentTime, fresh.updatedAt)
        api.routesBlock = { emptyList() }
        advanceTimeBy(15_001)
        assertTrue(board.state.value.routes.isEmpty())
        assertNull(board.state.value.error)
    }

    @Test fun leavingCancelsAnInFlightRequestAndReturningRestartsItOnlyOnce() = runTest {
        val board = lookup()
        var cancellations = 0
        api.routesBlock = { try { awaitCancellation() } finally { cancellations++ } }
        board.setVisible(true)
        board.select(north)
        runCurrent()
        board.refresh()
        board.refresh()
        advanceTimeBy(20_000)
        assertEquals(1, api.requests.size)
        board.setVisible(false)
        runCurrent()
        assertEquals(1, cancellations)
        api.routesBlock = { listOf(first) }
        board.setVisible(true)
        runCurrent()
        assertEquals(2, api.requests.size)
        assertEquals(listOf(first), board.state.value.routes)
    }

    @Test fun recentPlatformsAreInMemoryDistinctBoundedAndClearable() = runTest {
        val board = lookup()
        val third = south.copy(stationId = "s3")
        val fourth = south.copy(stationId = "s4")
        for (station in listOf(north, south, third, north, fourth)) {
            board.select(station)
            assertTrue(board.backToSearch())
        }
        assertEquals(listOf(fourth, north, third), board.recentStations.value)
        board.open(rule)
        assertFalse(board.backToSearch())
        assertEquals(north, board.recentStations.value.first())
        board.open()
        board.shortcut(rule)
        assertTrue(board.backToSearch())
        assertEquals(LookupState(), board.state.value)
        assertTrue(lookup().recentStations.value.isEmpty())
        board.clearRecent()
        assertTrue(board.recentStations.value.isEmpty())
        assertTrue(api.requests.isEmpty())
    }

    @Test fun searchFailureAndEmptyResultAreDistinctAndRetryable() = runTest {
        val board = lookup()
        board.setVisible(true)
        api.searchBlock = { throw BusResponseException("请稍后再试") }
        board.search("东门")
        runCurrent()
        assertEquals("请稍后再试", board.state.value.error)
        api.searchBlock = { emptyList() }
        board.refresh()
        runCurrent()
        assertTrue(board.state.value.searched)
        assertTrue(board.state.value.stations.isEmpty())
        assertNull(board.state.value.error)
        assertEquals(listOf("东门", "东门"), api.searches)
    }

    @Test fun deduplicateShortcutRulesMergesSameStationAndSegmentOnly() {
        val morning = rule.copy(id = 1, name = "工作日上班")
        val weekend = rule.copy(id = 2, name = "周末出行")
        val evening = rule.copy(id = 3, name = "加班")
        val oppositeDir = SubscriptionEntity(id = 4, name = "下班").withTarget(north, reverse)
        val otherStop = SubscriptionEntity(id = 5, name = "另一站").withTarget(south, first)

        val twoMerged = deduplicateShortcutRules(listOf(morning, weekend, oppositeDir, otherStop))
        assertEquals(3, twoMerged.size)
        assertEquals("工作日上班 / 周末出行", twoMerged[0].name)
        assertEquals(oppositeDir.id, twoMerged[1].id)
        assertEquals(otherStop.id, twoMerged[2].id)

        val threeMerged = deduplicateShortcutRules(listOf(morning, weekend, evening))
        assertEquals(1, threeMerged.size)
        assertEquals("工作日上班 / 周末出行 等3个订阅", threeMerged[0].name)
    }
}
