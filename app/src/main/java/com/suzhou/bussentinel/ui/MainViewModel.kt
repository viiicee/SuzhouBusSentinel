package com.suzhou.bussentinel.ui

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.suzhou.bussentinel.data.api.*
import com.suzhou.bussentinel.data.local.*
import com.suzhou.bussentinel.domain.logic.SubscriptionRules
import com.suzhou.bussentinel.domain.logic.withAutomaticName
import com.suzhou.bussentinel.graph
import com.suzhou.bussentinel.service.BusMonitorService
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.ZonedDateTime
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*

enum class Page { HOME, PICK, EDIT, PERMISSIONS, REAR, ISLAND, GUIDE }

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
            if (graph.activeLoop?.backgroundJob == true ||
                graph.repository.mayResume(session.rule.id, session.token)) {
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
        if (to == Page.HOME) parents.clear() else parents.addLast(page)
        page = to
    }

    fun back() {
        if (saving) return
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
            catch (e: Exception) { picker = picker.copy(searching = false, message = errorText(e)) }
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
            catch (e: Exception) { picker = picker.copy(loadingRoutes = false, message = errorText(e)) }
        }
    }

    private fun errorText(error: Exception) = when (error) {
        is SocketTimeoutException -> "公交接口响应超时，请稍后重试"
        is UnknownHostException -> "无法连接公交服务，请检查网络"
        is DecryptionHeaderMissingException -> "公交数据缺少解密信息，请稍后重试"
        is BusResponseException -> error.message?.take(80)?.ifBlank { null } ?: "公交服务暂不可用"
        else -> "获取车况失败，请检查网络后重试"
    }

    fun select(route: RouteDto) { picker = picker.copy(route = route) }
    fun accept() {
        val station = picker.station ?: return
        val route = picker.route ?: return
        updateDraft(draft.copy(stationId = station.stationId, stationName = station.stationName,
            stationRoadHint = station.hint, stationLat = station.latitude, stationLng = station.longitude,
            routeId = route.routeId, routeName = route.label, segmentId = route.segmentId,
            endStation = route.endStation))
        page = Page.EDIT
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
            graph.repository.finish(row.subscriptionId ?: return@launch, row.sessionStartEpochMs, today = true)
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
