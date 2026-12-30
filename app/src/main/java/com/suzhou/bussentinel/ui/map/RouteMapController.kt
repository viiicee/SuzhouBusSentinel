package com.suzhou.bussentinel.ui.map

import com.suzhou.bussentinel.data.RouteDirectoryCache
import com.suzhou.bussentinel.data.api.*
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.domain.logic.BackupRouteRef
import com.suzhou.bussentinel.domain.logic.BusStateEvaluator
import com.suzhou.bussentinel.domain.model.BusViewState
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class BackupRouteArrival(
    val ref: BackupRouteRef,
    val forecast: BusViewState,
)

data class RouteMapState(
    val subscriptionId: Long = 0L,
    val rule: SubscriptionEntity? = null,
    val routeStat: RouteStatDto? = null,
    val allDirections: List<RouteStatDto> = emptyList(),
    val previewStation: RouteStatStationDto? = null,
    val buses: List<RealtimeBusDto> = emptyList(),
    val forecast: BusViewState? = null,
    val backupArrivals: List<BackupRouteArrival> = emptyList(),
    val baseLayer: MapBaseLayer = MapBaseLayer.AMAP,
    val loadingInitial: Boolean = false,
    val refreshing: Boolean = false,
    val updateFailed: Boolean = false,
    val lastUpdatedMs: Long = 0L,
) {
    val canReverse: Boolean
        get() = allDirections.map { it.segmentId }.filter { it.isNotBlank() }.distinct().size >= 2

    val activeStationId: String
        get() = previewStation?.stationId?.ifBlank { null } ?: rule?.stationId.orEmpty()

    val activeStationName: String
        get() = previewStation?.stationName?.ifBlank { null } ?: rule?.stationName.orEmpty()

    val targetStation: RouteStatStationDto?
        get() {
            previewStation?.let { return it }
            val currentRule = rule ?: return null
            val stations = routeStat?.stations.orEmpty()
            return stations.firstOrNull {
                currentRule.stationId.isNotBlank() && it.stationId.equals(currentRule.stationId, ignoreCase = true)
            } ?: stations.firstOrNull {
                currentRule.stationName.isNotBlank() && it.stationName == currentRule.stationName
            }
        }
}

/**
 * Manages route geometry (fetched once & cached in memory per routeId), direction reversal,
 * tapped-stop ETA preview, backup-route comparison, and 12-second foreground-only GPS polling.
 */
