package com.suzhou.bussentinel.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.suzhou.bussentinel.data.local.UserPrefs
import com.suzhou.bussentinel.domain.logic.BusStateEvaluator
import com.suzhou.bussentinel.rear.RearCard
import com.suzhou.bussentinel.rear.RearContents
import com.suzhou.bussentinel.ui.MainViewModel
import com.suzhou.bussentinel.ui.Page
import com.suzhou.bussentinel.ui.theme.Panel

/** A local guide. Examples never start a session, persist a subscription or request permissions. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsageGuideScreen(vm: MainViewModel, permissions: Map<PermissionKind, Boolean>, prefs: UserPrefs) {
    val pages = listOf("快速上手", "看懂提醒", "背屏与胶囊")
    val width = LocalConfiguration.current.screenWidthDp.coerceIn(240, 648)
    val tabSize = with(LocalDensity.current) { (width.dp / 17f).toSp().value.coerceAtMost(15f).sp }
    val colors = MaterialTheme.colorScheme
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val scrolls = listOf(rememberScrollState(), rememberScrollState(), rememberScrollState())
    var missed by rememberSaveable { mutableStateOf(false) }
    val sections = rememberSaveableStateHolder()
    Column(Modifier.fillMaxSize()) {
        Header("使用教程", vm::back)
        PrimaryTabRow(selectedTabIndex = tab, containerColor = colors.background,
            contentColor = colors.primary, divider = { HorizontalDivider(color = colors.outlineVariant) }) {
            pages.forEachIndexed { index, label ->
                Tab(selected = tab == index, onClick = { tab = index },
                    selectedContentColor = colors.primary, unselectedContentColor = colors.onSurfaceVariant) {
                    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 3.dp, vertical = 8.dp),
                        Alignment.Center) {
                        Text(label, fontSize = tabSize, letterSpacing = 0.sp, textAlign = TextAlign.Center,
                            fontWeight = if (tab == index) FontWeight.Bold else FontWeight.Medium)
                    }
                }
            }
        }
        sections.SaveableStateProvider(tab) {
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scrolls[tab])
                .padding(horizontal = 16.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                when (tab) {
                    0 -> GettingStarted(vm, permissions)
                    1 -> ReminderGuide(missed, choose = { missed = it }, permissions = { vm.navigate(Page.PERMISSIONS) })
                    2 -> DisplayGuide(vm, prefs)
                }
                Spacer(Modifier.height(4.dp))
            }
        }
    }
}

@Composable
private fun GettingStarted(vm: MainViewModel, permissions: Map<PermissionKind, Boolean>) {
    val colors = MaterialTheme.colorScheme
    val count = permissions.values.count { it }
    val ready = count == permissions.size
    Surface({ vm.navigate(Page.PERMISSIONS) }, Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
        color = if (ready) colors.secondaryContainer else colors.primaryContainer) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 15.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(if (ready) Icons.Default.CheckCircle else Icons.Default.Notifications, null, Modifier.size(23.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(if (ready) "提醒权限已就绪" else "先检查提醒权限", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(3.dp))
                Hint(if (ready) "$count 项权限已开启，点此可查看设置。"
                    else "已开启 $count / ${permissions.size} 项。点此检查所需权限。", color = LocalContentColor.current)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
        }
    }
    SurfaceCard {
        GuideStep(1, "选对站台和方向",
            "点下方「新建盯车订阅」，输入上车站名。核对站台所在道路和方位，再按终点站选择线路，点「下一步」。")
        GuideStep(2, "设好盯车时段",
            "滚动选择起止时间，点「确定」。新订阅会自动结合线路与时段生成名称（如「89路 · 上班」或「89路 · 周末早班」），也可点快捷标签或手动改名；打开「自动命名」可恢复自动生成。选择通勤日，每次最长 3 小时，不能跨午夜。系统可能延后启动，错过整个时段就会跳过。")
        GuideStep(3, "告诉应用要走几分钟",
            "设置步行时间，选择出门和到站提醒。选好振动或响铃后点「试一下」，确认效果再保存。")
        GuideStep(4, "试一次临时盯车",
            "「立即临时盯车」最长 30 分钟，提前结束不影响定时计划。例如 16 点试用，今天 19 点仍会盯车。临时盯车期间同一订阅到点，会转为定时盯车，按原计划结束。其他订阅会等临时盯车结束，仍在时段内才会补查。")
        GuideStep(5, "恢复今日计划",
            "定时盯车时点「已上车」，只暂停今天这一条。误点后回到首页，点「恢复今日计划」。如果还在时段内，会接着盯到原定结束时间。", last = true)
    }
    PrimaryButton("新建盯车订阅", vm::create, icon = Icons.Default.Add)
    SurfaceCard(onClick = { vm.openLive() }) {
        Heading("只想看一眼？试试实时查车", Icons.Default.Search)
        Hint("搜站名，按道路和方位选站台，再按线路号或终点筛选。每 15 秒刷新，离开页面即停止。最近查看的 3 个站台可以一键重看或清空。也可在订阅卡片点「查车」，不用开启盯车或提醒。")
    }
}

@Composable
private fun GuideStep(number: Int, title: String, body: String, last: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        Column(Modifier.fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(30.dp).background(colors.primaryContainer, CircleShape), Alignment.Center) {
                Text(number.toString(), fontWeight = FontWeight.Bold, color = colors.primary, fontSize = 15.sp)
            }
            if (!last) Box(Modifier.padding(vertical = 4.dp).width(2.dp).weight(1f)
                .background(colors.outlineVariant, CircleShape))
        }
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f).padding(top = 3.dp, bottom = if (last) 4.dp else 21.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            Spacer(Modifier.height(5.dp))
            Text(body, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun ReminderGuide(missed: Boolean, choose: (Boolean) -> Unit, permissions: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val sample = remember { RearContents.sample(UserPrefs()) }
    val row = sample.row.copy(bus1Minutes = if (missed) 3 else 6)
    val model = BusStateEvaluator.restore(row, sample.rule.walkMinutes)
    Column {
        Heading("还有多久出门？")
        Text("假设走到站台要 5 分钟，下一班车 14 分钟后到。点选最近一班的到站时间，看看建议有什么变化。",
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
    }
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        listOf("6 分钟后到", "3 分钟后到").forEachIndexed { i, label ->
            val selected = missed == (i == 1)
            val shape = RoundedCornerShape(14.dp)
            Box(Modifier.weight(1f).clip(shape)
                .background(if (selected) colors.primary else colors.surfaceVariant)
                .selectable(selected, onClick = { choose(i == 1) }, role = Role.RadioButton)
                .heightIn(min = 48.dp).padding(6.dp), Alignment.Center) {
                Text(label, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center,
                    color = if (selected) colors.onPrimary else colors.onSurfaceVariant)
            }
        }
    }
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
        color = Panel, contentColor = Color.White) {
        Column(Modifier.padding(18.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("2路 · 星海广场", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Text("示例", style = MaterialTheme.typography.bodySmall, color = Color(0xFFB4C4DC))
            }
            Spacer(Modifier.height(14.dp))
            Text(model.advice, color = if (model.urgent) Color(0xFFFFA3A3) else Color(0xFF62EDBC),
                style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))
            Text(if (model.focusSecond) "最近一班可能赶不上，灵动岛仍显示 3 分钟。按下一班算，14 分钟减去步行的 5 分钟，还能等 9 分钟。"
                else "6 分钟减去步行的 5 分钟，还能等 1 分钟。留意路口等灯的时间。",
                style = MaterialTheme.typography.bodyMedium, color = Color(0xFFD2DFF1))
        }
    }
    SurfaceCard {
        Heading("常见问题")
        Answer("怎样设置强提醒？", "编辑订阅，按分钟或站数设到站提醒。例如设为 8 分钟，达到条件时同一班只响一次。若步行要 5 分钟，打开「出门提醒」后还会在预计到站剩 5 分钟时提醒。两项同时触发只提醒一次。")
        Answer("只想在出门时振动，怎么设置？", "设好步行时间，打开「出门提醒」，把「到站提醒条件」选为「关闭」，再选「仅振动」。点「试一下」会直接振动，可随时停止测试，确认后点「保存」。步行时间设为 0 时不会发出门提醒。若站点与线路的始发站一致，且有明确发车时刻，会按发车时刻提前提醒。")
        Answer("到了出门时间却没有振动？", "编辑订阅，在「仅振动」或「响铃加振动」下点「试一下」。应用直接调用振动器和播放器，提示音跟随铃声和通知音量。请点「声音与振动设置」检查静音、勿扰和振动开关。实时数据中断时不会根据旧车况响铃。")
        Answer("一键清理后怎样继续盯车？", "在首页打开「权限」，开启「前台服务」。小米手机还要在手机管家里锁定任务，允许后台自启动，并将省电策略设为「无限制」。仅开启「隐藏后台」只会隐藏任务卡片。若被系统强行停止，请重新打开应用。")
        Answer("到点为什么还没开始盯车？", "定时启动和意外中断后的恢复由 Android 后台任务调度，省电模式可能让它延后。打开应用可补查仍有效的时段。需要立即开始时可点「立即临时盯车」。")
        Answer("为什么没有收到通知？", "在「权限」里检查通知权限和前台服务开关。提示音和振动可在订阅里单独测试。小米手机还需允许自启动，按需开启后台弹出界面，并将后台耗电设为无限制。")
        Answer("车况显示「重试中」怎么办？", "先检查网络，再点刷新。若仍有车况，留意上次成功查询的时间。若长时间没有车辆信息，请核对方向和运营时段。")
        GuideLink("检查提醒权限", permissions)
    }
}

@Composable
internal fun Answer(question: String, answer: String) {
    val colors = MaterialTheme.colorScheme
    var open by rememberSaveable { mutableStateOf(false) }
    HorizontalDivider(color = colors.outlineVariant)
    Row(Modifier.fillMaxWidth().clickable { open = !open }
        .semantics { stateDescription = if (open) "已展开" else "已收起" }
        .heightIn(min = 52.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(question, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        Icon(if (open) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, null,
            tint = colors.onSurfaceVariant)
    }
    AnimatedVisibility(open) {
        Text(answer, Modifier.padding(bottom = 14.dp), color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun DisplayGuide(vm: MainViewModel, prefs: UserPrefs) {
    val colors = MaterialTheme.colorScheme
    SurfaceCard {
        Heading("小米背屏")
        val sample = remember(prefs) { RearContents.sample(prefs) }
        Box(Modifier.fillMaxWidth().aspectRatio(976f / 596f).clip(RoundedCornerShape(16.dp))) {
            RearCard(sample)
        }
        Spacer(Modifier.height(12.dp))
        Text("时钟图标旁是当前时间，大字是预计到站时间或待发时刻。示例车况固定，时钟与手机同步。",
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        Text("先在系统中开启「妙享背屏」，再到背屏设置调整镜头留白。轻触背屏可刷新，点「已上车」或「结束临时」可结束盯车。",
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        Text("「背屏常驻」默认开启。盯车时划走车况会自动恢复，背屏休眠时等亮屏再恢复。想让车况划走后保持隐藏，可在下方设置里关闭常驻。",
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        GuideLink("打开背屏设置") { vm.navigate(Page.REAR) }
    }
    SurfaceCard {
        Heading("前摄灵动岛")
        Text("灵动岛一直显示最近一班，即使赶不上或已经进站，也会等公交数据更新后再换车。展开胶囊可同时查看两班车。",
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        Text("从首页点「展开胶囊」可暂隐 10 分钟或关闭灵动岛。也可以在下方设置总开关，关闭后通知和背屏照常工作。",
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        GuideLink("调整前摄灵动岛") { vm.navigate(Page.ISLAND) }
    }
    SurfaceCard {
        Heading("通知和桌面小组件")
        Text("在首页「权限 → 后台运行」中，可单独设置前台服务和隐藏后台。长按「前台服务」可改实时通知标题。点桌面图标或通知可返回应用。长按桌面空白处可添加「公交到站 · 盯车哨兵」小组件。",
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
    }
}

@Composable
private fun GuideLink(label: String, onClick: () -> Unit) {
    TextButton(onClick, contentPadding = PaddingValues(vertical = 6.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(20.dp))
    }
}
