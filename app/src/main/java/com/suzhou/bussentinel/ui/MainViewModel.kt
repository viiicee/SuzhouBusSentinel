package com.suzhou.bussentinel.ui

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.suzhou.bussentinel.data.api.*
import com.suzhou.bussentinel.data.local.*
import com.suzhou.bussentinel.domain.logic.BusStateEvaluator
import com.suzhou.bussentinel.domain.logic.SubscriptionRules
import com.suzhou.bussentinel.domain.logic.withAutomaticName
import com.suzhou.bussentinel.domain.model.nextText
import com.suzhou.bussentinel.graph
import com.suzhou.bussentinel.service.BusMonitorService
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
    val searched: Boolean = false,
    val searching: Boolean = false,
    val stations: List<StationDto> = emptyList(),
    val station: StationDto? = null,
    val loadingRoutes: Boolean = false,
    val routes: List<RouteDto> = emptyList(),
    val route: RouteDto? = null,
    val message: String? = null,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val graph = app.graph
    internal val lookup = LiveLookup(viewModelScope, { graph.api })
    internal val routeMap = RouteMapController(viewModelScope, { graph.api })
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
    var saving by mutableStateOf(false)
        private set
    var formError by mutableStateOf<String?>(null)
        private set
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
        page = Page.EDIT
    }

    fun changeTarget() {
        replacing = true
        picker = PickerState(text = draft.stationName)
        page = Page.PICK
        search()
    }

    fun changeQuery(text: String) {
        if (text != picker.text) {
            queryJob?.cancel()
            picker = PickerState(text = text)
        }
    }

    fun search() {
        val query = picker.text.trim()
        if (query.isEmpty() || picker.searching) return
        queryJob?.cancel()
        picker = PickerState(text = query, searched = true, searching = true)
        queryJob = viewModelScope.launch {
            try {
                val results = withContext(Dispatchers.IO) { graph.api.search(query) }
                picker = picker.copy(stations = results, searching = false)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { picker = picker.copy(searching = false, message = busErrorText(e)) }
        }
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
        formError = SubscriptionRules.validate(value, home.value?.rules.orEmpty())
        if (formError != null) return
        saving = true
        viewModelScope.launch {
            try {
                formError = withContext(Dispatchers.IO) { graph.repository.save(value) }
                if (formError == null) {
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
}
