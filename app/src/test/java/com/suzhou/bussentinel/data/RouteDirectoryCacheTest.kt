package com.suzhou.bussentinel.data

import com.suzhou.bussentinel.data.api.BusApi
import com.suzhou.bussentinel.data.api.RouteDto
import com.suzhou.bussentinel.data.api.RouteSummaryDto
import com.suzhou.bussentinel.data.api.StationDto
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class RouteDirectoryCacheTest {
    @Test
    fun persistsDirectoryToDiskAndFallsBackWhenOffline() = runBlocking {
        val tempDir = Files.createTempDirectory("route_dir_cache_test").toFile()
        try {
            var networkCalls = 0
            val sample = listOf(RouteSummaryDto("seg-1", "000089", "89", "星海广场", "龙道浜"))
            val onlineApi = object : BusApi {
                override suspend fun search(name: String): List<StationDto> = emptyList()
                override suspend fun routes(stationId: String, lng: Double?, lat: Double?, segmentId: String?): List<RouteDto> = emptyList()
                override suspend fun allRoutes(): List<RouteSummaryDto> {
                    networkCalls++
                    return sample
                }
            }

            // 1. Cold start fetches from network and writes disk cache.
            val first = RouteDirectoryCache({ onlineApi }, cacheDir = tempDir)
            assertEquals(sample, first.allRoutes())
            assertEquals(1, networkCalls)

            // 2. New instance (simulating process restart) reads fresh disk cache with 0 network calls.
            val offlineApi = object : BusApi {
                override suspend fun search(name: String): List<StationDto> = emptyList()
                override suspend fun routes(stationId: String, lng: Double?, lat: Double?, segmentId: String?): List<RouteDto> = emptyList()
                override suspend fun allRoutes(): List<RouteSummaryDto> = throw IOException("offline")
            }
            val second = RouteDirectoryCache({ offlineApi }, cacheDir = tempDir)
            assertEquals(sample, second.allRoutes())

            // 3. Even when TTL expired, offline request gracefully falls back to stale disk cache.
            val staleReader = RouteDirectoryCache(
                { offlineApi },
                cacheDir = tempDir,
                now = { System.currentTimeMillis() + 48L * 60L * 60L * 1000L },
            )
            assertEquals(sample, staleReader.allRoutes())
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
