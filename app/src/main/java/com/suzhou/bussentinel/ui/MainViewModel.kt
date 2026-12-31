package com.suzhou.bussentinel.ui

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.suzhou.bussentinel.data.AppReleaseInfo
import com.suzhou.bussentinel.data.AppUpdateChecker
import com.suzhou.bussentinel.data.api.*
import com.suzhou.bussentinel.data.local.*
import com.suzhou.bussentinel.domain.logic.AlightingSession
import com.suzhou.bussentinel.domain.logic.BackupRouteRef
import com.suzhou.bussentinel.domain.logic.BusStateEvaluator
import com.suzhou.bussentinel.domain.logic.DefaultAlightingTarget
import com.suzhou.bussentinel.domain.logic.RouteSearchMatcher
import com.suzhou.bussentinel.domain.logic.SubscriptionBackupCodec
import com.suzhou.bussentinel.domain.logic.SubscriptionRules
import com.suzhou.bussentinel.domain.logic.withAutomaticName
import com.suzhou.bussentinel.domain.model.nextText
import com.suzhou.bussentinel.domain.model.shortRoute
import com.suzhou.bussentinel.graph
import com.suzhou.bussentinel.service.BusMonitorService
import com.suzhou.bussentinel.ui.map.BackupRouteArrival
import com.suzhou.bussentinel.ui.map.RouteMapController
import java.time.ZonedDateTime
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*

enum class Page { HOME, LIVE, MAP, PICK, EDIT, PERMISSIONS, REAR, ISLAND, GUIDE }

data class HomeData(
    val rules: List<SubscriptionEntity>,
    val snapshot: RuntimeSnapshotEntity?,
    val next: Map<Long, ZonedDateTime?>,
    val snoozed: Set<Long>,
)

