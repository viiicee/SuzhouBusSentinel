package com.suzhou.bussentinel.ui.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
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
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.data.local.UserPrefs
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

    val rule = home?.rules?.firstOrNull { it.id != 0L && it.id == mapState.subscriptionId } ?: mapState.rule
    LaunchedEffect(rule) {
        if (rule != null && rule.id > 0L) vm.routeMap.syncRule(rule)
    }

    val activeSnapshot = home?.snapshot
    val isMonitoringThis = activeSnapshot != null && rule != null && rule.id > 0L && activeSnapshot.subscriptionId == rule.id
    val effectiveForecast = mapState.forecast
        ?: activeSnapshot?.takeIf { isMonitoringThis && it.lastSuccessEpochMs > 0L }
            ?.let { BusStateEvaluator.restore(it, rule?.walkMinutes ?: 0) }

    var confirmStartPaused by remember { mutableStateOf<SubscriptionEntity?>(null) }
    var confirmReplace by remember { mutableStateOf<SubscriptionEntity?>(null) }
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
        view to RouteMapRenderer(context, view)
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

    val routeTitle = remember(rule, mapState.routeStat) {
        val rName = mapState.routeStat?.routeName?.takeIf { it.isNotBlank() }?.let(::compactRouteName)
            ?: rule?.shortRoute.orEmpty().ifBlank { "实时路线" }
        val end = mapState.routeStat?.endStation?.takeIf { it.isNotBlank() }
            ?: rule?.endStation.orEmpty()
        if (end.isNotBlank()) "$rName · 往 $end" else rName
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView(
            factory = { mapView },
            modifier = Modifier.fillMaxSize(),
        )

        // Top floating header bar
        Surface(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .shadow(6.dp, RoundedCornerShape(18.dp)),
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
                        text = mapState.baseLayer.label + if (mapState.refreshing) " · 更新中…" else "",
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

        // Right-side floating quick action buttons
        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.End,
        ) {
            MapControlPill(
                label = "聚焦上车站",
                onClick = { renderer.focusBoardingAndNearestBus(animate = true) },
            )
            MapControlPill(
                label = "全线概览",
                onClick = { renderer.focusFullRoute(animate = true) },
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
            Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(9.dp).background(Emerald, CircleShape))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "上车站 · ${rule?.stationName.orEmpty().ifBlank { "未指定站点" }}",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleSmall,
                        color = Color(0xFF62EDBC),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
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

                Spacer(Modifier.height(8.dp))

                if (effectiveForecast == null) {
                    Text(
                        text = if (mapState.updateFailed) "位置更新失败 · 重试中"
                        else "正在获取上车站到站预测…",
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
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "第2班  ${effectiveForecast.secondFull}",
                        color = if (effectiveForecast.focusSecond) Color.White else faded,
                        style = if (effectiveForecast.focusSecond) Numerals.copy(fontSize = 18.sp)
                        else MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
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
                            text = if (rule != null && rule.walkMinutes > 0) "步行至站约 ${rule.walkMinutes} 分钟"
                            else "每 12 秒自动刷新车辆位置",
                            style = MaterialTheme.typography.bodySmall,
                            color = faded,
                        )
                    }

                    if (rule != null) {
                        Button(
                            onClick = {
                                if (rule.id == 0L) {
                                    vm.subscribeFromPreview(rule)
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
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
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
