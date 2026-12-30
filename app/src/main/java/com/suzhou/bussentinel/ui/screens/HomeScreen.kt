package com.suzhou.bussentinel.ui.screens

import android.provider.Settings
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.suzhou.bussentinel.R
import com.suzhou.bussentinel.data.local.*
import com.suzhou.bussentinel.domain.logic.BusStateEvaluator
import com.suzhou.bussentinel.domain.model.*
import com.suzhou.bussentinel.rear.*
import com.suzhou.bussentinel.overlay.FloatingPillController
import com.suzhou.bussentinel.overlay.IslandMode
import com.suzhou.bussentinel.service.BusMonitorService
import com.suzhou.bussentinel.ui.*
import com.suzhou.bussentinel.ui.map.BackupRouteArrival
import com.suzhou.bussentinel.ui.theme.*
import kotlinx.coroutines.delay

@Composable
private fun HomeHeader(vm: MainViewModel, hasRear: Boolean) {
    val colors = MaterialTheme.colorScheme
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp)) {
        val extra = if (hasRear) 48.dp else 0.dp
        val required = (93 + 210 * fontScale).dp + extra
        val stacked = maxWidth < required
        val showBook = stacked || maxWidth >= required + 24.dp
        val links: @Composable RowScope.() -> Unit = {
            TextButton({ vm.navigate(Page.GUIDE) }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                if (showBook) {
                    Icon(painterResource(R.drawable.ic_guide), null, Modifier.size(19.dp))
                    Spacer(Modifier.width(4.dp))
                }
                Text("使用教程", fontSize = 14.sp)
            }
            TextButton({ vm.navigate(Page.PERMISSIONS) }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                Icon(Icons.Default.Settings, null, Modifier.size(19.dp))
                Spacer(Modifier.width(4.dp))
                Text("权限", fontSize = 14.sp)
            }
        }
        Column {
            Row(Modifier.fillMaxWidth().heightIn(min = if (stacked) 54.dp else 70.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(36.dp).background(TransitBlue, RoundedCornerShape(11.dp)),
                    contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_bus_status), null, Modifier.size(25.dp), Color.White)
                }
                Spacer(Modifier.width(10.dp))
                Text("苏州盯车哨兵", Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge)
                if (hasRear) {
                    IconButton({ vm.navigate(Page.REAR) }) {
                        Icon(painterResource(R.drawable.ic_rear), "小米背屏设置", tint = colors.onSurfaceVariant)
                    }
                }
                if (!stacked) links()
            }
            if (stacked) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, content = links)
        }
    }
}