data class PickerState(
    val text: String = "",
    val byRoute: Boolean = false,
    val searched: Boolean = false,
    val searching: Boolean = false,
    val stations: List<StationDto> = emptyList(),
    val station: StationDto? = null,
    val routeMatches: List<RouteSummaryDto> = emptyList(),
    val pickedSummary: RouteSummaryDto? = null,
    val routeStops: List<RouteStatStationDto> = emptyList(),
    val loadingRoutes: Boolean = false,
    val routes: List<RouteDto> = emptyList(),
    val route: RouteDto? = null,
    val message: String? = null,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = app.graph
    internal val lookup = LiveLookup(viewModelScope, { graph.api }, directory = { graph.directory })
    internal val routeMap = RouteMapController(
        scope = viewModelScope,
        api = { graph.api },
        directory = { graph.directory },
        backupRoutesProvider = { preferences.value.backupRoutes },
    )
    val alightingSession = graph.alighting.session
    private val activeBackupsFlow = MutableStateFlow<List<BackupRouteArrival>>(emptyList())
    val activeBackupArrivals: StateFlow<List<BackupRouteArrival>> = activeBackupsFlow.asStateFlow()

    suspend fun refreshActiveBackupArrivals(rule: SubscriptionEntity, backups: List<BackupRouteRef>) {
        if (backups.isEmpty() || rule.stationId.isBlank()) {
            activeBackupsFlow.value = emptyList()
            return
        }
        try {
            val routes = withContext(Dispatchers.IO) {
                graph.api.routes(rule.stationId, rule.stationLng, rule.stationLat)
            }
            activeBackupsFlow.value = backups.mapNotNull { ref ->
                BusJson.match(routes, ref.segmentId, ref.routeId)?.let { matched ->
                    BackupRouteArrival(ref, BusStateEvaluator.evaluate(matched, rule.walkMinutes))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Keep previous backup arrivals on transient network error.
        }
    }
    private val ticks = MutableStateFlow(0L)
    val home: StateFlow<HomeData?> = combine(graph.dao.observeRules(), graph.dao.observeRuntime(),
        graph.dao.observeSnoozes(), ticks) { rules, row, days, _ ->
        val now = ZonedDateTime.now()
        val suppressed = days.associate { it.subscriptionId to it.date }
        HomeData(rules, row?.takeIf { it.activeAt(System.currentTimeMillis()) },
            rules.associate { it.id to graph.calculator.next(it, now, suppressed[it.id]) },
            suppressed.filterValues { it == now.toLocalDate().toString() }.keys)
    }.flowOn(Dispatchers.IO).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val preferences = graph.prefs.data.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UserPrefs())
    var page by mutableStateOf(Page.HOME)
        private set
    var picker by mutableStateOf(PickerState())
        private set
    private var replacing = false
    private var fromPicker = false
    var draft by mutableStateOf(SubscriptionEntity().withAutomaticName(true))
        private set
    var draftBackupRoutes by mutableStateOf<List<BackupRouteRef>>(emptyList())
        private set
    var backupCandidates by mutableStateOf<List<RouteDto>>(emptyList())
        private set
    var loadingBackupCandidates by mutableStateOf(false)
        private set
    var draftAlightingTarget by mutableStateOf<DefaultAlightingTarget?>(null)
        private set
    var alightingStopCandidates by mutableStateOf<List<RouteStatStationDto>>(emptyList())
        private set
    var loadingAlightingStops by mutableStateOf(false)
        private set
    var saving by mutableStateOf(false)
        private set
    var formError by mutableStateOf<String?>(null)
        private set
    var availableUpdate by mutableStateOf<AppReleaseInfo?>(null)
        private set
    private var startupUpdateChecked = false
    private var queryJob: Job? = null
    val notices = Channel<String>(Channel.BUFFERED)

    fun refreshSchedule() {
        viewModelScope.launch(Dispatchers.IO) {
            val session = graph.repository.resumeOnOpen()
            ticks.value = System.currentTimeMillis()
            if (session == null) return@launch
            if (graph.activeLoop?.backgroundJob == true || graph.runningMonitorToken != session.token) {
                send(BusMonitorService.RESUME, session.rule.id, session.token)
            }
        }
    }

    fun hideFromRecents(hidden: Boolean) {
        graph.scope.launch { graph.prefs.hideFromRecents(hidden) }
    }

    fun setNotificationTitle(value: String) {
        graph.scope.launch { graph.prefs.notificationTitle(value) }
    }

    fun setForegroundEnabled(enabled: Boolean, startId: Long? = null) {
        graph.scope.launch {
            graph.repository.setForegroundEnabled(enabled)
            ticks.value = System.currentTimeMillis()
            if (enabled && startId != null) send(BusMonitorService.TEMPORARY, startId)
            else if (enabled) refreshSchedule()
        }
    }

    // The same settings and subscription screens can now be entered from the guide.
    private val parents = ArrayDeque<Page>()

    fun navigate(to: Page) {
        if (page == to) return
        if (page == Page.LIVE) lookup.setVisible(false)
        if (page == Page.MAP) routeMap.setVisible(false)
        if (to == Page.HOME) parents.clear() else parents.addLast(page)
        page = to
    }

    fun back() {
        if (saving) return
        if (page == Page.LIVE) {
            if (lookup.backToSearch()) return
            lookup.setVisible(false)
        }
        if (page == Page.MAP) {
            routeMap.setVisible(false)
        }
        queryJob?.cancel()
        page = when {
            page == Page.PICK && replacing -> Page.EDIT
            page == Page.EDIT && fromPicker -> {
                replacing = false
                Page.PICK
            }
            else -> parents.removeLastOrNull() ?: Page.HOME
        }
        formError = null
    }

    fun create() {
        draft = SubscriptionEntity().withAutomaticName(true)
        draftBackupRoutes = emptyList()
        backupCandidates = emptyList()
        draftAlightingTarget = null
        alightingStopCandidates = emptyList()
        fromPicker = true
        replacing = false
        picker = PickerState()
        formError = null
        navigate(Page.PICK)
    }

    fun edit(rule: SubscriptionEntity) {
        fromPicker = false
        replacing = false
        formError = null
        draft = rule
        draftBackupRoutes = preferences.value.backupRoutes[rule.id].orEmpty()
        backupCandidates = emptyList()
        draftAlightingTarget = preferences.value.alightingTargets[rule.id]
        alightingStopCandidates = emptyList()
        page = Page.EDIT
    }

    fun loadAlightingStops() {
        val current = draft
        if (current.routeId.isBlank() || loadingAlightingStops) return
        loadingAlightingStops = true
        viewModelScope.launch {
            try {
                val stats = withContext(Dispatchers.IO) { graph.directory.routeStat(current.routeId) }
                val matched = BusJson.matchRouteStat(stats, current.segmentId)
                val sorted = matched?.stations.orEmpty()
                    .filter { it.stationId.isNotBlank() && it.stationName.isNotBlank() && it.stationSort != null }
                    .sortedBy { it.stationSort ?: Int.MAX_VALUE }
                val boardingSort = sorted.firstOrNull {
                    it.stationId.equals(current.stationId, ignoreCase = true)
                }?.stationSort
                val after = if (boardingSort != null) sorted.filter { (it.stationSort ?: 0) > boardingSort } else sorted
                alightingStopCandidates = after.ifEmpty { sorted }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notices.trySend("未能加载沿线站点，请稍后重试")
            } finally {
                loadingAlightingStops = false
            }
        }
    }

    fun selectDraftAlightingStop(stop: RouteStatStationDto) {
        val lead = draftAlightingTarget?.leadStations ?: 1
        draftAlightingTarget = DefaultAlightingTarget(
            stationId = stop.stationId,
            stationName = stop.stationName,
            stationSort = stop.stationSort ?: 1,
            leadStations = lead,
        )
    }

    fun setDraftAlightingLead(lead: Int) {
        draftAlightingTarget = draftAlightingTarget?.copy(leadStations = lead.coerceIn(1, 3))
    }

    fun clearDraftAlighting() {
        draftAlightingTarget = null
    }

    fun duplicateSubscription(rule: SubscriptionEntity) {
        val duration = (rule.endTimeMinute - rule.startTimeMinute).coerceIn(15, 180)
        val shiftedStart = (rule.startTimeMinute + 60).coerceAtMost(1439 - duration)
        val shiftedEnd = (shiftedStart + duration).coerceAtMost(1439)
        fromPicker = false
        replacing = false
        formError = null
        draft = rule.copy(
            id = 0L,
            startTimeMinute = shiftedStart,
            endTimeMinute = shiftedEnd,
            name = if (rule.nameFollowsTime) rule.name else "${rule.name.take(14)}副本",
        ).let { if (it.nameFollowsTime) it.withAutomaticName(true) else it }
        draftBackupRoutes = preferences.value.backupRoutes[rule.id].orEmpty()
        draftAlightingTarget = preferences.value.alightingTargets[rule.id]
        backupCandidates = emptyList()
        alightingStopCandidates = emptyList()
        notices.trySend("已复制为新订阅草稿，调整时间后保存即可")
    }

    fun boardAndStartDefaultAlighting(
        rule: SubscriptionEntity,
        row: RuntimeSnapshotEntity,
        target: DefaultAlightingTarget,
    ) {
        stop(row)
        viewModelScope.launch {
            try {
                val stats = withContext(Dispatchers.IO) { graph.directory.routeStat(rule.routeId) }
                val matched = BusJson.matchRouteStat(stats, rule.segmentId)
                val boardingSort = matched?.stations?.firstOrNull {
                    it.stationId.equals(rule.stationId, ignoreCase = true)
                }?.stationSort
                val buses = withContext(Dispatchers.IO) { graph.api.busesBySegment(rule.segmentId) }
                val chosenBus = if (boardingSort != null) {
                    buses.minByOrNull { kotlin.math.abs((it.arriveStationNo ?: 0) - boardingSort) }
                } else buses.firstOrNull()
                if (chosenBus == null) {
                    notices.trySend("暂未定位到在线车辆，可在地图页手动开启下车提醒")
                    return@launch
                }
                graph.alighting.start(
                    AlightingSession(
                        routeName = rule.shortRoute,
                        segmentId = rule.segmentId,
                        busNo = chosenBus.busNo.ifBlank { chosenBus.stableKey },
                        busName = chosenBus.displayName,
                        targetStationId = target.stationId,
                        targetStationName = target.stationName,
                        targetStationSort = target.stationSort,
                        leadStations = target.leadStations,
                        lastStationName = chosenBus.arriveStationName,
                        lastStationNo = chosenBus.arriveStationNo,
                    )
                )
                notices.trySend("已上车 · 开始守护 ${chosenBus.displayName} → ${target.stationName}")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notices.trySend("已停止等车；下车守护启动失败，可在地图页重试")
            }
        }
    }

    fun loadBackupCandidates() {
        val current = draft
        if (current.stationId.isBlank() || loadingBackupCandidates) return
        loadingBackupCandidates = true
        viewModelScope.launch {
            try {
                val list = withContext(Dispatchers.IO) {
                    graph.api.routes(current.stationId, current.stationLng, current.stationLat)
                        .filter {
                            it.routeName.isNotBlank() && it.routeId.isNotBlank() && it.segmentId.isNotBlank() &&
                                !it.segmentId.equals(current.segmentId, ignoreCase = true)
                        }
                        .distinctBy { it.segmentId }
                }
                backupCandidates = list
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notices.trySend("未能加载同站其他线路，请稍后重试")
            } finally {
                loadingBackupCandidates = false
            }
        }
    }

    fun toggleDraftBackupRoute(route: RouteDto) {
        val exists = draftBackupRoutes.any { it.segmentId.equals(route.segmentId, ignoreCase = true) }
        draftBackupRoutes = if (exists) {
            draftBackupRoutes.filterNot { it.segmentId.equals(route.segmentId, ignoreCase = true) }
        } else {
            if (draftBackupRoutes.size >= 2) {
                notices.trySend("最多添加 2 条同站备选线路")
                return
            }
            draftBackupRoutes + BackupRouteRef(route.routeId, route.label, route.segmentId, route.endStation)
        }
    }

    fun removeDraftBackupRoute(segmentId: String) {
        draftBackupRoutes = draftBackupRoutes.filterNot { it.segmentId.equals(segmentId, ignoreCase = true) }
    }

    fun createReturnSubscription(rule: SubscriptionEntity) {
        if (rule.routeId.isBlank()) {
            notices.trySend("当前订阅缺少线路信息")
            return
        }
        viewModelScope.launch {
            try {
                val stats = withContext(Dispatchers.IO) { graph.directory.routeStat(rule.routeId) }
                val opposite = stats.firstOrNull {
                    it.segmentId.isNotBlank() && !it.segmentId.equals(rule.segmentId, ignoreCase = true)
                }
                if (opposite == null) {
                    notices.trySend("未找到该线路的反方向数据")
                    return@launch
                }
                val returnStop = opposite.stations.firstOrNull {
                    rule.endStation.isNotBlank() && it.stationName == rule.endStation
                } ?: opposite.stations.firstOrNull {
                    rule.stationName.isNotBlank() && it.stationName == rule.stationName
                } ?: opposite.stations.firstOrNull()
                if (returnStop == null) {
                    notices.trySend("反方向暂无站点信息")
                    return@launch
                }
                val morning = rule.startTimeMinute < 12 * 60
                val startMin = if (morning) 17 * 60 + 30 else 7 * 60 + 50
                val endMin = if (morning) 18 * 60 + 30 else 8 * 60 + 30
                val draftReturn = SubscriptionEntity(
                    id = 0L,
                    stationId = returnStop.stationId,
                    stationName = returnStop.stationName,
                    stationRoadHint = returnStop.roadHint,
                    stationLat = returnStop.latitude,
                    stationLng = returnStop.longitude,
                    routeId = opposite.routeId.ifBlank { rule.routeId },
                    routeName = rule.routeName,
                    segmentId = opposite.segmentId,
                    endStation = opposite.endStation,
                    startTimeMinute = startMin,
                    endTimeMinute = endMin,
                    repeatDaysBitmask = rule.repeatDaysBitmask,
                    skipCnHolidays = rule.skipCnHolidays,
                    walkMinutes = rule.walkMinutes,
                    alertType = rule.alertType,
                    alertThreshold = rule.alertThreshold,
                    enableFloatingPill = rule.enableFloatingPill,
                    isEnabled = true,
                    departureReminder = rule.departureReminder,
                    reminderMode = rule.reminderMode,
                ).withAutomaticName(true)
                fromPicker = false
                replacing = false
                formError = null
                draft = draftReturn
                draftBackupRoutes = emptyList()
                backupCandidates = emptyList()
                navigate(Page.EDIT)
                notices.trySend("已生成返程草稿，请核对上车站与时间后保存")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notices.trySend(busErrorText(e))
            }
        }
    }

    fun startAlighting(session: AlightingSession) {
        graph.alighting.start(session)
    }

    fun stopAlighting() {
        graph.alighting.stop()
    }

    fun openMapForSummary(summary: RouteSummaryDto) {
        val existing = home.value?.rules?.firstOrNull {
            it.segmentId.equals(summary.segmentId, ignoreCase = true)
        }
        if (existing != null) {
            routeMap.open(existing)
        } else {
            val preview = SubscriptionEntity(
                id = 0L,
                routeId = summary.routeId,
                routeName = summary.label,
                segmentId = summary.segmentId,
                endStation = summary.endStation,
                stationName = summary.startStation,
                walkMinutes = 0,
            )
            routeMap.open(preview)
        }
        navigate(Page.MAP)
    }

    suspend fun exportBackupJson(): String = withContext(Dispatchers.IO) {
        val rules = graph.dao.all()
        val prefs = graph.prefs.data.first()
        SubscriptionBackupCodec.encode(rules, prefs.backupRoutes, prefs.alightingTargets)
    }

    fun importBackupJson(raw: String) {
        viewModelScope.launch {
            try {
                val decoded = withContext(Dispatchers.Default) { SubscriptionBackupCodec.decode(raw) }
                if (decoded.items.isEmpty()) {
                    notices.trySend("备份文件中没有有效的订阅规则")
                    return@launch
                }
                var imported = 0
                var skipped = 0
                withContext(Dispatchers.IO) {
                    val existingKeys = graph.dao.all().map { SubscriptionBackupCodec.duplicateKey(it) }.toMutableSet()
                    decoded.items.forEach { entry ->
                        val key = SubscriptionBackupCodec.duplicateKey(entry.rule)
                        if (key in existingKeys) {
                            skipped++
                            return@forEach
                        }
                        val err = graph.repository.save(entry.rule)
                        if (err == null) {
                            imported++
                            existingKeys += key
                            val assignedId = graph.dao.all()
                                .lastOrNull { SubscriptionBackupCodec.duplicateKey(it) == key }?.id
                            if (assignedId != null) {
                                if (entry.backupRoutes.isNotEmpty()) {
                                    graph.prefs.setBackupRoutes(assignedId, entry.backupRoutes)
                                }
                                if (entry.defaultAlighting != null) {
                                    graph.prefs.setAlightingTarget(assignedId, entry.defaultAlighting)
                                }
                            }
                        } else {
                            skipped++
                        }
                    }
                }
                refreshSchedule()
                notices.trySend("已导入 $imported 条订阅" + if (skipped > 0) "（跳过 $skipped 条重复/无效）" else "")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notices.trySend("导入失败：备份文件格式无法识别")
            }
        }
    }

    fun changeTarget() {
        replacing = true
        picker = PickerState(text = draft.stationName)
        page = Page.PICK
        search()
    }

    fun setPickerByRoute(byRoute: Boolean) {
        if (picker.byRoute == byRoute) return
        queryJob?.cancel()
        picker = PickerState(byRoute = byRoute)
    }

    fun changeQuery(text: String) {
        if (text != picker.text) {
            queryJob?.cancel()
            picker = PickerState(text = text, byRoute = picker.byRoute)
        }
    }

    fun search() {
        val query = picker.text.trim()
        if (query.isEmpty() || picker.searching) return
        val byRoute = picker.byRoute
        queryJob?.cancel()
        picker = PickerState(text = query, byRoute = byRoute, searched = true, searching = true)
        queryJob = viewModelScope.launch {
            try {
                if (byRoute) {
                    val all = withContext(Dispatchers.IO) { graph.directory.allRoutes() }
                    picker = picker.copy(routeMatches = RouteSearchMatcher.filter(all, query), searching = false)
                } else {
                    val results = withContext(Dispatchers.IO) { graph.api.search(query) }
                    picker = picker.copy(stations = results, searching = false)
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { picker = picker.copy(searching = false, message = busErrorText(e)) }
        }
    }

    fun choosePickerRoute(summary: RouteSummaryDto) {
        queryJob?.cancel()
        picker = picker.copy(
            pickedSummary = summary,
            routeStops = emptyList(),
            station = null,
            route = null,
            loadingRoutes = true,
            message = null,
        )
        queryJob = viewModelScope.launch {
            try {
                val stats = withContext(Dispatchers.IO) { graph.directory.routeStat(summary.routeId) }
                val matched = BusJson.matchRouteStat(stats, summary.segmentId)
                val stops = matched?.stations.orEmpty()
                    .filter { it.stationId.isNotBlank() && it.stationName.isNotBlank() }
                    .sortedBy { it.stationSort ?: Int.MAX_VALUE }
                picker = picker.copy(loadingRoutes = false, routeStops = stops)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { picker = picker.copy(loadingRoutes = false, message = busErrorText(e)) }
        }
    }

    fun showPickerRoutes() {
        queryJob?.cancel()
        picker = picker.copy(pickedSummary = null, routeStops = emptyList(), station = null, route = null, loadingRoutes = false, message = null)
    }

    fun selectPickerRouteStop(stop: RouteStatStationDto) {
        val summary = picker.pickedSummary ?: return
        val stationDto = StationDto(
            stationId = stop.stationId,
            stationName = stop.stationName,
            latitude = stop.latitude,
            longitude = stop.longitude,
            stationRoad = stop.stationRoad,
            stationDirect = stop.stationDirect,
        )
        val routeDto = RouteDto(
            routeId = summary.routeId,
            routeName = summary.routeName,
            segmentId = summary.segmentId,
            startStation = summary.startStation,
            endStation = summary.endStation,
            startTime = summary.startTime,
            endTime = summary.endTime,
        )
        picker = picker.copy(station = stationDto, route = routeDto)
    }

    fun showStations() {
        queryJob?.cancel()
        picker = picker.copy(station = null, route = null, routes = emptyList(),
            loadingRoutes = false, message = null)
    }

    fun choose(station: StationDto) {
        queryJob?.cancel()
        picker = picker.copy(station = station, route = null, routes = emptyList(),
            loadingRoutes = true, message = null)
        queryJob = viewModelScope.launch {
            try {
                val list = withContext(Dispatchers.IO) {
                    graph.api.routes(station.stationId, station.longitude, station.latitude)
                        .filter { it.routeName.isNotBlank() && it.routeId.isNotBlank() && it.segmentId.isNotBlank() }
                        .distinctBy { it.segmentId }
                }
                picker = picker.copy(loadingRoutes = false, routes = list)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { picker = picker.copy(loadingRoutes = false, message = busErrorText(e)) }
        }
    }

    fun select(route: RouteDto) { picker = picker.copy(route = route) }
    fun accept() {
        val station = picker.station ?: return
        val route = picker.route ?: return
        updateDraft(draft.withTarget(station, route))
        page = Page.EDIT
    }

    fun openLive(rule: SubscriptionEntity? = null) {
        lookup.open(rule)
        navigate(Page.LIVE)
    }

    fun openMap(subscriptionId: Long) {
        val cached = home.value?.rules?.firstOrNull { it.id == subscriptionId }
        if (cached != null) {
            routeMap.open(cached)
            navigate(Page.MAP)
            return
        }
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) { graph.dao.get(subscriptionId) }
            if (loaded != null) {
                routeMap.open(loaded)
                navigate(Page.MAP)
            } else {
                notices.trySend("未找到该盯车订阅")
            }
        }
    }

    fun openMapForRoute(station: StationDto, route: RouteDto) {
        val existing = home.value?.rules?.firstOrNull {
            it.stationId.equals(station.stationId, ignoreCase = true) &&
                it.segmentId.equals(route.segmentId, ignoreCase = true)
        }
        if (existing != null) {
            routeMap.open(existing, BusStateEvaluator.evaluate(route, existing.walkMinutes))
        } else {
            val preview = SubscriptionEntity(id = 0L, walkMinutes = 0).withTarget(station, route)
            routeMap.open(preview, BusStateEvaluator.evaluate(route, 0))
        }
        navigate(Page.MAP)
    }

    fun subscribe(station: StationDto, route: RouteDto) {
        fromPicker = false
        replacing = false
        draft = SubscriptionEntity().withAutomaticName(true).withTarget(station, route)
        formError = null
        navigate(Page.EDIT)
    }

    fun subscribeFromPreview(preview: SubscriptionEntity) {
        fromPicker = false
        replacing = false
        draft = SubscriptionEntity(
            stationId = preview.stationId,
            stationName = preview.stationName,
            stationRoadHint = preview.stationRoadHint,
            stationLat = preview.stationLat,
            stationLng = preview.stationLng,
            routeId = preview.routeId,
            routeName = preview.routeName,
            segmentId = preview.segmentId,
            endStation = preview.endStation,
        ).withAutomaticName(true)
        formError = null
        navigate(Page.EDIT)
    }

    fun updateDraft(value: SubscriptionEntity) {
        if (!saving) {
            draft = value
            formError = null
        }
    }

    fun save() {
        if (saving) return
        val value = draft
        val backups = draftBackupRoutes
        val alightingTarget = draftAlightingTarget
        formError = SubscriptionRules.validate(value, home.value?.rules.orEmpty())
        if (formError != null) return
        saving = true
        viewModelScope.launch {
            try {
                formError = withContext(Dispatchers.IO) { graph.repository.save(value) }
                if (formError == null) {
                    withContext(Dispatchers.IO) {
                        val savedId = if (value.id > 0L) value.id
                        else graph.dao.all().maxByOrNull { it.id }?.id
                        if (savedId != null) {
                            graph.prefs.setBackupRoutes(savedId, backups)
                            graph.prefs.setAlightingTarget(savedId, alightingTarget)
                        }
                    }
                    navigate(Page.HOME)
                    notices.trySend("订阅已保存")
                    refreshSchedule()
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { formError = "保存失败，请检查设备存储空间后重试" }
            finally { saving = false }
        }
    }

    fun setEnabled(rule: SubscriptionEntity, enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val error = graph.repository.save(rule.copy(isEnabled = enabled))
            if (error != null) notices.trySend(error)
            else if (enabled) refreshSchedule()
        }
    }

    fun delete() {
        if (saving) return
        saving = true
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { graph.repository.delete(draft.id) }
                navigate(Page.HOME)
                notices.trySend("订阅已删除")
            } finally { saving = false }
        }
    }

    fun send(action: String, id: Long, token: Long = 0) {
        if (!BusMonitorService.send(getApplication(), action, id, token))
            notices.trySend("系统限制了后台运行，请检查权限设置")
    }

    fun stop(row: RuntimeSnapshotEntity) {
        graph.scope.launch {
            val id = row.subscriptionId ?: return@launch
            if (!graph.repository.stopByUser(id, row.sessionStartEpochMs)) return@launch
            if (row.isTemporaryMode) {
                refreshSchedule()
                notices.trySend("临时盯车已结束，定时计划不变")
            } else if (graph.dao.snoozes().any { it.subscriptionId == id && it.date == ZonedDateTime.now().toLocalDate().toString() }) {
                notices.trySend("今日计划已暂停，可在订阅卡片上恢复")
            }
        }
    }

    fun restoreToday(id: Long) {
        graph.scope.launch {
            if (!graph.repository.restoreToday(id)) {
                ticks.value = System.currentTimeMillis()
                return@launch
            }
            val rule = graph.dao.get(id) ?: return@launch
            val now = ZonedDateTime.now()
            val message = when {
                !rule.isEnabled -> "已取消今日暂停，订阅开关仍关闭"
                !graph.prefs.data.first().foregroundEnabled -> "已取消今日暂停，请开启前台服务以自动盯车"
                graph.calculator.activeEnd(rule, now) != null -> {
                    val active = graph.repository.restore()
                    if (active != null && active.rule.id != id && active.snapshot.isTemporaryMode)
                        "计划已恢复，临时盯车结束后会补查仍在进行的时段"
                    else "今日计划已恢复，按原定结束时间盯车"
                }
                else -> graph.calculator.next(rule, now)?.let {
                    "已取消今日暂停，下次盯车 ${nextText(it)}"
                } ?: "已取消今日暂停，当前没有可用时段"
            }
            refreshSchedule()
            notices.trySend(message)
        }
    }

    fun setIslandEnabled(enabled: Boolean) {
        graph.scope.launch { graph.prefs.setIslandEnabled(enabled) }
    }

    fun placeIsland(placement: com.suzhou.bussentinel.overlay.IslandPlacement) {
        viewModelScope.launch { graph.prefs.island(placement) }
    }

    fun setRearPersistent(enabled: Boolean) {
        viewModelScope.launch { graph.prefs.rearPersistent(enabled) }
    }

    fun setRear(enabled: Boolean, percent: Int, onRight: Boolean) {
        viewModelScope.launch { graph.prefs.rear(enabled, percent, onRight) }
    }

    fun checkUpdateOnStartup(currentVersion: String) {
        if (startupUpdateChecked) return
        startupUpdateChecked = true
        viewModelScope.launch {
            runCatching {
                val ignored = graph.prefs.data.first().ignoredUpdateVersion
                val latest = AppUpdateChecker.checkLatest()
                if (AppUpdateChecker.compareVersions(currentVersion, latest.versionName) < 0 &&
                    !latest.versionName.equals(ignored, ignoreCase = true)
                ) {
                    availableUpdate = latest
                }
            }
        }
    }

    fun dismissUpdateDialog() {
        availableUpdate = null
    }

    fun ignoreUpdateVersion(version: String) {
        availableUpdate = null
        graph.scope.launch { graph.prefs.ignoreUpdateVersion(version) }
    }
}
