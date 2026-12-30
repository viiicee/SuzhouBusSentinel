package com.suzhou.bussentinel.domain.logic

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class GeoCoordinate(val latitude: Double, val longitude: Double)

/**
 * Pure-math GCJ-02 <-> WGS-84 coordinate converter (Krasovsky 1940 ellipsoid).
 * Used when switching from AMap (GCJ-02) tiles to OpenStreetMap (WGS-84) tiles
 * so route polylines, stops, and buses stay aligned with roads on both basemaps.
 */
object CoordinateConverter {
    private const val SEMI_MAJOR_AXIS = 6378245.0
    private const val ECCENTRICITY_SQ = 0.00669342162296594323

    fun outOfChina(lat: Double, lng: Double): Boolean =
        lng < 72.004 || lng > 137.8347 || lat < 0.8293 || lat > 55.8271

    fun wgs84ToGcj02(lat: Double, lng: Double): GeoCoordinate {
        if (outOfChina(lat, lng)) return GeoCoordinate(lat, lng)
        val (dLat, dLng) = delta(lat, lng)
        return GeoCoordinate(lat + dLat, lng + dLng)
    }

    /**
     * Converts GCJ-02 (Mars) coordinates to WGS-84 using iterative fixed-point refinement,
     * achieving sub-centimeter round-trip accuracy with [wgs84ToGcj02].
     */
    fun gcj02ToWgs84(lat: Double, lng: Double): GeoCoordinate {
        if (outOfChina(lat, lng)) return GeoCoordinate(lat, lng)
        var wgsLat = lat
        var wgsLng = lng
        repeat(6) {
            val gcj = wgs84ToGcj02(wgsLat, wgsLng)
            val dLat = gcj.latitude - lat
            val dLng = gcj.longitude - lng
            wgsLat -= dLat
            wgsLng -= dLng
            if (abs(dLat) < 1e-9 && abs(dLng) < 1e-9) return GeoCoordinate(wgsLat, wgsLng)
        }
        return GeoCoordinate(wgsLat, wgsLng)
    }

    private fun delta(lat: Double, lng: Double): Pair<Double, Double> {
        var dLat = transformLat(lng - 105.0, lat - 35.0)
        var dLng = transformLng(lng - 105.0, lat - 35.0)
        val radLat = lat / 180.0 * PI
        var magic = sin(radLat)
        magic = 1.0 - ECCENTRICITY_SQ * magic * magic
        val sqrtMagic = sqrt(magic)
        dLat = (dLat * 180.0) / ((SEMI_MAJOR_AXIS * (1.0 - ECCENTRICITY_SQ)) / (magic * sqrtMagic) * PI)
        dLng = (dLng * 180.0) / (SEMI_MAJOR_AXIS / sqrtMagic * cos(radLat) * PI)
        return dLat to dLng
    }

    private fun transformLat(x: Double, y: Double): Double {
        var ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(abs(x))
        ret += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
        ret += (20.0 * sin(y * PI) + 40.0 * sin(y / 3.0 * PI)) * 2.0 / 3.0
        ret += (160.0 * sin(y / 12.0 * PI) + 320.0 * sin(y * PI / 30.0)) * 2.0 / 3.0
        return ret
    }

    private fun transformLng(x: Double, y: Double): Double {
        var ret = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(abs(x))
        ret += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
        ret += (20.0 * sin(x * PI) + 40.0 * sin(x / 3.0 * PI)) * 2.0 / 3.0
        ret += (150.0 * sin(x / 12.0 * PI) + 300.0 * sin(x / 30.0 * PI)) * 2.0 / 3.0
        return ret
    }
}
