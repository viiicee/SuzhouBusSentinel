package com.suzhou.bussentinel.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.suzhou.bussentinel.data.api.StationDto
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.domain.model.*
import com.suzhou.bussentinel.ui.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val boardClock = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)

@Composable
internal fun LiveLookupScreen(vm: MainViewModel, rules: List<SubscriptionEntity>) {
    val lookup = vm.lookup
    val state by lookup.state.collectAsStateWithLifecycle()
    val visible = vm.page == Page.LIVE && !LocalLiveOverview.current
    LifecycleResumeEffect(visible) {
        lookup.setVisible(visible)
        onPauseOrDispose { lookup.setVisible(false) }
    }
    val focus = LocalFocusManager.current
    val station = state.station
    fun search() {
        focus.clearFocus()
        lookup.search()
    }
    Column(Modifier.fillMaxSize()) {
        Header("实时查车", vm::back) {
            if (station != null) {
                IconButton({ focus.clearFocus(); lookup.refresh() }, enabled = !state.loading) {
                    if (state.loading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Default.Refresh, "刷新车况", tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
        if (station == null) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = state.searchMode == LookupSearchMode.STATION,
                    onClick = { focus.clearFocus(); lookup.setSearchMode(LookupSearchMode.STATION) },
                    label = { Text("搜站名") }
                )
                FilterChip(
                    selected = state.searchMode == LookupSearchMode.ROUTE,
                    onClick = { focus.clearFocus(); lookup.setSearchMode(LookupSearchMode.ROUTE) },
                    label = { Text("搜线路号") }
                )
            }
            if (state.searchMode == LookupSearchMode.ROUTE) {
                RouteNumberSearchBar(state.query, state.loading, lookup::changeQuery, ::search)
                RouteSearchResults(state, lookup, vm, ::search)
            } else {
                StationSearchBar(state.query, state.loading, lookup::changeQuery, ::search)
                StationResults(state, rules, lookup, ::search)
            }
        } else key(station.stationId) {
            StationBoard(station, state, vm)
        }
    }
}

@Composable
private fun RouteNumberSearchBar(
    text: String, searching: Boolean, change: (String) -> Unit, onSearch: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(top = 3.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = change,
            modifier = Modifier.weight(1f).submitOnEnter { if (!searching) onSearch() },
            singleLine = true,
            label = { Text("公交线路号") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            placeholder = { Text("如 89、快线2、游1") },
            trailingIcon = if (text.isNotEmpty()) {
                {
                    IconButton({ change("") }) {
                        Icon(Icons.Default.Close, "清空线路")
                    }
                }
            } else null,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { if (!searching) onSearch() }),
            shape = MaterialTheme.shapes.medium,
        )
        Button(
            onClick = onSearch,
            enabled = text.isNotBlank() && !searching,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.heightIn(min = 54.dp).padding(top = 4.dp),
            contentPadding = PaddingValues(horizontal = 18.dp),
        ) { Text("搜索") }
    }
}

