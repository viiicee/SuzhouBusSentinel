package com.suzhou.bussentinel.data

import com.suzhou.bussentinel.data.api.BusApi
import com.suzhou.bussentinel.data.api.RouteStatDto
import com.suzhou.bussentinel.data.api.RouteSummaryDto
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * In-memory session cache for Suzhou Bus route directory (/Require_AllRouteData)
 * and per-route geometry/stops (/Require_RouteStatData).
 */
class RouteDirectoryCache(private val api: () -> BusApi) {
    private val dirLock = Mutex()
    private val statLock = Mutex()
    @Volatile
    private var directory: List<RouteSummaryDto>? = null
    private val stats = mutableMapOf<String, List<RouteStatDto>>()

    suspend fun allRoutes(): List<RouteSummaryDto> {
        directory?.let { return it }
        return dirLock.withLock {
            directory?.let { return@withLock it }
            api().allRoutes().also { if (it.isNotEmpty()) directory = it }
        }
    }

    fun cachedRouteStat(routeId: String): List<RouteStatDto>? = synchronized(stats) { stats[routeId] }

    suspend fun routeStat(routeId: String): List<RouteStatDto> {
        val key = routeId.trim()
        if (key.isEmpty()) return emptyList()
        cachedRouteStat(key)?.let { return it }
        return statLock.withLock {
            cachedRouteStat(key)?.let { return@withLock it }
            api().routeStat(key).also { fetched ->
                if (fetched.isNotEmpty()) {
                    synchronized(stats) { stats[key] = fetched }
                }
            }
        }
    }
}