internal class RouteMapController(
    private val scope: CoroutineScope,
    private val api: () -> BusApi,
    private val directory: () -> RouteDirectoryCache,
    private val backupRoutesProvider: () -> Map<Long, List<BackupRouteRef>> = { emptyMap() },
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val current = MutableStateFlow(RouteMapState())
    val state = current.asStateFlow()

    private var visible = false
    private var pollJob: Job? = null

    fun open(rule: SubscriptionEntity, initialForecast: BusViewState? = null) {
        val previous = current.value
        val sameRule = previous.subscriptionId == rule.id &&
            previous.rule?.segmentId == rule.segmentId &&
            previous.rule?.stationId == rule.stationId
        val cachedStats = directory().cachedRouteStat(rule.routeId).orEmpty()
        val cachedStat = BusJson.matchRouteStat(cachedStats, rule.segmentId)
        pollJob?.cancel()
        pollJob = null
        current.value = RouteMapState(
            subscriptionId = rule.id,
            rule = rule,
            routeStat = cachedStat ?: if (sameRule) previous.routeStat else null,
            allDirections = if (cachedStats.isNotEmpty()) cachedStats else if (sameRule) previous.allDirections else emptyList(),
            previewStation = null,
            buses = if (sameRule) previous.buses else emptyList(),
            forecast = initialForecast ?: if (sameRule) previous.forecast else null,
            backupArrivals = if (sameRule) previous.backupArrivals else emptyList(),
            baseLayer = previous.baseLayer,
            loadingInitial = cachedStat == null,
            refreshing = false,
            updateFailed = false,
            lastUpdatedMs = if (sameRule) previous.lastUpdatedMs else 0L,
        )
        if (visible) startPolling()
    }

    fun syncRule(rule: SubscriptionEntity) {
        if (current.value.subscriptionId == rule.id && rule.id > 0L && current.value.rule != rule) {
            current.update { it.copy(rule = rule) }
        }
    }

    fun setVisible(value: Boolean) {
        if (visible == value) return
        visible = value
        if (!visible) {
            pollJob?.cancel()
            pollJob = null
        } else if (current.value.rule != null) {
            startPolling()
        }
    }

    fun toggleBaseLayer(): MapBaseLayer {
        val next = current.value.baseLayer.next()
        current.update { it.copy(baseLayer = next) }
        return next
    }

    /** Switches to the opposite direction of the current route using cached /Require_RouteStatData. */
    fun reverseDirection(): RouteStatDto? {
        val prev = current.value
        val curSeg = prev.routeStat?.segmentId ?: prev.rule?.segmentId.orEmpty()
        val opposite = prev.allDirections.firstOrNull {
            it.segmentId.isNotBlank() && !it.segmentId.equals(curSeg, ignoreCase = true)
        } ?: return null

        val oldStationName = prev.activeStationName
        val oppositeStop = opposite.stations.firstOrNull {
            oldStationName.isNotBlank() && it.stationName == oldStationName
        } ?: opposite.stations.firstOrNull()

        val baseRule = prev.rule ?: return null
        val reversedRule = baseRule.copy(
            id = 0L, // Previewing opposite direction does not overwrite the saved subscription.
            segmentId = opposite.segmentId,
            endStation = opposite.endStation.ifBlank { baseRule.endStation },
            stationId = oppositeStop?.stationId ?: baseRule.stationId,
            stationName = oppositeStop?.stationName ?: baseRule.stationName,
            stationRoadHint = oppositeStop?.roadHint ?: "",
            stationLat = oppositeStop?.latitude ?: baseRule.stationLat,
            stationLng = oppositeStop?.longitude ?: baseRule.stationLng,
        )

        pollJob?.cancel()
        pollJob = null
        current.value = prev.copy(
            subscriptionId = 0L,
            rule = reversedRule,
            routeStat = opposite,
            previewStation = null,
            buses = emptyList(),
            forecast = null,
            backupArrivals = emptyList(),
            loadingInitial = false,
            refreshing = true,
            updateFailed = false,
            lastUpdatedMs = 0L,
        )
        if (visible) startPolling()
        return opposite
    }

    /** Preview real-time arrivals at any tapped station along the route. */
    fun selectPreviewStation(station: RouteStatStationDto) {
        val prev = current.value
        val originalId = prev.rule?.stationId.orEmpty()
        val isOriginal = originalId.isNotBlank() && station.stationId.equals(originalId, ignoreCase = true)
        current.update {
            it.copy(
                previewStation = if (isOriginal) null else station,
                forecast = null,
                backupArrivals = emptyList(),
            )
        }
        if (visible) startPolling()
    }

    fun resetPreviewStation() {
        if (current.value.previewStation == null) return
        current.update { it.copy(previewStation = null, forecast = null, backupArrivals = emptyList()) }
        if (visible) startPolling()
    }

    fun refreshNow() {
        if (!visible || current.value.rule == null) return
        startPolling()
    }

    private fun startPolling() {
        pollJob?.cancel()
        val snapshot = current.value
        val rule = snapshot.rule ?: return
        val previewStop = snapshot.previewStation
        pollJob = scope.launch {
            while (isActive) {
                fetchOnce(rule, previewStop)
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    private suspend fun fetchOnce(rule: SubscriptionEntity, previewStop: RouteStatStationDto?) {
        val existingStats = current.value.allDirections.ifEmpty {
            directory().cachedRouteStat(rule.routeId).orEmpty()
        }
        val existingStat = current.value.routeStat ?: BusJson.matchRouteStat(existingStats, rule.segmentId)
        current.update {
            it.copy(
                routeStat = existingStat ?: it.routeStat,
                allDirections = if (existingStats.isNotEmpty()) existingStats else it.allDirections,
                loadingInitial = existingStat == null && it.routeStat == null,
                refreshing = true,
            )
        }

        // 1. Fetch route geometry & stations once per routeId and cache in memory.
        var allStats = existingStats
        var stat = existingStat
        var statFailed = false
        if (stat == null && rule.routeId.isNotBlank()) {
            try {
                val fetched = withContext(io) { directory().routeStat(rule.routeId) }
                currentCoroutineContext().ensureActive()
                if (fetched.isNotEmpty()) {
                    allStats = fetched
                    stat = BusJson.matchRouteStat(fetched, rule.segmentId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                statFailed = true
            }
        }

        val segmentId = stat?.segmentId?.ifBlank { rule.segmentId } ?: rule.segmentId
        val stationId = previewStop?.stationId?.ifBlank { null } ?: rule.stationId
        val stationLng = previewStop?.longitude ?: rule.stationLng
        val stationLat = previewStop?.latitude ?: rule.stationLat
        val walkMinutes = if (previewStop != null) 0 else rule.walkMinutes
        val backups = if (previewStop == null && rule.id > 0L) {
            backupRoutesProvider()[rule.id].orEmpty()
        } else emptyList()

        // 2. Fetch real-time bus GPS locations and station arrival forecast (including backup routes in one call).
        var busesResult: List<RealtimeBusDto>? = null
        var forecastResult: BusViewState? = null
        var backupResult: List<BackupRouteArrival>? = null
        var busFailed = false

        coroutineScope {
            val busesDeferred = async(io) {
                if (segmentId.isBlank()) emptyList() else api().busesBySegment(segmentId)
            }
            val forecastDeferred = async(io) {
                if (stationId.isBlank()) null
                else {
                    // Omit segmentId when backup routes are configured so one call returns all routes at this stop.
                    val querySeg = if (backups.isEmpty()) segmentId else null
                    val routes = api().routes(stationId, stationLng, stationLat, querySeg)
                    val primary = BusJson.match(routes, segmentId, rule.routeId)?.let { matched ->
                        BusStateEvaluator.evaluate(matched, walkMinutes)
                    }
                    val backupList = backups.mapNotNull { ref ->
                        BusJson.match(routes, ref.segmentId, ref.routeId)?.let { matched ->
                            BackupRouteArrival(ref, BusStateEvaluator.evaluate(matched, walkMinutes))
                        }
                    }
                    primary to backupList
                }
            }

            try {
                busesResult = busesDeferred.await()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                busFailed = true
            }

            try {
                val pair = forecastDeferred.await()
                forecastResult = pair?.first
                backupResult = pair?.second
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep previous forecast or fall back to runtime snapshot if active.
            }
        }

        currentCoroutineContext().ensureActive()
        current.update { prev ->
            if (prev.subscriptionId != rule.id ||
                prev.rule?.segmentId != rule.segmentId ||
                prev.rule?.stationId != rule.stationId ||
                prev.previewStation?.stationId != previewStop?.stationId) return@update prev
            val updatedBuses = busesResult ?: prev.buses
            val failed = busFailed || (statFailed && prev.routeStat == null && stat == null)
            prev.copy(
                routeStat = stat ?: prev.routeStat,
                allDirections = if (allStats.isNotEmpty()) allStats else prev.allDirections,
                buses = updatedBuses,
                forecast = forecastResult ?: prev.forecast,
                backupArrivals = backupResult ?: prev.backupArrivals,
                loadingInitial = false,
                refreshing = false,
                updateFailed = failed,
                lastUpdatedMs = if (!busFailed && busesResult != null) now() else prev.lastUpdatedMs,
            )
        }
    }

    companion object {
        const val POLL_INTERVAL_MS = 12_000L
    }
}