@Composable
private fun RouteSearchResults(
    state: LookupState, lookup: LiveLookup, vm: MainViewModel, retry: () -> Unit,
) {
    val focus = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme
    val selected = state.selectedRouteSummary
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        when {
            state.loading -> item { Busy(if (selected == null) "正在查询苏州公交线路…" else "正在加载沿线站点…") }
            state.error != null -> item { LookupError(state.error, false, retry) }
            selected != null -> {
                item {
                    SurfaceCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            BusBadge(selected.label, Modifier.widthIn(max = 120.dp))
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text("往 ${selected.endStation}", style = MaterialTheme.typography.titleSmall)
                                if (selected.startStation.isNotBlank()) Hint("始发 ${selected.startStation}")
                            }
                            TextButton({ vm.openMapForSummary(selected) }) {
                                Icon(Icons.Default.Place, null, Modifier.size(18.dp))
                                Text("看地图")
                            }
                        }
                    }
                }
                item {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Heading("选择上车站点（共 ${state.routeStations.size} 站）")
                        Spacer(Modifier.weight(1f))
                        TextButton(lookup::backToRouteList) { Text("换线路") }
                    }
                }
                items(state.routeStations, key = { "${it.stationId}_${it.stationSort}" }) { stop ->
                    SurfaceCard(onClick = { focus.clearFocus(); lookup.selectRouteStop(stop, selected) }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = stop.stationSort?.toString() ?: "•",
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.primary,
                                modifier = Modifier.widthIn(min = 28.dp),
                            )
                            Column(Modifier.weight(1f)) {
                                Text(stop.stationName, style = MaterialTheme.typography.titleSmall)
                                val hint = listOfNotNull(
                                    stop.roadHint.takeIf { it.isNotBlank() },
                                    if (stop.tempCancelStop == 1) "临时取消停靠" else null
                                ).joinToString(" · ")
                                if (hint.isNotBlank()) Hint(hint)
                            }
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = colors.outline)
                        }
                    }
                }
            }
            !state.searched -> item {
                SurfaceCard {
                    Heading("按线路号直查", Icons.Default.Search)
                    Hint("输入线路号直接看双向路线地图，或按沿线站点查车与订阅。")
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("89", "快线2", "1").forEach { code ->
                            SuggestionChip({ focus.clearFocus(); lookup.search(code) }, { Text("${code}路") })
                        }
                    }
                }
            }
            state.routeMatches.isEmpty() -> item {
                SurfaceCard {
                    Heading("没有找到「${state.query}」")
                    Hint("试试输入纯数字线路号（如 89）或前缀（如 快线2、游1）。")
                }
            }
            else -> {
                item {
                    Heading("匹配线路（${state.routeMatches.size} 条方向）")
                    Hint("点「看地图」直接看实时车辆位置，点卡片选沿线站点。")
                }
                items(state.routeMatches, key = { it.segmentId }) { summary ->
                    SurfaceCard(onClick = { focus.clearFocus(); lookup.chooseRouteSummary(summary) }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            BusBadge(summary.label, Modifier.widthIn(max = 120.dp))
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = if (summary.endStation.isBlank()) summary.label else "往 ${summary.endStation}",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                val sub = listOfNotNull(
                                    summary.startStation.takeIf { it.isNotBlank() }?.let { "始发 $it" },
                                    if (!summary.startTime.isNullOrBlank() && !summary.endTime.isNullOrBlank())
                                        "${summary.startTime}–${summary.endTime}" else null
                                ).joinToString(" · ")
                                if (sub.isNotBlank()) Hint(sub)
                            }
                            TextButton({ focus.clearFocus(); vm.openMapForSummary(summary) },
                                contentPadding = PaddingValues(horizontal = 6.dp)) {
                                Icon(Icons.Default.Place, null, Modifier.size(18.dp))
                                Text("地图")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StationResults(
    state: LookupState, rules: List<SubscriptionEntity>, lookup: LiveLookup, retry: () -> Unit,
) {
    val focus = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme
    val recent by lookup.recentStations.collectAsStateWithLifecycle()
    val shortcuts = remember(rules) { deduplicateShortcutRules(rules) }
    val scroll = key(state.searched, state.loading) { rememberLazyListState() }
    LazyColumn(Modifier.fillMaxSize(), state = scroll, contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when {
            state.loading -> item { Busy("正在搜索站点…") }
            state.error != null -> item { LookupError(state.error, false, retry) }
            !state.searched -> {
                item {
                    SurfaceCard {
                        Heading("想在哪一站上车？", Icons.Default.Place)
                        Hint("查全站线路和最近两班车。无需订阅，离开页面即停止刷新。")
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("星海广场", "苏州中心").forEach { name ->
                                SuggestionChip({ focus.clearFocus(); lookup.search(name) }, { Text(name) })
                            }
                        }
                    }
                }
                if (recent.isNotEmpty()) {
                    item {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("最近查看", Modifier.weight(1f).semantics { heading() },
                                style = MaterialTheme.typography.titleMedium)
                            TextButton(lookup::clearRecent) { Text("清空") }
                        }
                    }
                    items(recent, key = { "recent_${it.stationId}" }) { station ->
                        StationResult(station) { focus.clearFocus(); lookup.select(station) }
                    }
                }
                if (shortcuts.isNotEmpty()) item {
                    Spacer(Modifier.height(12.dp))
                    Heading("从订阅快速查车")
                    Hint("只看车况，当前盯车和提醒照常运行。")
                }
                items(shortcuts, key = { it.id }) { rule ->
                    SurfaceCard(onClick = { focus.clearFocus(); lookup.shortcut(rule) }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            BusBadge(rule.shortRoute, Modifier.widthIn(max = 120.dp))
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(rule.stationName, style = MaterialTheme.typography.titleSmall)
                                Hint(listOfNotNull(rule.name, rule.endStation.takeIf { it.isNotBlank() }
                                    ?.let { "往 $it" }).joinToString(" · "))
                            }
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = colors.outline)
                        }
                    }
                }
            }
            state.stations.isEmpty() -> item {
                SurfaceCard {
                    Heading("没有找到这个站点")
                    Hint("试试站名中的两三个字，或检查是否输入了线路号。")
                }
            }
            else -> {
                item {
                    Heading("选择上车站台")
                    Hint("找到 ${state.stations.size} 个站台，请核对道路和方向。")
                }
                items(state.stations, key = { it.stationId }) { station ->
                    StationResult(station) { focus.clearFocus(); lookup.select(station) }
                }
            }
        }
    }
}

