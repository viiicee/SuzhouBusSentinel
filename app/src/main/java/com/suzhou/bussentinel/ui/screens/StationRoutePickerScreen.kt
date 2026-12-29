package com.suzhou.bussentinel.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.suzhou.bussentinel.domain.logic.BusStateEvaluator
import com.suzhou.bussentinel.domain.model.compactRouteName
import com.suzhou.bussentinel.ui.MainViewModel

@Composable
fun StationRoutePickerScreen(vm: MainViewModel) {
    val state = vm.picker
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val input = remember { FocusRequester() }
    // A new result set starts at the top. Avoid forcing a second measure inside Scaffold.
    val scroll = key(state.station?.stationId, state.searching) { rememberLazyListState() }
    fun search() {
        focus.clearFocus()
        vm.search()
    }
    LaunchedEffect(Unit) {
        if (state.text.isBlank()) input.requestFocus()
    }
    Column(Modifier.fillMaxSize()) {
        Header("选择站点与线路", vm::back)
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(top = 3.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(state.text, vm::changeQuery,
                modifier = Modifier.weight(1f).focusRequester(input), singleLine = true,
                label = { Text("上车站名") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                placeholder = { Text("如：星海广场") },
                trailingIcon = if (state.text.isNotEmpty()) { {
                    IconButton({ vm.changeQuery(""); input.requestFocus() }) {
                        Icon(Icons.Default.Close, "清空站名")
                    }
                } } else null,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { search() }),
                shape = MaterialTheme.shapes.medium)
            Button(::search, enabled = state.text.isNotBlank() && !state.searching,
                shape = MaterialTheme.shapes.medium, modifier = Modifier.height(54.dp).padding(top = 4.dp),
                contentPadding = PaddingValues(horizontal = 18.dp)) { Text("搜索") }
        }
        LazyColumn(Modifier.weight(1f), scroll, contentPadding = PaddingValues(18.dp, 8.dp, 18.dp, 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when {
                state.searching -> item { Busy("正在搜索站点…") }
                !state.searched -> item {
                    SurfaceCard {
                        Heading("从哪一站上车？", Icons.Default.Place)
                        Hint("输入站名，选择道路和方向。车况来自苏州公交，无需开启定位。")
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("星海广场", "苏州中心").forEach { example ->
                                SuggestionChip({ vm.changeQuery(example); search() }, { Text(example) })
                            }
                        }
                    }
                }
                state.stations.isEmpty() && state.message == null -> item {
                    Text("没找到「${state.text}」", style = MaterialTheme.typography.titleMedium)
                    Hint("试试站名中的两个或三个字。")
                }
                state.stations.isNotEmpty() -> {
                    item {
                        if (state.station == null) {
                            Heading("1  选择上车站点")
                            Hint("共 ${state.stations.size} 个站点，请确认道路和方向")
                        } else Heading("1  已选站点")
                    }
                    val shown = state.station?.let { listOf(it) } ?: state.stations
                    items(shown, key = { "station_${it.stationId}" }) { station ->
                        val checked = station == state.station
                        SurfaceCard(Modifier.semantics { selected = checked },
                            selected = checked, onClick = {
                                focus.clearFocus()
                                if (checked) vm.showStations() else vm.choose(station)
                            }) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(station.stationName, fontWeight = FontWeight.Bold)
                                    val hint = listOfNotNull(station.hint.takeIf(String::isNotBlank),
                                        station.stationNum?.takeIf(String::isNotBlank)).joinToString("  ·  ")
                                    Hint(hint.ifBlank { "点击查看经过线路" }, Modifier.padding(top = 4.dp))
                                }
                                if (checked) Text("重选", color = colors.primary, style = MaterialTheme.typography.labelLarge)
                                else Icon(Icons.Default.Place, null, tint = colors.outline)
                            }
                        }
                    }
                }
            }
            val selectedStation = state.station
            if (selectedStation != null) {
                item {
                    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Heading("2  选择一条线路")
                            Hint("按终点站确认行驶方向")
                        }
                        IconButton({ vm.choose(selectedStation) }, enabled = !state.loadingRoutes) {
                            Icon(Icons.Default.Refresh, "刷新实时预览", tint = colors.primary)
                        }
                    }
                }
                if (state.loadingRoutes) item { Busy("正在获取实时车况…") }
                else if (state.routes.isEmpty() && state.message == null) item {
                    Hint("当前站点没有可订阅的线路，请重选方向或稍后刷新。")
                }
                items(state.routes, key = { "route_${it.segmentId}" }) { route ->
                    val model = remember(route) { BusStateEvaluator.evaluate(route, 0) }
                    val checked = state.route?.segmentId == route.segmentId
                    SurfaceCard(Modifier.semantics { selected = checked; role = Role.RadioButton },
                        selected = checked, onClick = { vm.select(route) }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(if (route.endStation.isBlank()) route.label else compactRouteName(route.label),
                                color = colors.primary, style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.widthIn(max = 124.dp))
                            Spacer(Modifier.width(12.dp))
                            Text(if (route.endStation.isBlank()) "终点待确认" else "往 ${route.endStation}",
                                Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            RadioButton(checked, null, Modifier.padding(start = 6.dp))
                        }
                        Spacer(Modifier.height(8.dp))
                        Text("最近  ${model.first.full}", color = colors.onSurface, style = MaterialTheme.typography.bodyMedium)
                        if (model.secondLine != model.first.timeText || model.first.effectiveMinutes != null)
                            Hint("下班  ${model.secondLine}", Modifier.padding(top = 3.dp))
                        if (!route.startTime.isNullOrBlank() && !route.endTime.isNullOrBlank())
                            Hint("运营  ${route.startTime} – ${route.endTime}", Modifier.padding(top = 3.dp))
                    }
                }
            }
            state.message?.let { message ->
                item {
                    SurfaceCard {
                        Text(message, color = colors.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                        TextButton({ if (selectedStation == null) search() else vm.choose(selectedStation) }) {
                            Text("重新加载")
                        }
                    }
                }
            }
        }
        if (state.station != null) {
            PrimaryButton("下一步 · 配置时间与提醒", vm::accept,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                enabled = state.route != null)
        }
    }
}