@Composable
fun HomeScreen(
    vm: MainViewModel, permissions: Map<PermissionKind, Boolean>,
    panel: RearPanel?, prefs: UserPrefs
) {
    val context = LocalContext.current
    val home = vm.home.collectAsStateWithLifecycle().value
    val alighting by vm.alightingSession.collectAsStateWithLifecycle()
    val backupArrivals by vm.activeBackupArrivals.collectAsStateWithLifecycle()
    val colors = MaterialTheme.colorScheme
    val missed = permissions.values.count { !it }
    val row = home?.snapshot
    val running = home?.rules?.firstOrNull { it.id == row?.subscriptionId }
    val runningBackups = running?.let { prefs.backupRoutes[it.id].orEmpty() }.orEmpty()
    LaunchedEffect(running?.id, runningBackups) {
        if (running == null || runningBackups.isEmpty()) {
            vm.refreshActiveBackupArrivals(SubscriptionEntity(), emptyList())
        } else {
            while (true) {
                vm.refreshActiveBackupArrivals(running, runningBackups)
                delay(15_000L)
            }
        }
    }
    var replace by remember { mutableStateOf<SubscriptionEntity?>(null) }
    var startPaused by remember { mutableStateOf<SubscriptionEntity?>(null) }
    var confirmVacation by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        HomeHeader(vm, panel != null)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item(key = "live") {
                Surface(onClick = { vm.openLive() }, modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp), color = colors.primaryContainer) {
                    Row(Modifier.padding(horizontal = 15.dp, vertical = 15.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Search, null, Modifier.size(23.dp), colors.primary)
                        Spacer(Modifier.width(10.dp))
                        Text("实时查车", style = MaterialTheme.typography.titleMedium, color = colors.onPrimaryContainer)
                        Spacer(Modifier.width(12.dp))
                        Hint("搜站名，无需订阅", Modifier.weight(1f), colors.onPrimaryContainer)
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(20.dp), colors.primary)
                    }
                }
            }
            if (alighting != null) item(key = "alighting") {
                val active = alighting!!
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = if (active.alerted) Color(0xFF065F46) else Panel,
                    contentColor = Color.White,
                ) {
                    Row(
                        Modifier.padding(horizontal = 15.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            val status = when {
                                active.arrived -> "已到站，准备下车！"
                                active.remainingStations != null -> "距「${active.targetStationName}」还有 ${active.remainingStations} 站"
                                else -> "正在追踪 ${active.busName} → ${active.targetStationName}"
                            }
                            Text("下车守护 · ${active.routeName}", style = MaterialTheme.typography.titleSmall, color = Color(0xFF62EDBC))
                            Spacer(Modifier.height(3.dp))
                            Text(status, style = MaterialTheme.typography.bodyMedium)
                            active.lastStationName?.let {
                                Text("${active.busName} · 最近经过 $it", style = MaterialTheme.typography.bodySmall, color = Color(0xFFB4C4DC))
                            }
                        }
                        TextButton(onClick = vm::stopAlighting) {
                            Text("结束", color = Color(0xFF62EDBC))
                        }
                    }
                }
            }
            if (!prefs.foregroundEnabled) item(key = "paused") {
                SurfaceCard {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Heading("自动盯车已暂停（休假暂歇）")
                            Hint("全部自动计划与提醒已暂停，点右侧随时一键恢复。")
                        }
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = { vm.setForegroundEnabled(true) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) { Text("一键恢复") }
                    }
                }
            }
            if (missed > 0) item(key = "permissions") {
                Surface(onClick = { vm.navigate(Page.PERMISSIONS) },
                    modifier = Modifier.fillMaxWidth(), color = colors.tertiaryContainer,
                    shape = RoundedCornerShape(14.dp)) {
                    Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Info, null, Modifier.size(18.dp), tint = colors.onTertiaryContainer)
                        Spacer(Modifier.width(9.dp))
                        Text("还有 $missed 项防杀权限未开启", Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium, color = colors.onTertiaryContainer)
                        Text("去设置", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold,
                            color = colors.onTertiaryContainer)
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(18.dp),
                            colors.onTertiaryContainer)
                    }
                }
            }
            when {
                home == null -> item { Busy("正在读取订阅…") }
                home.rules.isEmpty() -> item {
                    Column(Modifier.fillParentMaxHeight(.72f).heightIn(min = 375.dp)
                        .padding(horizontal = 14.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center) {
                        CommuteArt(Modifier.widthIn(max = 335.dp).fillMaxWidth().aspectRatio(1.7f))
                        Spacer(Modifier.height(18.dp))
                        Text("第一班车，从这里开始", style = MaterialTheme.typography.titleLarge,
                            textAlign = TextAlign.Center)
                        Spacer(Modifier.height(10.dp))
                        Text("选好站点和线路，设定通勤时间。\n车快到站时，提醒你何时出门。",
                            style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                            color = colors.onSurfaceVariant)
                        Spacer(Modifier.height(26.dp))
                        PrimaryButton("添加盯车订阅", vm::create, Modifier.widthIn(max = 252.dp), icon = Icons.Default.Add)
                    }
                }
                else -> {
                    if (row != null && running != null) item(key = "active") {
                        val top by FloatingPillController.occupiedTopPx.collectAsStateWithLifecycle()
                        val visible = top > 0
                        val system = prefs.island.mode == IslandMode.SYSTEM && running.enableFloatingPill && !visible
                        val pillAction = when {
                            !prefs.islandEnabled || system -> "灵动岛设置"
                            visible -> "展开胶囊"
                            else -> "召回胶囊"
                        }
                        val defaultAlighting = prefs.alightingTargets[running.id]
                        CurrentCard(running, row, backupArrivals = backupArrivals,
                            hasDefaultAlighting = defaultAlighting != null,
                            hasRear = panel != null && prefs.rearEnabled, pillAction = pillAction,
                            onRefresh = { vm.send(BusMonitorService.REFRESH, running.id, row.sessionStartEpochMs) },
                            onMap = { vm.openMap(running.id) },
                            onBoardAlight = {
                                if (defaultAlighting != null) vm.boardAndStartDefaultAlighting(running, row, defaultAlighting)
                            },
                            onPill = {
                                when {
                                    !prefs.islandEnabled || system -> vm.navigate(Page.ISLAND)
                                    !Settings.canDrawOverlays(context) -> vm.navigate(Page.PERMISSIONS)
                                    else -> vm.send(if (visible) BusMonitorService.EXPAND else BusMonitorService.RECALL,
                                        running.id, row.sessionStartEpochMs)
                                }
                            },
                            onRear = {
                                val target = RearDisplays.find(context)
                                if (target == null || !RearDisplays.launch(context, target, false)) vm.navigate(Page.REAR)
                            },
                            onStop = { vm.stop(row) })
                    }
                    item(key = "heading") {
                        Row(Modifier.fillMaxWidth().padding(start = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("我的盯车订阅", Modifier.weight(1f).semantics { heading() },
                                style = MaterialTheme.typography.titleMedium)
                            if (prefs.foregroundEnabled) {
                                TextButton({ confirmVacation = true }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                                    Text("休假暂歇", color = colors.onSurfaceVariant)
                                }
                            }
                            TextButton(vm::create) {
                                Icon(Icons.Default.Add, null, Modifier.size(19.dp))
                                Text("新建")
                            }
                        }
                    }
                    items(home.rules, key = { it.id }) { rule ->
                        val current = row?.takeIf { it.subscriptionId == rule.id }
                        SubscriptionCard(rule, current, prefs.islandEnabled, rule.id in home.snoozed,
                            home.next[rule.id]?.takeIf { prefs.foregroundEnabled }?.let { nextText(it) },
                            toggle = { vm.setEnabled(rule, it) }, edit = { vm.edit(rule) },
                            lookup = { vm.openLive(rule) }, openMap = { vm.openMap(rule.id) },
                            restore = { vm.restoreToday(rule.id) },
                            start = {
                                if (!prefs.foregroundEnabled) startPaused = rule
                                else if (row == null) vm.send(BusMonitorService.TEMPORARY, rule.id)
                                else replace = rule
                            })
                    }
                    item(key = "add") {
                        OutlinedButton(vm::create, Modifier.fillMaxWidth().heightIn(min = 52.dp),
                            border = BorderStroke(1.dp, colors.outlineVariant), shape = MaterialTheme.shapes.medium) {
                            Icon(Icons.Default.Add, null, Modifier.size(20.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("添加新的盯车订阅")
                        }
                    }
                }
            }
        }
    }
    if (confirmVacation) {
        AlertDialog(
            onDismissRequest = { confirmVacation = false },
            modifier = Modifier.privateInOverview(),
            title = { Text("开启休假暂歇模式？") },
            text = { Text("将暂停所有自动盯车计划与提醒（保留全部订阅规则），适合请假、出差或居家办公期间。回来后在首页点「一键恢复」即可。") },
            confirmButton = {
                TextButton({
                    confirmVacation = false
                    vm.setForegroundEnabled(false)
                }) { Text("暂停全部计划") }
            },
            dismissButton = {
                TextButton({ confirmVacation = false }) { Text("取消") }
            },
        )
    }
    startPaused?.let { target ->
        AlertDialog(onDismissRequest = { startPaused = null }, modifier = Modifier.privateInOverview(),
            title = { Text("开启前台服务并盯车？") },
            text = { Text("将恢复定时盯车计划，并立即盯住「${target.name}」30 分钟。") },
            confirmButton = {
                TextButton({
                    startPaused = null
                    vm.setForegroundEnabled(true, target.id)
                }) { Text("开启并盯车") }
            },
            dismissButton = { TextButton({ startPaused = null }) { Text("取消") } })
    }
    replace?.let { target ->
        AlertDialog(onDismissRequest = { replace = null }, modifier = Modifier.privateInOverview(),
            title = { Text("开始新的临时盯车？") },
            text = { Text("将改为盯住「${target.name}」30 分钟。结束后，仍在时段内的计划会继续。只想看一下车况，可以点「查车」。") },
            confirmButton = { TextButton({
                replace = null
                vm.send(BusMonitorService.TEMPORARY, target.id)
            }) { Text("开始盯车") } },
            dismissButton = { TextButton({ replace = null }) { Text("取消") } })
    }
}

@Composable
private fun InfoLine(icon: ImageVector, text: String) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(17.dp), color)
        Spacer(Modifier.width(9.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = color)
    }
}

