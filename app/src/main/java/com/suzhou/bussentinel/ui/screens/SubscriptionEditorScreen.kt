package com.suzhou.bussentinel.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.suzhou.bussentinel.domain.logic.quickNameCandidates
import com.suzhou.bussentinel.domain.logic.suggestedName
import com.suzhou.bussentinel.domain.logic.withAutomaticName
import com.suzhou.bussentinel.domain.logic.withMonitoringWindow
import com.suzhou.bussentinel.domain.logic.withRepeatDays
import com.suzhou.bussentinel.domain.logic.withTypedName
import com.suzhou.bussentinel.domain.model.*
import com.suzhou.bussentinel.ui.MainViewModel
import com.suzhou.bussentinel.ui.theme.Numerals

@Composable
private fun TimeCell(text: String, value: Int, modifier: Modifier, select: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    Surface(modifier = modifier, shape = MaterialTheme.shapes.medium, color = colors.surfaceVariant,
        onClick = { focus.clearFocus(); select() }) {
        Column(Modifier.padding(horizontal = 13.dp, vertical = 10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Hint(text, Modifier.weight(1f))
                Icon(Icons.Default.KeyboardArrowDown, null, tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(17.dp))
            }
            Text(hhmm(value), style = Numerals, color = colors.primary, fontSize = 25.sp, maxLines = 1)
        }
    }
}

@Composable
private fun Stepper(label: String, value: Int, range: IntRange, unit: String, action: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val split = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp / LocalDensity.current.fontScale < 300
    if (split) Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (split) Arrangement.SpaceBetween else Arrangement.Start) {
        if (!split) Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        FilledTonalIconButton({ action(value - 1) }, enabled = value > range.first,
            modifier = Modifier.semantics { contentDescription = "减少$label" }) {
            Text("−", style = MaterialTheme.typography.titleLarge)
        }
        Text("$value$unit", Modifier.widthIn(min = 56.dp), textAlign = TextAlign.Center, color = colors.onSurface,
            style = Numerals.copy(fontSize = 17.sp))
        FilledTonalIconButton({ action(value + 1) }, enabled = value < range.last) {
            Icon(Icons.Default.Add, "增加$label")
        }
    }
}

