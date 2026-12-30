package com.suzhou.bussentinel.ui

import com.suzhou.bussentinel.data.api.*
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.domain.logic.suggestedName
import com.suzhou.bussentinel.domain.model.compactRouteName
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal fun busErrorText(error: Exception) = when (error) {
    is SocketTimeoutException -> "公交接口响应超时，请稍后重试"
    is UnknownHostException -> "无法连接公交服务，请检查网络"
    is DecryptionHeaderMissingException -> "公交数据缺少解密信息，请稍后重试"
    is BusResponseException -> error.message?.take(80)?.ifBlank { null } ?: "公交服务暂不可用"
    else -> "获取车况失败，请检查网络后重试"
}

internal fun SubscriptionEntity.withTarget(station: StationDto, route: RouteDto): SubscriptionEntity {
    val updated = copy(
        stationId = station.stationId, stationName = station.stationName, stationRoadHint = station.hint,
        stationLat = station.latitude, stationLng = station.longitude, routeId = route.routeId,
        routeName = route.label, segmentId = route.segmentId, endStation = route.endStation,
    )
    return if (nameFollowsTime) updated.copy(name = suggestedName(updated)) else updated
}

internal val RouteDto.boardKey get() = segmentId.ifBlank { "$routeId|$label|$endStation" }

internal fun deduplicateShortcutRules(rules: List<SubscriptionEntity>): List<SubscriptionEntity> =
    rules.groupBy { rule ->
        val stationKey = rule.stationId.trim().lowercase().ifBlank { rule.stationName.trim() }
        val routeKey = rule.segmentId.trim().lowercase()
            .ifBlank { "${rule.routeId.trim()}|${rule.endStation.trim()}" }
        "$stationKey|$routeKey"
    }.values.map { group ->
        val first = group.first()
        if (group.size == 1) first
        else {
            val names = group.map { it.name.trim() }.filter { it.isNotEmpty() }.distinct()
            val mergedName = when {
                names.isEmpty() -> first.name
                names.size <= 2 -> names.joinToString(" / ")
                else -> "${names.take(2).joinToString(" / ")} 等${group.size}个订阅"
            }
            first.copy(name = mergedName)
        }
    }

internal data class LookupState(
    val query: String = "",
    val searched: Boolean = false,
    val stations: List<StationDto> = emptyList(),
    val station: StationDto? = null,
    val target: SubscriptionEntity? = null,
    val direct: Boolean = false,
    val filter: String = "",
    val routes: List<RouteDto> = emptyList(),
    val updatedAt: Long? = null,
    val loading: Boolean = false,
    val error: String? = null,
) {
    val visibleRoutes: List<RouteDto> get() {
        if (target != null) return listOfNotNull(BusJson.match(routes, target.segmentId, target.routeId))
        val term = filter.trim()
        if (term.isEmpty()) return routes
        return routes.filter {
            compactRouteName(it.label).contains(term, ignoreCase = true) ||
                it.label.contains(term, ignoreCase = true) || it.endStation.contains(term, ignoreCase = true)
        }
    }
}

/** Read-only station board. It has no repository, scheduler, notification or persistence dependency.
 *  Commands run on the main thread. One cancellable request loop owns this page at a time. */
internal class LiveLookup(
    private val scope: CoroutineScope,
    private val api: () -> BusApi,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val current = MutableStateFlow(LookupState())
    val state = current.asStateFlow()
    private val recent = MutableStateFlow<List<StationDto>>(emptyList())
    val recentStations = recent.asStateFlow()

    fun clearRecent() { recent.value = emptyList() }

    private var visible = false
    private var work: Job? = null

    fun open(rule: SubscriptionEntity? = null) {
        cancel()
        current.value = LookupState()
        if (rule != null) shortcut(rule, direct = true)
    }

    fun setVisible(value: Boolean) {
        if (value == visible) return
        visible = value
        if (!visible) {
            cancel()
        } else if (current.value.station != null || current.value.loading) {
            request()
        }
    }

    fun changeQuery(value: String) {
        if (current.value.query == value) return
        cancel()
        current.value = LookupState(query = value)
    }

    fun search(query: String = current.value.query) {
        val term = query.trim()
        if (term.isBlank()) return
        cancel()
        current.value = LookupState(query = term, loading = true)
        request()
    }

    fun shortcut(rule: SubscriptionEntity, direct: Boolean = false) {
        val station = StationDto(rule.stationId, rule.stationName, rule.stationLat, rule.stationLng,
            stationRoad = rule.stationRoadHint)
        select(station, rule, direct)
    }

    fun select(station: StationDto, rule: SubscriptionEntity? = null, direct: Boolean = false) {
        cancel()
        val previous = current.value
        // Keep platform IDs distinct even if both sides of a street share a name.
        recent.update { items ->
            val entry = items.firstOrNull { it.stationId == station.stationId && rule != null } ?: station
            (listOf(entry) + items.filterNot { it.stationId == station.stationId }).take(3)
        }
        val base = if (previous.searched && rule == null) previous else LookupState(query = station.stationName)
        current.value = base.copy(station = station, target = rule, direct = direct, routes = emptyList(),
            filter = "", updatedAt = null, loading = true, error = null)
        request()
    }

    fun backToSearch(): Boolean {
        val board = current.value
        if (board.station == null || board.direct) return false
        if (board.searched) changeStation() else open()
        return true
    }

    fun changeStation() {
        cancel()
        val old = current.value
        if (!old.searched) {
            search(old.query)
        } else {
            current.value = LookupState(query = old.query, searched = true, stations = old.stations)
        }
    }

    fun filter(value: String) {
        current.update { it.copy(filter = value, target = null) }
    }

    fun refresh() {
        if (current.value.loading) return
        if (current.value.station == null) search() else request()
    }

    private fun cancel() {
        work?.cancel()
        work = null
    }

    private fun request() {
        if (!visible) return
        cancel()
        val initial = current.value
        val station = initial.station
        work = scope.launch {
            do {
                current.update { it.copy(loading = true) }
                try {
                    if (station == null) {
                        val results = withContext(io) { api().search(initial.query) }
                        ensureActive()
                        current.update { it.copy(stations = results, searched = true, loading = false, error = null) }
                    } else {
                        val routes = withContext(io) {
                            api().routes(station.stationId, station.longitude, station.latitude)
                                .filter { it.routeName.isNotBlank() }
                                .distinctBy { it.boardKey }
                        }
                        ensureActive()
                        current.update { it.copy(routes = routes, updatedAt = now(), loading = false, error = null) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ensureActive()
                    current.update { it.copy(loading = false, error = busErrorText(e)) }
                }
                if (station == null) break
                delay(15_000)
            } while (isActive)
        }
    }
}
