package com.suzhou.bussentinel.data.api

import org.junit.Assert.*
import org.junit.Test

class RouteMapDtoParserTest {
    @Test
    fun parsesRouteStatDataSampleAndMatchesSegmentWithFallback() {
        val sampleJson = """
            {
              "status": true,
              "items": [
                {
                  "segmentId": "35159BBD-E0B6-C1AA-CF4F-A8248EED42C0",
                  "routeId": "000089",
                  "routeName": "89",
                  "startStation": "星海广场首末站",
                  "endStation": "龙道浜②",
                  "linepath": [
                    { "longitude": 120.60484, "latitude": 31.405027 },
                    { "longitude": "120.60512", "latitude": "31.404810" }
                  ],
                  "stations": [
                    {
                      "stationId": "ae52f7ec-85e5-6f11-ae30-3528e891082b",
                      "stationName": "龙道浜",
                      "stationRoad": "金砖路",
                      "stationDirect": "南",
                      "longitude": 120.60336,
                      "latitude": 31.40491,
                      "stationSort": 1,
                      "tempCancelStop": 0
                    },
                    {
                      "stationId": 9951,
                      "stationName": "采莲路富元路南",
                      "stationRoad": "采莲路",
                      "stationDirect": "南",
                      "longitude": "120.62043",
                      "latitude": "31.403175",
                      "stationSort": "4",
                      "tempCancelStop": "1"
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val items = BusJson.routeStats(sampleJson)
        assertEquals(1, items.size)

        val matched = BusJson.matchRouteStat(items, "35159BBD-E0B6-C1AA-CF4F-A8248EED42C0")
        assertNotNull(matched)
        assertEquals("000089", matched!!.routeId)
        assertEquals("89", matched.routeName)
        assertEquals("星海广场首末站", matched.startStation)
        assertEquals("龙道浜②", matched.endStation)

        assertEquals(2, matched.linepath.size)
        assertEquals(120.60484, matched.linepath[0].longitude!!, 1e-6)
        assertEquals(31.405027, matched.linepath[0].latitude!!, 1e-6)
        assertEquals(120.60512, matched.linepath[1].longitude!!, 1e-6)

        assertEquals(2, matched.stations.size)
        val firstStop = matched.stations[0]
        assertEquals("ae52f7ec-85e5-6f11-ae30-3528e891082b", firstStop.stationId)
        assertEquals("龙道浜", firstStop.stationName)
        assertEquals("金砖路 · 南", firstStop.roadHint)
        assertEquals(1, firstStop.stationSort)
        assertEquals(0, firstStop.tempCancelStop)

        val secondStop = matched.stations[1]
        assertEquals("9951", secondStop.stationId)
        assertEquals(4, secondStop.stationSort)
        assertEquals(1, secondStop.tempCancelStop)

        // Fallback to first item when segmentId doesn't match
        val fallback = BusJson.matchRouteStat(items, "NON-EXISTENT-SEGMENT")
        assertSame(matched, fallback)
    }

    @Test
    fun parsesRealtimeBusSampleWithTolerantTypes() {
        val sampleJson = """
            {
              "status": true,
              "items": [
                {
                  "busNo": "404174",
                  "busName": "苏E01002D",
                  "longitude": 120.62043,
                  "latitude": 31.403175,
                  "rotation": 184,
                  "gpsTime": "2026-12-30 16:14:55",
                  "arriveStationId": "9951b4d3-e842-4ea0-98fd-bdda51d9c422",
                  "arriveStationName": "采莲路富元路南",
                  "arriveStationNo": 4,
                  "arriveTime": "2026-12-30 16:14:31",
                  "inoutType": 2,
                  "crowdInCar": 0
                },
                {
                  "busNo": 404175,
                  "busName": "",
                  "longitude": "120.62110",
                  "latitude": "31.40120",
                  "rotation": "92.5",
                  "gpsTime": "2026-12-30 16:15:02",
                  "arriveStationNo": "5",
                  "inoutType": "1",
                  "crowdInCar": "N/A",
                  "extraUnknown": true
                },
                {
                  "busNo": "invalid-loc",
                  "busName": "苏E99999D",
                  "longitude": 0,
                  "latitude": 0
                }
              ]
            }
        """.trimIndent()

        val buses = BusJson.realtimeBuses(sampleJson)
        assertEquals(2, buses.size)

        val first = buses[0]
        assertEquals("404174", first.busNo)
        assertEquals("苏E01002D", first.busName)
        assertEquals("苏E01002D", first.displayName)
        assertEquals(120.62043, first.longitude!!, 1e-6)
        assertEquals(31.403175, first.latitude!!, 1e-6)
        assertEquals(184.0, first.rotation!!, 1e-6)
        assertEquals("2026-12-30 16:14:55", first.gpsTime)
        assertEquals("9951b4d3-e842-4ea0-98fd-bdda51d9c422", first.arriveStationId)
        assertEquals("采莲路富元路南", first.arriveStationName)
        assertEquals(4, first.arriveStationNo)
        assertEquals(2, first.inoutType)
        assertEquals(0, first.crowdInCar)

        val second = buses[1]
        assertEquals("404175", second.busNo)
        assertEquals("404175", second.displayName)
        assertEquals(92.5, second.rotation!!, 1e-6)
        assertEquals(5, second.arriveStationNo)
        assertEquals(1, second.inoutType)
        assertNull(second.crowdInCar)
    }

    @Test
    fun handlesNullItemsAndFailureStatus() {
        assertTrue(BusJson.routeStats("""{"status":true,"items":null}""").isEmpty())
        assertTrue(BusJson.realtimeBuses("""{"status":true,"items":null}""").isEmpty())
        assertThrows(BusResponseException::class.java) {
            BusJson.realtimeBuses("""{"status":false,"msg":"服务异常"}""")
        }
    }
}
