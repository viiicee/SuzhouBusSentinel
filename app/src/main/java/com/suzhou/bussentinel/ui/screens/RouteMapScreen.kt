package com.suzhou.bussentinel.ui.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.suzhou.bussentinel.data.api.RealtimeBusDto
import com.suzhou.bussentinel.data.api.RouteStatStationDto
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.data.local.UserPrefs
import com.suzhou.bussentinel.domain.logic.AlightingSession
import com.suzhou.bussentinel.domain.logic.BusStateEvaluator
import com.suzhou.bussentinel.domain.model.ageText
import com.suzhou.bussentinel.domain.model.compactRouteName
import com.suzhou.bussentinel.domain.model.shortRoute
import com.suzhou.bussentinel.service.BusMonitorService
import com.suzhou.bussentinel.ui.MainViewModel
import com.suzhou.bussentinel.ui.map.MapBaseLayer
import com.suzhou.bussentinel.ui.map.RouteMapRenderer
import com.suzhou.bussentinel.ui.map.RouteMapTiles
import com.suzhou.bussentinel.ui.theme.*
import kotlinx.coroutines.delay
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView

@Composable
fun RouteMapScreen(
    vm: MainViewModel,
    prefs: UserPrefs,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val mapState by vm.routeMap.state.collectAsStateWithLifecycle()
    val home by vm.home.collectAsStateWithLifecycle()
    val alighting by vm.alightingSession.collectAsStateWithLifecycle()

    val rule = home?.rules?.firstOrNull { it.id != 0L && it.id == mapState.subscriptionId } ?: mapState.rule
    LaunchedEffect(rule) {
        if (rule != null && rule.id > 0L) vm.routeMap.syncRule(rule)
    }

    val activeSnapshot = home?.snapshot
    val isMonitoringThis = activeSnapshot != null && rule != null && rule.id > 0L && activeSnapshot.subscriptionId == rule.id
    val effectiveForecast = mapState.forecast
        ?: activeSnapshot?.takeIf { isMonitoringThis && mapState.previewStation == null && it.lastSuccessEpochMs > 0L }
            ?.let { BusStateEvaluator.restore(it, rule?.walkMinutes ?: 0) }

    var confirmStartPaused by remember { mutableStateOf<SubscriptionEntity?>(null) }
    var confirmReplace by remember { mutableStateOf<SubscriptionEntity?>(null) }
    var showAlightingDialog by remember { mutableStateOf(false) }
    var showStationList by remember { mutableStateOf(false) }
    var followedBusName by remember { mutableStateOf<String?>(null) }
    val systemDark = isSystemInDarkTheme()
    var darkMap by remember(systemDark) { mutableStateOf(systemDark) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    val mapHolder = remember {
        RouteMapTiles.configureOsmdroid(context)
        val view = MapView(context).apply {
            setTileSource(RouteMapTiles.tileSourceFor(MapBaseLayer.AMAP))
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            isTilesScaledToDpi = true
            minZoomLevel = 4.0
            maxZoomLevel = 19.0
        }
        view to RouteMapRenderer(
            context = context,
            mapView = view,
            onStationSelected = { tappedStation -> vm.routeMap.selectPreviewStation(tappedStation) },
            onFollowChanged = { name -> followedBusName = name },
        )
    }
    val mapView = mapHolder.first
    val renderer = mapHolder.second

    DisposableEffect(lifecycleOwner, mapView) {
        var detached = false
        fun safeDetach() {
            if (!detached) {
                detached = true
                renderer.detach()
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    mapView.onResume()
                    vm.routeMap.setVisible(true)
                }
                Lifecycle.Event.ON_PAUSE -> {
                    vm.routeMap.setVisible(false)
                    mapView.onPause()
                }
                Lifecycle.Event.ON_DESTROY -> {
                    vm.routeMap.setVisible(false)
                    safeDetach()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            mapView.onResume()
            vm.routeMap.setVisible(true)
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            vm.routeMap.setVisible(false)
            mapView.onPause()
            safeDetach()
        }
    }

    LaunchedEffect(mapState) {
        renderer.render(mapState)
    }

    LaunchedEffect(darkMap) {
        renderer.setDarkTiles(darkMap)
    }

    val routeLabel = remember(rule, mapState.routeStat) {
        mapState.routeStat?.routeName?.takeIf { it.isNotBlank() }?.let(::compactRouteName)
            ?: rule?.shortRoute.orEmpty().ifBlank { "实时路线" }
    }
    val routeTitle = remember(routeLabel, rule, mapState.routeStat) {
        val end = mapState.routeStat?.endStation?.takeIf { it.isNotBlank() }
            ?: rule?.endStation.orEmpty()
        if (end.isNotBlank()) "$routeLabel · 往 $end" else routeLabel
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView(
            factory = { mapView },
            modifier = Modifier.fillMaxSize(),
        )

        // Top floating header bar + optional active alighting banner
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth().shadow(6.dp, RoundedCornerShape(18.dp)),
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 4.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = vm::back) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = routeTitle,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = mapState.baseLayer.label + if (mapState.refreshing) " · 更新中…" else " · 点站点可查到站",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (mapState.buses.isNotEmpty()) Emerald.copy(alpha = 0.14f)
                        else MaterialTheme.colorScheme.surfaceVariant,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier
                                    .size(7.dp)
                                    .background(
                                        if (mapState.updateFailed) AlertRed
                                        else if (mapState.buses.isNotEmpty()) Emerald
                                        else Slate,
                                        CircleShape
                                    )
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = if (mapState.loadingInitial) "加载中" else "在线 ${mapState.buses.size} 辆",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (mapState.buses.isNotEmpty()) Color(0xFF047857)
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            followedBusName?.let { busLabel ->
                Surface(
                    onClick = { renderer.stopFollowing() },
                    modifier = Modifier.shadow(4.dp, RoundedCornerShape(14.dp)),
                    shape = RoundedCornerShape(14.dp),
                    color = TransitBlue,
                    contentColor = Color.White,
                ) {
                    Text(
                        text = "视角跟随中 · $busLabel（点此或拖动地图解除）",
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            alighting?.let { active ->
                Surface(
                    modifier = Modifier.fillMaxWidth().shadow(4.dp, RoundedCornerShape(14.dp)),
                    shape = RoundedCornerShape(14.dp),
                    color = if (active.alerted) Color(0xFF065F46) else Panel,
                    contentColor = Color.White,
                ) {
                    Row(
                        Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            val remainText = when {
                                active.arrived -> "已到站，准备下车！"
                                active.remainingStations != null -> "距「${active.targetStationName}」还有 ${active.remainingStations} 站"
                                else -> "正在追踪 ${active.busName} → ${active.targetStationName}"
                            }
                            Text("下车守护 · $remainText", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
                            active.lastStationName?.let {
                                Text("${active.busName} · 最近经过 $it", fontSize = 11.sp, color = Color(0xFFB4C4DC))
                            }
                        }
                        TextButton(onClick = vm::stopAlighting) {
                            Text("结束", color = Color(0xFF62EDBC), fontSize = 13.sp)
                        }
                    }
                }
            }
        }

        // Right-side floating quick action buttons
        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
            horizontalAlignment = Alignment.End,
        ) {
            if (mapState.canReverse) {
                MapControlPill(
                    label = "换向",
                    onClick = {
                        val reversed = vm.routeMap.reverseDirection()
                        if (reversed != null) {
                            Toast.makeText(context, "已换向：往 ${reversed.endStation}", Toast.LENGTH_SHORT).show()
                            renderer.focusFullRoute(animate = true)
                        }
                    },
                )
            }
            MapControlPill(
                label = "聚焦上车站",
                onClick = { renderer.focusBoardingAndNearestBus(animate = true) },
            )
            MapControlPill(
                label = "全线概览",
                onClick = { renderer.focusFullRoute(animate = true) },
            )
            if (mapState.routeStat != null && mapState.routeStat!!.stations.isNotEmpty()) {
                MapControlPill(
                    label = "站点列表",
                    onClick = { showStationList = true },
                )
            }
            MapControlPill(
                label = if (darkMap) "亮色图" else "暗色图",
                onClick = { darkMap = !darkMap },
            )
            MapControlPill(
                label = if (mapState.baseLayer == MapBaseLayer.AMAP) "切OSM" else "切高德",
                onClick = {
                    val next = vm.routeMap.toggleBaseLayer()
                    Toast.makeText(context, "已切换底图：${next.label}", Toast.LENGTH_SHORT).show()
                },
            )
            MapControlPill(
                label = "立即刷新",
                onClick = {
                    vm.routeMap.refreshNow()
                    if (isMonitoringThis) {
                        vm.send(BusMonitorService.REFRESH, rule.id, activeSnapshot.sessionStartEpochMs)
                    }
                },
            )
        }

        // Bottom info card
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp)
                .shadow(10.dp, RoundedCornerShape(22.dp)),
            shape = RoundedCornerShape(22.dp),
            color = Panel,
            contentColor = Color.White,
        ) {
            val faded = Color(0xFFB4C4DC)
            Column(Modifier.padding(horizontal = 16.dp, vertical = 13.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(9.dp).background(if (mapState.previewStation != null) Color(0xFF60A5FA) else Emerald, CircleShape))
                    Spacer(Modifier.width(8.dp))
                    val prefix = if (mapState.previewStation != null) "预览站点 · " else "上车站 · "
                    Text(
                        text = prefix + mapState.activeStationName.ifBlank { "未指定站点" },
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleSmall,
                        color = if (mapState.previewStation != null) Color(0xFF93C5FD) else Color(0xFF62EDBC),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (mapState.previewStation != null) {
                        Text(
                            text = "回原站",
                            modifier = Modifier
                                .clickable { vm.routeMap.resetPreviewStation() }
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF62EDBC),
                            fontWeight = FontWeight.SemiBold,
                        )
                    } else {
                        val statusText = when {
                            mapState.updateFailed -> "位置更新失败 · 重试中"
                            mapState.lastUpdatedMs > 0L -> ageText(mapState.lastUpdatedMs, now)
                            mapState.loadingInitial -> "正在定位车辆…"
                            else -> "等待刷新"
                        }
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (mapState.updateFailed) Color(0xFFFFA7A0) else faded,
                        )
                    }
                }

                Spacer(Modifier.height(7.dp))

                if (effectiveForecast == null) {
                    Text(
                        text = if (mapState.updateFailed) "位置更新失败 · 重试中"
                        else "正在获取该站到站预测…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = faded,
                    )
                } else {
                    val firstColor = if (effectiveForecast.firstMissed) faded else Color.White
                    Text(
                        text = "第1班  ${effectiveForecast.first.full}" +
                            if (effectiveForecast.firstMissed) "（可能赶不上）" else "",
                        color = firstColor,
                        style = Numerals.copy(fontSize = if (effectiveForecast.firstMissed) 15.sp else 19.sp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = "第2班  ${effectiveForecast.secondFull}",
                        color = if (effectiveForecast.focusSecond) Color.White else faded,
                        style = if (effectiveForecast.focusSecond) Numerals.copy(fontSize = 18.sp)
                        else MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                // Same-station backup routes ("who comes first") comparison bar
                if (mapState.backupArrivals.isNotEmpty()) {
                    Spacer(Modifier.height(7.dp))
                    val primaryMin = effectiveForecast?.first?.effectiveMinutes ?: Int.MAX_VALUE
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        mapState.backupArrivals.forEach { backup ->
                            val bMin = backup.forecast.first.effectiveMinutes ?: Int.MAX_VALUE
                            val faster = bMin < primaryMin
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (faster) Emerald.copy(alpha = 0.22f) else Color(0xFF1E293B),
                            ) {
                                Text(
                                    text = "备选 ${compactRouteName(backup.ref.routeName)} ${backup.forecast.first.brief}" +
                                        if (faster) " · 更快" else "",
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                    fontSize = 12.sp,
                                    color = if (faster) Color(0xFF62EDBC) else Color(0xFFCBD5E1),
                                    fontWeight = if (faster) FontWeight.SemiBold else FontWeight.Normal,
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(9.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(Modifier.weight(1f)) {
                        if (effectiveForecast != null && effectiveForecast.advice.isNotEmpty()) {
                            val highlight = if (effectiveForecast.urgent) Color(0xFFFFA3A3) else Color(0xFF94C5FF)
                            Text(
                                text = (if (effectiveForecast.focusSecond) "下一班 · " else "") + effectiveForecast.advice,
                                modifier = Modifier
                                    .background(highlight.copy(alpha = 0.16f), RoundedCornerShape(10.dp))
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                color = highlight,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                        } else {
                            Text(
                                text = if (rule != null && rule.walkMinutes > 0 && mapState.previewStation == null)
                                    "步行约 ${rule.walkMinutes} 分钟"
                                else "每 12 秒自动刷新",
                                style = MaterialTheme.typography.bodySmall,
                                color = faded,
                            )
                        }
                    }

                    if (mapState.routeStat != null && mapState.buses.isNotEmpty()) {
                        OutlinedButton(
                            onClick = { showAlightingDialog = true },
                            shape = RoundedCornerShape(12.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF475569)),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            Text("下车提醒", color = Color(0xFFCBD5E1), fontSize = 13.sp)
                        }
                    }

                    if (rule != null) {
                        Button(
                            onClick = {
                                if (rule.id == 0L) {
                                    val preview = mapState.previewStation?.let { stop ->
                                        rule.copy(
                                            stationId = stop.stationId,
                                            stationName = stop.stationName,
                                            stationRoadHint = stop.roadHint,
                                            stationLat = stop.latitude,
                                            stationLng = stop.longitude,
                                        )
                                    } ?: rule
                                    vm.subscribeFromPreview(preview)
                                } else if (isMonitoringThis) {
                                    vm.stop(activeSnapshot)
                                } else if (!prefs.foregroundEnabled) {
                                    confirmStartPaused = rule
                                } else if (activeSnapshot == null) {
                                    vm.send(BusMonitorService.TEMPORARY, rule.id)
                                } else {
                                    confirmReplace = rule
                                }
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isMonitoringThis) AlertRed else TransitBlue,
                                contentColor = Color.White,
                            ),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 13.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = when {
                                    rule.id == 0L -> "添加订阅"
                                    isMonitoringThis -> "停止盯车"
                                    else -> "开始盯车"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                fontSize = 14.sp,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showStationList && mapState.routeStat != null) {
        StationTimelineDialog(
            routeTitle = routeTitle,
            stations = mapState.routeStat!!.stations.sortedBy { it.stationSort ?: Int.MAX_VALUE },
            buses = mapState.buses,
            targetStationId = mapState.activeStationId,
            onDismiss = { showStationList = false },
            onSelect = { stop ->
                showStationList = false
                vm.routeMap.selectPreviewStation(stop)
                renderer.focusStation(stop, animate = true)
            },
        )
    }

    if (showAlightingDialog && mapState.routeStat != null) {
        AlightingSetupDialog(
            routeName = routeLabel,
            segmentId = mapState.routeStat!!.segmentId,
            buses = mapState.buses,
            stations = mapState.routeStat!!.stations.sortedBy { it.stationSort ?: Int.MAX_VALUE },
            boardingStationSort = mapState.targetStation?.stationSort,
            onDismiss = { showAlightingDialog = false },
            onConfirm = { session ->
                showAlightingDialog = false
                vm.startAlighting(session)
                Toast.makeText(context, "已开启下车守护：距「${session.targetStationName}」${session.leadStations}站提醒", Toast.LENGTH_SHORT).show()
            },
        )
    }

    confirmStartPaused?.let { target ->
        AlertDialog(
            onDismissRequest = { confirmStartPaused = null },
            modifier = Modifier.privateInOverview(),
            title = { Text("开启前台服务并盯车？") },
            text = { Text("将恢复定时盯车计划，并立即盯住「${target.name}」30 分钟。") },
            confirmButton = {
                TextButton({
                    confirmStartPaused = null
                    vm.setForegroundEnabled(true, target.id)
                }) { Text("开启并盯车") }
            },
            dismissButton = {
                TextButton({ confirmStartPaused = null }) { Text("取消") }
            },
        )
    }

    confirmReplace?.let { target ->
        AlertDialog(
            onDismissRequest = { confirmReplace = null },
            modifier = Modifier.privateInOverview(),
            title = { Text("开始新的临时盯车？") },
            text = { Text("将改为盯住「${target.name}」30 分钟。结束后，仍在时段内的计划会继续。") },
            confirmButton = {
                TextButton({
                    confirmReplace = null
                    vm.send(BusMonitorService.TEMPORARY, target.id)
                }) { Text("开始盯车") }
            },
            dismissButton = {
                TextButton({ confirmReplace = null }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun StationTimelineDialog(
    routeTitle: String,
    stations: List<RouteStatStationDto>,
    buses: List<RealtimeBusDto>,
    targetStationId: String,
    onDismiss: () -> Unit,
    onSelect: (RouteStatStationDto) -> Unit,
) {
    val busesBySort = remember(buses) {
        buses.filter { it.arriveStationNo != null }.groupBy { it.arriveStationNo!! }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.privateInOverview(),
        title = {
            Column {
                Text("沿线站点与实时车距", style = MaterialTheme.typography.titleMedium)
                Text(routeTitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        text = {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(stations, key = { "${it.stationId}_${it.stationSort}" }) { stop ->
                    val isTarget = targetStationId.isNotBlank() && stop.stationId.equals(targetStationId, ignoreCase = true)
                    val busesHere = stop.stationSort?.let { busesBySort[it] }.orEmpty()
                    Surface(
                        onClick = { onSelect(stop) },
                        shape = RoundedCornerShape(10.dp),
                        color = if (isTarget) Emerald.copy(alpha = 0.14f) else Color.Transparent,
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.size(22.dp).background(
                                    if (isTarget) Emerald
                                    else if (busesHere.isNotEmpty()) TransitBlue
                                    else MaterialTheme.colorScheme.surfaceVariant,
                                    CircleShape
                                ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = stop.stationSort?.toString() ?: "•",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isTarget || busesHere.isNotEmpty()) Color.White
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = stop.stationName,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (isTarget || busesHere.isNotEmpty()) FontWeight.Bold else FontWeight.Normal,
                                    )
                                    if (isTarget) {
                                        Spacer(Modifier.width(6.dp))
                                        Text("当前站", fontSize = 11.sp, color = Color(0xFF047857), fontWeight = FontWeight.SemiBold)
                                    }
                                    if (stop.tempCancelStop == 1) {
                                        Spacer(Modifier.width(6.dp))
                                        Text("临时停靠取消", fontSize = 11.sp, color = AlertRed)
                                    }
                                }
                                if (busesHere.isNotEmpty()) {
                                    val busLabels = busesHere.joinToString(" · ") { b ->
                                        val act = when (b.inoutType) {
                                            1 -> "进站"
                                            2 -> "离站"
                                            else -> "在线"
                                        }
                                        "${b.displayName}($act)"
                                    }
                                    Text(busLabels, fontSize = 12.sp, color = TransitBlue, fontWeight = FontWeight.Medium)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}

@Composable
private fun AlightingSetupDialog(
    routeName: String,
    segmentId: String,
    buses: List<RealtimeBusDto>,
    stations: List<RouteStatStationDto>,
    boardingStationSort: Int?,
    onDismiss: () -> Unit,
    onConfirm: (AlightingSession) -> Unit,
) {
    val defaultBus = remember(buses, boardingStationSort) {
        if (boardingStationSort != null) {
            buses.minByOrNull { kotlin.math.abs((it.arriveStationNo ?: 0) - boardingStationSort) } ?: buses.firstOrNull()
        } else buses.firstOrNull()
    }
    var selectedBus by remember { mutableStateOf(defaultBus) }
    val destinationCandidates = remember(stations, boardingStationSort) {
        val after = if (boardingStationSort != null) {
            stations.filter { (it.stationSort ?: 0) > boardingStationSort }
        } else emptyList()
        after.ifEmpty { stations }
    }
    var selectedStop by remember { mutableStateOf(destinationCandidates.lastOrNull()) }
    var leadStations by remember { mutableIntStateOf(1) }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.privateInOverview(),
        title = { Text("零定位下车提醒") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("1. 选择你乘坐的车辆（按车牌锁定）", style = MaterialTheme.typography.titleSmall)
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    buses.forEach { bus ->
                        val picked = selectedBus?.stableKey == bus.stableKey
                        FilterChip(
                            selected = picked,
                            onClick = { selectedBus = bus },
                            label = {
                                Text(
                                    "${bus.displayName}" +
                                        (bus.arriveStationName?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                                    fontSize = 12.sp,
                                )
                            },
                        )
                    }
                }
                Text("2. 选择下车站", style = MaterialTheme.typography.titleSmall)
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(destinationCandidates, key = { "${it.stationId}_${it.stationSort}" }) { stop ->
                        val picked = selectedStop?.stationId == stop.stationId && selectedStop?.stationSort == stop.stationSort
                        Surface(
                            onClick = { selectedStop = stop },
                            shape = RoundedCornerShape(10.dp),
                            color = if (picked) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "${stop.stationSort ?: "•"}  ${stop.stationName}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (picked) FontWeight.Bold else FontWeight.Normal,
                                )
                            }
                        }
                    }
                }
                Text("3. 提前提醒站数", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(1, 2).forEach { lead ->
                        FilterChip(
                            selected = leadStations == lead,
                            onClick = { leadStations = lead },
                            label = { Text("提前 $lead 站响铃振动") },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = selectedBus != null && selectedStop != null && selectedStop?.stationSort != null,
                onClick = {
                    val bus = selectedBus ?: return@TextButton
                    val stop = selectedStop ?: return@TextButton
                    onConfirm(
                        AlightingSession(
                            routeName = routeName,
                            segmentId = segmentId,
                            busNo = bus.busNo.ifBlank { bus.stableKey },
                            busName = bus.displayName,
                            targetStationId = stop.stationId,
                            targetStationName = stop.stationName,
                            targetStationSort = stop.stationSort ?: 1,
                            leadStations = leadStations,
                            lastStationName = bus.arriveStationName,
                            lastStationNo = bus.arriveStationNo,
                        )
                    )
                },
            ) { Text("开始守护") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun MapControlPill(
    label: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.shadow(4.dp, RoundedCornerShape(14.dp)),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
