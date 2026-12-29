package com.suzhou.bussentinel.domain.logic

import com.suzhou.bussentinel.data.api.RouteDto
import com.suzhou.bussentinel.domain.model.BusArrivalStatus.*
import java.time.LocalTime
import org.junit.Assert.*
import org.junit.Test

class BusStateEvaluatorTest {
    private fun bus(stops: Int?, meters: Int?, minutes: Int?, at: String = "08:00") =
        BusStateEvaluator.arrival(stops, meters, minutes, LocalTime.parse(at), "05:30", "22:30", "08:15")
    private fun view(first: Int, second: Int? = 14, walk: Int = 5) = BusStateEvaluator.evaluate(
        RouteDto(nearbyForecastStation = 3, predictArriveTime = first,
            nearbyForecastStation2 = second?.let { 7 }, predictArriveTime2 = second), walk
    )

    @Test fun allSevenStatesAndText() {
        assertEquals(NO_DATA, bus(null, 10, 1).status)
        assertEquals(NOT_STARTED, bus(-1, 0, 0, "05:29").status)
        assertEquals("未运营 · 首班 05:30", bus(-1, 0, 0, "05:29").timeText)
        assertEquals(ENDED, bus(-1, 0, 0, "22:31").status)
        assertEquals(WAITING_DEPARTURE, bus(-1, 0, 0).status)
        assertEquals("待发 · 08:15发车", bus(-1, 0, 0).timeText)
        assertEquals(AT_STATION, bus(0, null, null).status)
        assertEquals(ARRIVING_SOON, bus(0, 30, 1).status)
        assertEquals(APPROACHING, bus(3, 1240, 6).status)
        assertEquals("6分 · 3站 · 1.2km", bus(3, 1240, 6).full)
        assertEquals("1分内 · 3站 · 100m内", bus(3, null, 0).full)
    }

    @Test fun serviceBoundariesAreInclusive() {
        for (at in listOf("05:30", "22:30")) assertEquals(WAITING_DEPARTURE, bus(-1, 0, 0, at).status)
        assertEquals("等待发车", BusStateEvaluator.arrival(-1, 0, 0, LocalTime.NOON, "bad", "").timeText)
    }

    @Test fun walkFiveBusSixLeavesOneMinute() {
        val state = view(6)
        assertEquals(1, state.leaveIn)
        assertTrue(state.urgent)
        assertEquals("还有 1 分出门!", state.advice)
        assertFalse(state.firstMissed)
    }

    @Test fun walkFiveBusThreeFocusesFourteen() {
        val state = view(3)
        assertTrue(state.firstMissed)
        assertTrue(state.focusSecond)
        assertSame(state.second, state.focused)
        assertEquals(9, state.leaveIn)
        assertFalse(state.urgent)
        assertTrue(state.compact.contains("下班 14分"))
    }

    @Test fun urgencyIncludesZeroAndTwoAndAppliesToSecond() {
        assertEquals("现在出门!", view(5).advice)
        assertTrue(view(7).urgent)
        assertFalse(view(8).urgent)
        assertTrue(view(2, 7).urgent)
        assertFalse(view(2, 4).urgent)
        assertEquals(0, bus(0, 40, 9).effectiveMinutes)
    }

    @Test fun walkingDisabledKeepsFirst() {
        val state = view(1, walk = 0)
        assertSame(state.first, state.focused)
        assertFalse(state.firstMissed)
        assertNull(state.leaveIn)
        assertEquals("", state.advice)
    }

    @Test fun oneDepartureDoesNotProduceTwoForecasts() {
        for (second in listOf(-1, null)) {
            val route = RouteDto(nearbyForecastStation = -1, nearbyForecastStation2 = second,
                leaveTime = "13:00", startTime = "06:30", endTime = "19:30")
            val waiting = BusStateEvaluator.evaluate(route, 5, LocalTime.NOON)
            assertEquals(WAITING_DEPARTURE, waiting.first.status)
            assertEquals("待发 · 13:00发车", waiting.first.timeText)
            assertEquals("暂无预报", waiting.secondLine)
            assertEquals("暂无预报", waiting.secondFull)
            val moving = BusStateEvaluator.evaluate(route.copy(nearbyForecastStation = 3, predictArriveTime = 6),
                5, LocalTime.NOON)
            assertTrue(moving.secondLine.contains("13:00"))
        }
    }

    @Test fun waitingForDepartureReplacesMissingSecond() {
        val state = BusStateEvaluator.evaluate(RouteDto(nearbyForecastStation = 0, leaveTime = "08:15"), 5)
        assertEquals("待发 08:15", state.compact)
        assertTrue(state.firstMissed)
    }
}
