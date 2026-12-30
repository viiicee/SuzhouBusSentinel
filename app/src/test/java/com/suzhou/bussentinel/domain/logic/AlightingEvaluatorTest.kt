package com.suzhou.bussentinel.domain.logic

import com.suzhou.bussentinel.data.api.RealtimeBusDto
import org.junit.Assert.*
import org.junit.Test

class AlightingEvaluatorTest {
    private val baseSession = AlightingSession(
        routeName = "89路",
        segmentId = "seg-89",
        busNo = "404174",
        busName = "苏E01002D",
        targetStationId = "st-10",
        targetStationName = "星海广场",
        targetStationSort = 10,
        leadStations = 1,
    )

    @Test
    fun alertsOnceWhenWithinLeadStationsAndAutoStopsAfterPassing() {
        val far = AlightingEvaluator.evaluate(
            baseSession,
            listOf(RealtimeBusDto(busNo = "404174", busName = "苏E01002D", arriveStationNo = 7, arriveStationName = "第7站")),
        )
        assertFalse(far.shouldAlertNow)
        assertFalse(far.shouldAutoStop)
        assertEquals(3, far.session.remainingStations)

        val near = AlightingEvaluator.evaluate(
            far.session,
            listOf(RealtimeBusDto(busNo = "404174", busName = "苏E01002D", arriveStationNo = 9, arriveStationName = "第9站")),
        )
        assertTrue(near.shouldAlertNow)
        assertTrue(near.session.alerted)
        assertEquals(1, near.session.remainingStations)

        // Arriving at stop 10 does not re-fire the alert
        val arrived = AlightingEvaluator.evaluate(
            near.session,
            listOf(RealtimeBusDto(busNo = "404174", busName = "苏E01002D", arriveStationNo = 10, arriveStationName = "星海广场")),
        )
        assertFalse(arrived.shouldAlertNow)
        assertTrue(arrived.session.arrived)
        assertFalse(arrived.shouldAutoStop)

        // Passing stop 10 triggers auto-stop
        val passed = AlightingEvaluator.evaluate(
            arrived.session,
            listOf(RealtimeBusDto(busNo = "404174", busName = "苏E01002D", arriveStationNo = 11, arriveStationName = "第11站")),
        )
        assertTrue(passed.shouldAutoStop)
    }
}
