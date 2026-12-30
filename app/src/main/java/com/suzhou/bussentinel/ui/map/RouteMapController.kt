package com.suzhou.bussentinel.ui.map

import com.suzhou.bussentinel.data.api.*
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.domain.logic.BusStateEvaluator
import com.suzhou.bussentinel.domain.model.BusViewState
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class RouteMapState(
    val subscriptionId: Long = 0L,
    val rule: SubscriptionEntity? = null,
    val routeStat: RouteStatDto? = null,
    val buses: List<RealtimeBusDto> = emptyList(),
    val forecast: BusViewState? = null,
    val baseLayer: MapBaseLayer = MapBaseLayer.AMAP,
    val loadingInitial: Boolean = false,
    val refreshing: Boolean = false,
    val updateFailed: Boolean = false,
    val lastUpdatedMs: Long = 0L,
) {
    val targetStation: RouteStatStationDto?
        get() {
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
 * Manages route geometry (fetched once & cached in memory per routeId) and 12-second
 * foreground-only polling for real-time bus GPS locations and boarding-station ETA.
 */
internal class RouteMapController(
    private val scope: CoroutineScope,
    private val api: () -> BusApi,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val routeStatCache = mutableMapOf<String, List<RouteStatDto>>()
    private val current = MutableStateFlow(RouteMapState())
    val state = current.asStateFlow()

    private var visible = false
    private var pollJob: Job? = null

    fun open(rule: SubscriptionEntity, initialForecast: BusViewState? = null) {
        val previous = current.value
        val sameRule = previous.subscriptionId == rule.id &&
            previous.rule?.segmentId == rule.segmentId &&
            previous.rule?.stationId == rule.stationId
        val cachedStat = routeStatCache[rule.routeId]?.let { BusJson.matchRouteStat(it, rule.segmentId) }
        pollJob?.cancel()
        pollJob = null
        current.value = RouteMapState(
            subscriptionId = rule.id,
            rule = rule,
            routeStat = cachedStat ?: if (sameRule) previous.routeStat else null,
            buses = if (sameRule) previous.buses else emptyList(),
            forecast = initialForecast ?: if (sameRule) previous.forecast else null,
            baseLayer = previous.baseLayer,
            loadingInitial = cachedStat == null,
            refreshing = false,
            updateFailed = false,
            lastUpdatedMs = if (sameRule) previous.lastUpdatedMs else 0L,
        )
        if (visible) startPolling()
    }

    fun syncRule(rule: SubscriptionEntity) {
        if (current.value.subscriptionId == rule.id && current.value.rule != rule) {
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

    fun refreshNow() {
        if (!visible || current.value.rule == null) return
        startPolling()
    }

    private fun startPolling() {
        pollJob?.cancel()
        val rule = current.value.rule ?: return
        pollJob = scope.launch {
            while (isActive) {
                fetchOnce(rule)
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    private suspend fun fetchOnce(rule: SubscriptionEntity) {
        val existingStat = current.value.routeStat
            ?: routeStatCache[rule.routeId]?.let { BusJson.matchRouteStat(it, rule.segmentId) }
        current.update {
            it.copy(
                routeStat = existingStat ?: it.routeStat,
                loadingInitial = existingStat == null && it.routeStat == null,
                refreshing = true,
            )
        }

        // 1. Fetch route geometry & stations once per routeId and cache in memory.
        var stat = existingStat
        var statFailed = false
        if (stat == null && rule.routeId.isNotBlank()) {
            try {
                val stats = withContext(io) { api().routeStat(rule.routeId) }
                currentCoroutineContext().ensureActive()
                if (stats.isNotEmpty()) {
                    routeStatCache[rule.routeId] = stats
                    stat = BusJson.matchRouteStat(stats, rule.segmentId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                statFailed = true
            }
        }

        val segmentId = stat?.segmentId?.ifBlank { rule.segmentId } ?: rule.segmentId

        // 2. Fetch real-time bus GPS locations and boarding-station arrival forecast in parallel.
        var busesResult: List<RealtimeBusDto>? = null
        var forecastResult: BusViewState? = null
        var busFailed = false

        coroutineScope {
            val busesDeferred = async(io) {
                if (segmentId.isBlank()) emptyList() else api().busesBySegment(segmentId)
            }
            val forecastDeferred = async(io) {
                if (rule.stationId.isBlank()) null
                else {
                    val routes = api().routes(rule.stationId, rule.stationLng, rule.stationLat, segmentId)
                    BusJson.match(routes, segmentId, rule.routeId)?.let { matched ->
                        BusStateEvaluator.evaluate(matched, rule.walkMinutes)
                    }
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
                forecastResult = forecastDeferred.await()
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
                prev.rule?.stationId != rule.stationId) return@update prev
            val updatedBuses = busesResult ?: prev.buses
            val failed = busFailed || (statFailed && prev.routeStat == null && stat == null)
            prev.copy(
                routeStat = stat ?: prev.routeStat,
                buses = updatedBuses,
                forecast = forecastResult ?: prev.forecast,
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