@Composable
private fun StationResult(station: StationDto, choose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    SurfaceCard(onClick = choose) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Place, null, Modifier.size(21.dp), colors.primary)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(station.stationName, style = MaterialTheme.typography.titleMedium)
                Hint(station.description.ifBlank { "站台 ${station.stationId}" }, Modifier.padding(top = 3.dp))
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = colors.outline)
        }
    }
}

@Composable
private fun StationBoard(station: StationDto, state: LookupState, vm: MainViewModel) {
    val lookup = vm.lookup
    val focus = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme
    val routes = state.visibleRoutes
    val updated = state.updatedAt
    val at = updated?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()) }
    val scroll = key(state.filter, state.target?.segmentId) { rememberLazyListState() }
    Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 10.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(station.stationName, style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() })
            if (station.description.isNotBlank()) Hint(station.description, Modifier.padding(top = 3.dp))
        }
        TextButton({ focus.clearFocus(); lookup.changeStation() }) { Text("换站") }
    }
    if (at != null) {
        val status = if (state.error == null) "更新 · 每 15 秒刷新" else "上次更新"
        Hint("${at.format(boardClock)} $status", Modifier.padding(start = 18.dp, bottom = 4.dp)
            .testTag("board-time"), if (state.error != null) colors.error else colors.onSurfaceVariant)
    }
    LazyColumn(Modifier.fillMaxSize(), state = scroll, contentPadding = PaddingValues(16.dp, 6.dp, 16.dp, 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (state.target != null) item(key = "target") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("${state.target.name} · ${state.target.shortRoute}", Modifier.weight(1f),
                    color = colors.primary, style = MaterialTheme.typography.titleSmall)
                TextButton({ lookup.filter("") }) { Text("查看全站线路") }
            }
        } else if (state.routes.isNotEmpty() || state.filter.isNotEmpty()) item(key = "filter") {
            OutlinedTextField(state.filter, lookup::filter,
                modifier = Modifier.fillMaxWidth().testTag("route-filter").submitOnEnter { focus.clearFocus() },
                singleLine = true,
                placeholder = { Text("筛选线路号或终点站", style = MaterialTheme.typography.bodyMedium) },
                leadingIcon = { Icon(Icons.Default.Search, null, Modifier.size(21.dp)) },
                trailingIcon = {
                    if (state.filter.isNotEmpty()) IconButton({ lookup.filter(""); focus.clearFocus() }) {
                        Icon(Icons.Default.Close, "清空筛选")
                    } else Hint("${routes.size} 条", Modifier.padding(end = 14.dp))
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }), shape = MaterialTheme.shapes.medium)
        }
        if (state.error != null) item(key = "error") {
            LookupError(state.error, updated != null, lookup::refresh)
        }
        when {
            updated == null && state.loading -> item { Busy("正在获取实时车况…") }
            updated != null && routes.isEmpty() -> item {
                SurfaceCard {
                    Heading(when {
                        state.target != null -> "暂未找到订阅的行驶方向"
                        state.filter.isNotBlank() -> "没有匹配的线路"
                        else -> "该站暂无线路信息"
                    })
                    Hint(when {
                        state.target != null -> "查看全站线路，或换站确认上车方向。"
                        state.filter.isNotBlank() -> "换个线路号或终点站试试。"
                        else -> "请确认站台方向，或稍后重试。"
                    })
                }
            }
            at != null -> items(routes, key = { it.boardKey }) { route ->
                LiveRouteCard(
                    route = route,
                    time = at.toLocalTime(),
                    stale = state.error != null,
                    openMap = {
                        focus.clearFocus()
                        vm.openMapForRoute(station, route)
                    },
                    subscribe = {
                        focus.clearFocus()
                        vm.subscribe(station, route)
                    },
                )
            }
        }
    }
}

@Composable
private fun LookupError(message: String, previous: Boolean, retry: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = colors.tertiaryContainer) {
        Row(Modifier.padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(if (previous) "刷新失败，以下为上次车况。$message" else message,
                Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                color = colors.onTertiaryContainer, style = MaterialTheme.typography.bodyMedium)
            TextButton(retry) { Text("重试", color = colors.onTertiaryContainer) }
        }
    }
}
