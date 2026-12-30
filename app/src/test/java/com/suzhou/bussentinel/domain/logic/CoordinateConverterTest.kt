package com.suzhou.bussentinel.domain.logic

import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class CoordinateConverterTest {
    @Test
    fun suzhouCoordinateOffsetIsReasonableAndRoundTripsAccurately() {
        // Real Suzhou sample coordinate from Query_BusBySegmentID (GCJ-02)
        val gcjLat = 31.403175
        val gcjLng = 120.62043

        val wgs = CoordinateConverter.gcj02ToWgs84(gcjLat, gcjLng)

        // In Suzhou (East China), GCJ-02 is offset roughly +0.002..+0.006 deg in lng and -0.003..+0.003 deg in lat vs WGS-84.
        val dLat = gcjLat - wgs.latitude
        val dLng = gcjLng - wgs.longitude
        assertTrue("Latitude offset out of expected Suzhou range: $dLat", abs(dLat) in 0.0005..0.005)
        assertTrue("Longitude offset out of expected Suzhou range: $dLng", dLng in 0.002..0.008)

        // Round-trip inverse check (WGS-84 -> GCJ-02)
        val backToGcj = CoordinateConverter.wgs84ToGcj02(wgs.latitude, wgs.longitude)
        assertEquals(gcjLat, backToGcj.latitude, 1e-6)
        assertEquals(gcjLng, backToGcj.longitude, 1e-6)
    }

    @Test
    fun outOfChinaCoordinateRemainsUnchanged() {
        val lat = 51.5074
        val lng = -0.1278
        val wgs = CoordinateConverter.gcj02ToWgs84(lat, lng)
        val gcj = CoordinateConverter.wgs84ToGcj02(lat, lng)
        assertEquals(lat, wgs.latitude, 0.0)
        assertEquals(lng, wgs.longitude, 0.0)
        assertEquals(lat, gcj.latitude, 0.0)
        assertEquals(lng, gcj.longitude, 0.0)
    }
}