@Composable
private fun SubscriptionCard(
    rule: SubscriptionEntity, active: RuntimeSnapshotEntity?, islandEnabled: Boolean, snoozed: Boolean, next: String?,
    toggle: (Boolean) -> Unit, edit: () -> Unit, lookup: () -> Unit, openMap: () -> Unit,
    restore: () -> Unit, start: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    SurfaceCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(rule.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Switch(rule.isEnabled, toggle, Modifier.semantics { contentDescription = "${rule.name}自动盯车" })
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
            BusBadge(rule.shortRoute, Modifier.widthIn(max = 140.dp))
            Spacer(Modifier.width(10.dp))
            Text(rule.direction, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        }
        val compact = LocalConfiguration.current.screenWidthDp / LocalDensity.current.fontScale < 335
        val separator = if (compact) "\n" else " · "
        val cycle = rule.dayLabel + if (rule.skipCnHolidays) "（跳节假日）" else ""
        InfoLine(Icons.Default.DateRange, "${rule.timeWindow}$separator$cycle")
        val walk = if (rule.walkMinutes > 0) "步行${rule.walkMinutes}分" else "步行关闭"
        val pill = if (islandEnabled && rule.enableFloatingPill) "胶囊开" else "胶囊关"
        InfoLine(Icons.Default.Notifications, "${rule.alertLabel}$separator$walk · $pill")
        if (rule.departureEnabled || rule.alertType != "OFF") {
            val whenToAlert = when {
                !rule.departureEnabled -> "到站"
                rule.alertType == "OFF" -> "出门"
                else -> "出门和到站"
            }
            Hint("$whenToAlert · ${rule.reminderMode.label}", Modifier.padding(start = 26.dp, top = 4.dp))
        }
        if (snoozed) {
            Surface(Modifier.fillMaxWidth().padding(top = 10.dp), shape = MaterialTheme.shapes.small,
                color = colors.tertiaryContainer) {
                Row(Modifier.padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Hint("今日已暂停", Modifier.weight(1f), colors.onTertiaryContainer)
                    TextButton(restore) { Text("恢复今日计划", color = colors.onTertiaryContainer) }
                }
            }
        }
        if (active?.isTemporaryMode != false && rule.isEnabled && next != null) {
            Hint("下次定时盯车 $next", Modifier.padding(top = 10.dp),
                if (active != null && !snoozed) colors.secondary else colors.onSurfaceVariant)
        }
        HorizontalDivider(Modifier.padding(top = 14.dp, bottom = 6.dp), color = colors.outlineVariant)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(lookup, contentPadding = PaddingValues(horizontal = 4.dp)) {
                if (!compact) Icon(Icons.Default.Search, null, Modifier.size(18.dp))
                Text("查车")
            }
            TextButton(openMap, contentPadding = PaddingValues(horizontal = 4.dp)) {
                if (!compact) Icon(Icons.Default.Place, null, Modifier.size(18.dp))
                Text("地图")
            }
            if (active == null) {
                TextButton(start, contentPadding = PaddingValues(horizontal = 4.dp)) {
                    if (!compact) Icon(Icons.Default.PlayArrow, null, Modifier.size(20.dp))
                    Text("立即临时盯车", style = MaterialTheme.typography.labelLarge)
                }
            } else Hint(if (active.isTemporaryMode) "临时盯车中" else "定时盯车中", color = colors.secondary)
            TextButton(edit, Modifier.semantics { contentDescription = "编辑${rule.name}" },
                contentPadding = PaddingValues(horizontal = 4.dp)) {
                if (!compact) {
                    Icon(Icons.Default.Edit, null, Modifier.size(17.dp), tint = colors.onSurfaceVariant)
                    Spacer(Modifier.width(3.dp))
                }
                Text("编辑", color = colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun CurrentCard(
    rule: SubscriptionEntity, row: RuntimeSnapshotEntity, backupArrivals: List<BackupRouteArrival>,
    hasDefaultAlighting: Boolean, hasRear: Boolean, pillAction: String,
    onRefresh: () -> Unit, onMap: () -> Unit, onBoardAlight: () -> Unit,
    onPill: () -> Unit, onRear: () -> Unit, onStop: () -> Unit
) {
    val model = BusStateEvaluator.restore(row, rule.walkMinutes)
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(row.sessionStartEpochMs) {
        while (true) { now = System.currentTimeMillis(); delay(1_000) }
    }
    val left = ((row.monitorEndEpochMs - now + 59999L) / 60000).coerceAtLeast(0)
    val faded = Color(0xFFB4C4DC)
    val failed = row.consecutiveFailures > 0
    val highlight = if (model.urgent) Color(0xFFFFA3A3) else Color(0xFF94C5FF)
    Surface(Modifier.fillMaxWidth(), color = Panel, contentColor = Color.White,
        shape = RoundedCornerShape(22.dp)) {
        Column(Modifier.padding(horizontal = 17.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(9.dp).background(if (failed) AlertRed else Emerald, CircleShape))
                Spacer(Modifier.width(8.dp))
                Text((if (row.isTemporaryMode) "临时盯车中" else "定时盯车中") + " · 剩余 $left 分钟",
                    Modifier.weight(1f), color = if (failed) Color(0xFFFFA7A0) else Color(0xFF62EDBC),
                    style = MaterialTheme.typography.titleSmall)
                IconButton(onRefresh) { Icon(Icons.Default.Refresh, "立即刷新", tint = faded) }
            }
            Text(rule.routeTitle, style = MaterialTheme.typography.titleMedium, maxLines = 2,
                overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(10.dp))
            if (row.lastSuccessEpochMs == 0L) {
                Text(if (failed) "车况暂不可用，正在重试" else "正在获取实时车况…",
                    color = faded, modifier = Modifier.padding(vertical = 10.dp))
            } else {
                val firstColor = if (model.firstMissed || failed) faded else Color.White
                Text("第1班  ${model.first.full}" + if (model.firstMissed) "（可能赶不上）" else "",
                    color = firstColor, style = Numerals.copy(fontSize = if (model.firstMissed) 15.sp else 21.sp))
                Spacer(Modifier.height(7.dp))
                Text("第2班  " + model.secondFull,
                    color = if (model.focusSecond) Color.White else faded,
                    style = if (model.focusSecond) Numerals.copy(fontSize = 21.sp) else MaterialTheme.typography.bodyMedium)
                if (backupArrivals.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    val primaryMin = model.first.effectiveMinutes ?: Int.MAX_VALUE
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        backupArrivals.forEach { backup ->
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
                if (model.advice.isNotEmpty() && !failed) {
                    Spacer(Modifier.height(10.dp))
                    Text((if (model.focusSecond) "下一班 · " else "") + model.advice,
                        Modifier.background(highlight.copy(alpha = .14f), RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 6.dp), color = highlight,
                        style = MaterialTheme.typography.titleSmall)
                }
                Hint((if (failed) "车况重试中 · " else "") + ageText(row.lastSuccessEpochMs, now),
                    Modifier.padding(top = 8.dp), if (failed) Color(0xFFFFB1A9) else faded)
            }
            Hint(if (row.isTemporaryMode) "仅本次盯车，结束后保留定时计划" else "点已上车可暂停今天的计划，之后可恢复",
                Modifier.padding(top = 8.dp), faded)
            HorizontalDivider(Modifier.padding(top = 12.dp, bottom = 4.dp), color = Color(0xFF354361))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onMap, contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Text("看地图", color = Color(0xFFB2D1FF), fontSize = 14.sp)
                }
                TextButton(onPill, contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Text(pillAction, color = Color(0xFFB2D1FF), fontSize = 14.sp)
                }
                if (hasRear) TextButton(onRear, contentPadding = PaddingValues(horizontal = 2.dp)) {
                    Text("背屏", color = Color(0xFFB2D1FF), fontSize = 14.sp)
                }
                if (hasDefaultAlighting) {
                    TextButton(onBoardAlight, contentPadding = PaddingValues(horizontal = 2.dp)) {
                        Text("守下车", color = Color(0xFF62EDBC), fontSize = 14.sp)
                    }
                }
                TextButton(onStop, contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Icon(Icons.Default.Check, null, Modifier.size(19.dp), Color(0xFF64EDBD))
                    Spacer(Modifier.width(4.dp))
                    Text(if (row.isTemporaryMode) "结束临时盯车" else "已上车 · 停止", color = Color(0xFF64EDBD), fontSize = 14.sp)
                }
            }
        }
    }
}
