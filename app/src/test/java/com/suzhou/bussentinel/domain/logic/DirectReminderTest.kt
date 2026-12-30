package com.suzhou.bussentinel.domain.logic

import com.suzhou.bussentinel.data.api.RouteDto
import com.suzhou.bussentinel.data.local.RuntimeSnapshotEntity
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.domain.model.ReminderMode
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class DirectReminderTest {
    private val rule = SubscriptionEntity(id = 42, stationName = "星海广场首末站", walkMinutes = 5,
        alertType = "OFF", departureReminder = true)
    private val active = RuntimeSnapshotEntity(isMonitoring = true, subscriptionId = 42)
    private val waiting = RouteDto(nearbyForecastStation = -1, startStation = rule.stationName, leaveTime = "10:00")
    private val due = LocalDate.of(2026, 12, 30).atTime(9, 55).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    @Test fun bothAudioBurstsHavePcmDataAndFadeToSilence() {
        val data = CommuteChime.samples
        assertEquals(CommuteChime.RATE * CommuteChime.DURATION_MS / 1000, data.size)
        assertEquals(0, data.first().toInt())
        assertEquals(0, data.last().toInt())
        assertTrue(data.maxOf { abs(it.toInt()) } in 19_000..30_000)
        fun slice(start: Int, end: Int) =
            data.sliceArray(start * CommuteChime.RATE / 1000 until end * CommuteChime.RATE / 1000)
        assertTrue(slice(50, 230).count { abs(it.toInt()) > 500 } > 3_500)
        assertTrue(slice(2_200, 2_600).count { abs(it.toInt()) > 500 } > 7_000)
        assertTrue(slice(1_255, 1_470).all { it.toInt() == 0 })
    }

    @Test fun fourBoundedPulsesAndThreeExclusiveModes() {
        val pulses = CommuteChime.pulses
        assertEquals(8, pulses.size)
        assertEquals(0L, pulses.first())
        assertTrue(pulses.sum() in 2_500L..CommuteChime.DURATION_MS.toLong())
        assertTrue(pulses.filterIndexed { i, _ -> i % 2 == 1 }.all { it >= 400L })
        assertEquals(listOf(false to true, true to false, true to true),
            ReminderMode.entries.map { it.sound to it.vibrate })
    }

    @Test fun knownOriginFiresOncePerDepartureWithoutAnArrivalEstimate() {
        val earlier = Polling.success(active, rule, waiting, due - 1)
        assertNull(earlier.departure)
        val first = Polling.success(earlier.row, rule, waiting, due)
        assertEquals(DepartureTarget.ORIGIN, first.departure)
        assertFalse(first.alert)
        assertTrue(first.row.departureNotifiedFirst)
        assertNull(Polling.success(first.row.copy(), rule, waiting.copy(leaveTime = "10:00:00"), due + 20_000).departure)
        val next = waiting.copy(leaveTime = "10:15")
        val pending = Polling.success(first.row, rule, next, due + 15 * 60_000L - 1)
        assertFalse(pending.row.departureNotifiedFirst)
        assertEquals(DepartureTarget.ORIGIN, Polling.success(pending.row, rule, next, due + 15 * 60_000L).departure)
    }

    @Test fun stationNameAndPublishedDepartureAreMandatory() {
        for (other in listOf(waiting.copy(startStation = ""), waiting.copy(startStation = "其他站"),
            waiting.copy(leaveTime = null), waiting.copy(leaveTime = "25:10"), waiting.copy(nearbyForecastStation = null))) {
            assertNull(Polling.success(active, rule, other, due).departure)
        }
        assertNull(Polling.success(active, rule, waiting, due + 60_000L).departure)
        assertNull(Polling.success(active.copy(isMonitoring = false), rule, waiting, due).departure)
        assertNull(Polling.success(active, rule.copy(departureReminder = false), waiting, due).departure)
        assertNull(Polling.success(active, rule.copy(walkMinutes = 0), waiting, due).departure)
    }

    @Test fun firstScheduledBusAllowsLeavingBeforeThePublishedOperatingStart() {
        val first = waiting.copy(leaveTime = "10:00:15", startTime = "10:00")
        assertNull(Polling.success(active, rule, first, due + 14_999).departure)
        val blocked = Polling.success(active, rule, first, due + 15_000, departuresAllowed = false)
        assertFalse(blocked.row.departureNotifiedFirst)
        val sent = Polling.success(blocked.row, rule, first, due + 28_000)
        assertEquals(DepartureTarget.ORIGIN, sent.departure)
        assertNull(Polling.success(Polling.failure(sent.row).row, rule, first, due + 48_000).departure)
    }
}
