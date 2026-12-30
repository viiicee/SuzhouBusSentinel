package com.suzhou.bussentinel.data

import com.suzhou.bussentinel.data.api.BusApi
import com.suzhou.bussentinel.data.api.RouteStatDto
import com.suzhou.bussentinel.data.api.RouteSummaryDto
import java.io.File
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Two-tier (in-memory + 24h disk) cache for Suzhou Bus route directory (/Require_AllRouteData)
 * and in-memory session cache for per-route geometry/stops (/Require_RouteStatData).
 */
class RouteDirectoryCache(
    private val api: () -> BusApi,
    private val cacheDir: File? = null,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val dirLock = Mutex()
    private val statLock = Mutex()
    @Volatile
    private var directory: List<RouteSummaryDto>? = null
    private val stats = mutableMapOf<String, List<RouteStatDto>>()

    private fun diskFile(): File? = cacheDir?.let { File(it, CACHE_FILE_NAME) }

    suspend fun allRoutes(forceRefresh: Boolean = false): List<RouteSummaryDto> {
        if (!forceRefresh) {
            directory?.let { return it }
        }
        return dirLock.withLock {
            if (!forceRefresh) {
                directory?.let { return@withLock it }
                readDiskCache(allowStale = false)?.let { cached ->
                    directory = cached
                    return@withLock cached
                }
            }
            try {
                val fetched = api().allRoutes()
                if (fetched.isNotEmpty()) {
                    directory = fetched
                    writeDiskCache(fetched)
                }
                fetched
            } catch (error: Exception) {
                // Fall back to stale disk cache when offline or API temporarily unreachable.
                readDiskCache(allowStale = true)?.also { directory = it } ?: throw error
            }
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

    private fun readDiskCache(allowStale: Boolean): List<RouteSummaryDto>? {
        val file = diskFile() ?: return null
        if (!file.exists() || !file.isFile) return null
        val age = (now() - file.lastModified()).coerceAtLeast(0L)
        if (!allowStale && age > DISK_TTL_MS) return null
        return runCatching {
            val decoded = json.decodeFromString<List<RouteSummaryDto>>(file.readText(Charsets.UTF_8))
            decoded.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    private fun writeDiskCache(items: List<RouteSummaryDto>) {
        val file = diskFile() ?: return
        runCatching {
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, "$CACHE_FILE_NAME.tmp")
            temp.writeText(json.encodeToString(items), Charsets.UTF_8)
            if (!temp.renameTo(file)) {
                file.writeText(temp.readText(Charsets.UTF_8), Charsets.UTF_8)
                temp.delete()
            }
        }
    }

    companion object {
        private const val CACHE_FILE_NAME = "route_directory_v1.json"
        private const val DISK_TTL_MS = 24L * 60L * 60L * 1000L
    }
}