@Composable
internal fun Choices(values: List<String>, index: Int, choose: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        values.forEachIndexed { i, name ->
            val colors = MaterialTheme.colorScheme
            val selected = i == index
            Surface(selected = selected, onClick = { choose(i) },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                shape = MaterialTheme.shapes.small,
                color = if (selected) colors.primaryContainer else colors.surface,
                border = if (selected) null else BorderStroke(1.dp, colors.outlineVariant)
            ) {
                Box(Modifier.padding(horizontal = 2.dp, vertical = 6.dp), Alignment.Center) {
                    Text(name, textAlign = TextAlign.Center, fontSize = 14.sp,
                        color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
fun SubscriptionEditorScreen(vm: MainViewModel, islandEnabled: Boolean) {
    val draft = vm.draft
    val colors = MaterialTheme.colorScheme
    var clockEnd by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var custom by rememberSaveable { mutableStateOf(draft.repeatDaysBitmask !in listOf(31, 127)) }
    var minuteLimit by rememberSaveable { mutableIntStateOf(if (draft.alertType == "BY_MINUTES") draft.alertThreshold else 8) }
    var stopLimit by rememberSaveable { mutableIntStateOf(if (draft.alertType == "BY_STATIONS") draft.alertThreshold else 3) }
    val focus = LocalFocusManager.current
    Column(Modifier.fillMaxSize()) {
        Header(if (draft.id == 0L) "配置盯车规则" else "编辑盯车规则", vm::back) {
            TextButton({ focus.clearFocus(); vm.save() }, enabled = !vm.saving) {
                Text(if (vm.saving) "保存中" else "保存", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            }
        }
        vm.formError?.let {
            Surface(color = colors.errorContainer, shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp)) {
                Text(it, Modifier.padding(12.dp).semantics { error(it); liveRegion = LiveRegionMode.Assertive },
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SurfaceCard {
                OutlinedTextField(value = draft.name,
                    onValueChange = { vm.updateDraft(vm.draft.withTypedName(it)) },
                    label = { Text("订阅名称") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.medium, isError = draft.name.isBlank(),
                    suffix = { Hint("${draft.name.codePointCount(0, draft.name.length)}/16") })
                val smartName = suggestedName(draft)
                val quickChips = remember(draft.routeName, draft.stationName, draft.endStation,
                    draft.startTimeMinute, draft.repeatDaysBitmask) { quickNameCandidates(draft) }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    quickChips.forEach { candidate ->
                        val selected = draft.name == candidate
                        FilterChip(
                            selected = selected,
                            onClick = {
                                focus.clearFocus()
                                vm.updateDraft(
                                    if (candidate == smartName) vm.draft.withAutomaticName(true)
                                    else vm.draft.withTypedName(candidate)
                                )
                            },
                            label = { Text(candidate, fontSize = 13.sp) }
                        )
                    }
                }
                SwitchLine("自动命名", draft.nameFollowsTime, { enabled ->
                    focus.clearFocus()
                    vm.updateDraft(vm.draft.withAutomaticName(enabled))
                }, if (draft.nameFollowsTime) "随线路与时段自动更新，手动修改后将保留"
                   else "开启后将填入「$smartName」")
                HorizontalDivider(Modifier.padding(bottom = 12.dp, top = 6.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${draft.shortRoute} · ${draft.stationName}", style = MaterialTheme.typography.titleMedium)
                        val target = listOf(draft.stationRoadHint,
                            if (draft.endStation.isBlank()) "" else "往 ${draft.endStation}")
                            .filter(String::isNotBlank).joinToString(" / ")
                        if (target.isNotBlank()) Hint(target, Modifier.padding(top = 4.dp))
                    }
                    Row {
                        if (draft.id > 0L) {
                            TextButton({ focus.clearFocus(); vm.duplicateSubscription(draft) },
                                contentPadding = PaddingValues(horizontal = 4.dp)) { Text("复制") }
                            TextButton({ focus.clearFocus(); vm.createReturnSubscription(draft) },
                                contentPadding = PaddingValues(horizontal = 4.dp)) { Text("返程") }
                        }
                        TextButton(vm::changeTarget, contentPadding = PaddingValues(horizontal = 4.dp)) { Text("更换") }
                    }
                }
                SwitchLine("启用自动盯车", draft.isEnabled, { vm.updateDraft(vm.draft.copy(isEnabled = it)) })
            }
            if (draft.stationId.isNotBlank()) {
                SurfaceCard {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("同站备选线路（谁先来坐谁）", style = MaterialTheme.typography.titleSmall)
                            Hint("最多选 2 条同站其他线路，在地图页对比最快到站。", Modifier.padding(top = 2.dp))
                        }
                        TextButton(
                            onClick = { focus.clearFocus(); vm.loadBackupCandidates() },
                            enabled = !vm.loadingBackupCandidates,
                        ) {
                            Text(if (vm.loadingBackupCandidates) "加载中…" else if (vm.backupCandidates.isEmpty()) "选择线路" else "刷新")
                        }
                    }
                    if (vm.draftBackupRoutes.isNotEmpty()) {
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            vm.draftBackupRoutes.forEach { ref ->
                                InputChip(
                                    selected = true,
                                    onClick = { vm.removeDraftBackupRoute(ref.segmentId) },
                                    label = { Text("${compactRouteName(ref.routeName)} · 往${ref.endStation}", fontSize = 13.sp) },
                                    trailingIcon = { Icon(Icons.Default.Close, "移除", Modifier.size(16.dp)) },
                                )
                            }
                        }
                    }
                    if (vm.backupCandidates.isNotEmpty()) {
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            vm.backupCandidates.forEach { candidate ->
                                val picked = vm.draftBackupRoutes.any { it.segmentId.equals(candidate.segmentId, ignoreCase = true) }
                                FilterChip(
                                    selected = picked,
                                    onClick = { vm.toggleDraftBackupRoute(candidate) },
                                    label = { Text("${compactRouteName(candidate.label)} 往${candidate.endStation}", fontSize = 13.sp) },
                                )
                            }
                        }
                    }
                }
                SurfaceCard {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("默认下车站（上车一键守下车）", style = MaterialTheme.typography.titleSmall)
                            val target = vm.draftAlightingTarget
                            Hint(
                                if (target != null) "已设：${target.stationName}（提前 ${target.leadStations} 站提醒）"
                                else "可选设置常用下车站，上车后 1 秒切换下车守护。",
                                Modifier.padding(top = 2.dp),
                            )
                        }
                        TextButton(
                            onClick = { focus.clearFocus(); vm.loadAlightingStops() },
                            enabled = !vm.loadingAlightingStops,
                        ) {
                            Text(if (vm.loadingAlightingStops) "加载中…" else "选下车站")
                        }
                    }
                    vm.draftAlightingTarget?.let { target ->
                        Row(
                            Modifier.fillMaxWidth().padding(top = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(1, 2).forEach { lead ->
                                FilterChip(
                                    selected = target.leadStations == lead,
                                    onClick = { vm.setDraftAlightingLead(lead) },
                                    label = { Text("提前 $lead 站", fontSize = 13.sp) },
                                )
                            }
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = vm::clearDraftAlighting) { Text("清除") }
                        }
                    }
                    if (vm.alightingStopCandidates.isNotEmpty()) {
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            vm.alightingStopCandidates.forEach { stop ->
                                val picked = vm.draftAlightingTarget?.stationId?.equals(stop.stationId, ignoreCase = true) == true
                                FilterChip(
                                    selected = picked,
                                    onClick = { vm.selectDraftAlightingStop(stop) },
                                    label = { Text("${stop.stationSort}.${stop.stationName}", fontSize = 13.sp) },
                                )
                            }
                        }
                    }
                }
            }
            SurfaceCard {
                Heading("自动监控时间窗", Icons.Default.DateRange)
                Hint("系统可能推迟后台任务。错过整个时段后，这次不再启动。")
                if (LocalConfiguration.current.screenWidthDp / LocalDensity.current.fontScale < 330) {
                    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        TimeCell("开始时间", draft.startTimeMinute, Modifier.fillMaxWidth()) { clockEnd = false }
                        TimeCell("结束时间", draft.endTimeMinute, Modifier.fillMaxWidth()) { clockEnd = true }
                    }
                } else {
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        TimeCell("开始时间", draft.startTimeMinute, Modifier.weight(1f)) { clockEnd = false }
                        Hint("至")
                        TimeCell("结束时间", draft.endTimeMinute, Modifier.weight(1f)) { clockEnd = true }
                    }
                }
                val duration = draft.endTimeMinute - draft.startTimeMinute
                Hint(if (duration in 1..180) "共 $duration 分钟 · 最长 3 小时" else
                    "请选择当天起止时间，时长需在 1 至 180 分钟之间",
                    Modifier.padding(vertical = 4.dp), if (duration in 1..180) colors.onSurfaceVariant else colors.error)
                Spacer(Modifier.height(8.dp))
                Choices(listOf("工作日", "每天", "自定义"),
                    if (custom) 2 else if (draft.repeatDaysBitmask == 31) 0 else 1) {
                    custom = it == 2
                    if (it != 2) vm.updateDraft(vm.draft.withRepeatDays(if (it == 0) 31 else 127))
                }
                Row(Modifier.fillMaxWidth()) {
                    "一二三四五六日".forEachIndexed { i, label ->
                        val bit = 1 shl i
                        val selected = draft.repeatDaysBitmask and bit != 0
                        Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(CircleShape)
                            .selectable(selected = selected, role = Role.Checkbox) {
                                custom = true
                                vm.updateDraft(vm.draft.withRepeatDays(vm.draft.repeatDaysBitmask xor bit))
                            }.semantics { contentDescription = "星期$label" }, Alignment.Center) {
                            Box(Modifier.size(34.dp).background(if (selected) colors.primary else colors.surfaceVariant,
                                CircleShape), Alignment.Center) {
                                Text(label.toString(), color = if (selected) colors.onPrimary else colors.onSurfaceVariant,
                                    fontWeight = FontWeight.Medium, fontSize = 14.sp)
                            }
                        }
                    }
                }
                SwitchLine("跳过中国法定节假日", draft.skipCnHolidays,
                    { vm.updateDraft(vm.draft.copy(skipCnHolidays = it)) }, "选满周一至周五时，调休补班也会提醒")
            }
            SurfaceCard {
                Heading("出门倒计时与强提醒", Icons.Default.Notifications)
                Stepper("步行到站耗时", draft.walkMinutes, 0..30, "分") {
                    vm.updateDraft(vm.draft.copy(walkMinutes = it))
                }
                if (draft.walkMinutes == 0) {
                    Hint("步行时间为 0，出门倒计时和出门提醒已暂停。")
                } else {
                    SwitchLine("出门提醒", draft.departureReminder,
                        { vm.updateDraft(vm.draft.copy(departureReminder = it)) },
                        "预计还有 ${draft.walkMinutes} 分钟到站时提醒。若在始发站上车，按已公布的发车时间提前提醒。")
                }
                HorizontalDivider(Modifier.padding(vertical = 10.dp))
                Text("到站提醒条件", style = MaterialTheme.typography.bodyMedium)
                val values = listOf("BY_MINUTES", "BY_STATIONS", "OFF")
                Spacer(Modifier.height(8.dp))
                Choices(listOf("按分钟", "按站数", "关闭"), values.indexOf(draft.alertType)) {
                    vm.updateDraft(vm.draft.copy(alertType = values[it],
                        alertThreshold = if (it == 1) stopLimit else minuteLimit))
                }
                if (draft.alertType != "OFF") {
                    val minute = draft.alertType == "BY_MINUTES"
                    val unit = if (minute) "分" else "站"
                    Stepper("提醒阈值", draft.alertThreshold, if (minute) 1..30 else 1..10, unit) {
                        if (minute) minuteLimit = it else stopLimit = it
                        vm.updateDraft(vm.draft.copy(alertThreshold = it))
                    }
                    val left = draft.alertThreshold - draft.walkMinutes
                    val effect = when {
                        !minute || draft.walkMinutes == 0 -> "同一班车只提醒一次"
                        left > 0 -> "届时还有 $left 分钟出门"
                        left == 0 -> if (draft.departureEnabled) "与出门提醒同时触发时只提醒一次" else "届时需要立即出门"
                        else -> "阈值短于步行时间，可能赶不上"
                    }
                    Hint("距站 ≤ ${draft.alertThreshold}$unit 时提醒，$effect。", color =
                        if (minute && left < 0) colors.error else colors.onSurfaceVariant)
                } else Hint(if (draft.departureEnabled) "仅在该出门时提醒。" else "只看实时车况，不响铃或振动。",
                    Modifier.padding(top = 8.dp))
                if (draft.departureEnabled || draft.alertType != "OFF") {
                    HorizontalDivider(Modifier.padding(vertical = 14.dp))
                    ReminderControls(draft) { vm.updateDraft(vm.draft.copy(reminderMode = it)) }
                }
            }
            SurfaceCard {
                Heading("触达方式")
                SwitchLine("此订阅自动显示灵动岛", draft.enableFloatingPill,
                    { vm.updateDraft(vm.draft.copy(enableFloatingPill = it)) },
                    if (islandEnabled) null else "灵动岛总开关已关闭。重新开启后，此设置才会生效。")
                HorizontalDivider(color = colors.outlineVariant)
                Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 6.dp)) {
                    Text("锁屏与通知栏常驻卡片", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Hint("常开", color = colors.secondary)
                }
            }
            if (draft.id != 0L) TextButton({ confirmDelete = true },
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = colors.error)) {
                Icon(Icons.Default.Delete, null, Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text("删除此订阅")
            }
            Spacer(Modifier.height(12.dp))
        }
    }
    clockEnd?.let { end ->
        MonitorTimeSheet(draft.startTimeMinute, draft.endTimeMinute, end,
            dismiss = { clockEnd = null }) { startMinute, endMinute ->
            vm.updateDraft(vm.draft.withMonitoringWindow(startMinute, endMinute))
            clockEnd = null
        }
    }
    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false }, modifier = Modifier.privateInOverview(),
        title = { Text("删除「${draft.name}」？") },
        text = { Text("将停止这条订阅的盯车，并取消后续计划。") },
        confirmButton = { TextButton({ confirmDelete = false; vm.delete() }) { Text("确认删除", color = colors.error) } },
        dismissButton = { TextButton({ confirmDelete = false }) { Text("取消") } })
}
