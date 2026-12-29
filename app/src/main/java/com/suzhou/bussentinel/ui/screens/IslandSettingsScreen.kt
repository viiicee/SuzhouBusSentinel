package com.suzhou.bussentinel.ui.screens

import android.hardware.display.DisplayManager
import android.view.Display
import android.view.WindowManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.suzhou.bussentinel.data.local.UserPrefs
import com.suzhou.bussentinel.overlay.*
import com.suzhou.bussentinel.service.BusMonitorService
import com.suzhou.bussentinel.service.XiaomiIsland
import com.suzhou.bussentinel.ui.HomeData
import com.suzhou.bussentinel.ui.MainViewModel
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
private fun PlacementOption(label: String, detail: String, checked: Boolean, select: () -> Unit) {
    Row(Modifier.fillMaxWidth().selectable(checked, role = Role.RadioButton, onClick = select)
        .padding(vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleSmall)
            Hint(detail, Modifier.padding(top = 4.dp))
        }
        RadioButton(selected = checked, onClick = null, modifier = Modifier.padding(start = 12.dp))
    }
}

@Composable
private fun AdjustPosition(label: String, value: Int, min: Int, max: Int, update: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        Text((if (value > 0) "+" else "") + "$value dp", color = colors.primary,
            style = MaterialTheme.typography.titleSmall)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton({ update(value - 1) }, enabled = value > min,
            modifier = Modifier.semantics { contentDescription = "减少$label" }) {
            Text("−", style = MaterialTheme.typography.titleLarge)
        }
        Slider(value.toFloat(), onValueChange = { update(it.roundToInt()) },
            valueRange = min.toFloat()..max.toFloat(),
            modifier = Modifier.weight(1f).semantics { contentDescription = label })
        IconButton({ update(value + 1) }, enabled = value < max,
            modifier = Modifier.semantics { contentDescription = "增加$label" }) {
            Text("+", style = MaterialTheme.typography.titleLarge)
        }
    }
}

@Composable
fun IslandSettingsScreen(vm: MainViewModel, prefs: UserPrefs, home: HomeData?, canOverlay: Boolean) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val scope = rememberCoroutineScope()
    val geometry = remember(configuration) {
        DisplayGeometry.read(context.getSystemService(WindowManager::class.java),
            context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)!!,
            context.resources.displayMetrics.density)
    }
    val horizontal = geometry.width > geometry.height
    val recognized = geometry.frame(IslandPlacement()) != null
    val placement = prefs.island
    var support by remember { mutableStateOf(XiaomiIsland.Support()) }
    val native = support.available && placement.mode == IslandMode.SYSTEM
    val active = home?.snapshot
    val showSample = prefs.islandEnabled && home != null && active == null && canOverlay && !native && !horizontal
    var sample by remember { mutableStateOf<FloatingPillController?>(null) }
    LifecycleResumeEffect(showSample) {
        val lookup = scope.launch { support = XiaomiIsland.support(context) }
        val view = if (showSample) FloatingPillController(context, scope, {}, {}) else null
        sample = view
        onPauseOrDispose {
            lookup.cancel()
            sample = null
            view?.destroy()
        }
    }
    LaunchedEffect(sample, prefs) { sample?.preview(prefs) }
    val colors = MaterialTheme.colorScheme
    Column {
        Header("前摄灵动岛", vm::back) {
            if (prefs.islandEnabled) TextButton({ vm.placeIsland(IslandPlacement()) }) { Text("恢复默认") }
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) settings@{
            SurfaceCard {
                SwitchLine("显示灵动岛", prefs.islandEnabled, vm::setIslandEnabled,
                    if (prefs.islandEnabled) "适用于所有订阅，可在单条订阅中设置是否自动显示。"
                    else "已关闭。盯车、通知提醒和背屏继续工作。")
            }
            if (!prefs.islandEnabled) {
                Hint("再次开启会沿用上次的位置、镜头留白和各订阅的设置。")
                return@settings
            }
            Surface(color = colors.primaryContainer, shape = MaterialTheme.shapes.large,
                modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text(when {
                        horizontal -> "横屏时自动隐藏"
                        native -> "由小米超级岛显示"
                        placement.mode == IslandMode.FLOATING -> "已选择自由悬浮"
                        placement.mode == IslandMode.CAMERA -> "已固定在顶部中央"
                        recognized -> "已识别居中前摄"
                        else -> "系统未提供居中挖孔位置"
                    }, style = MaterialTheme.typography.titleMedium, color = colors.onPrimaryContainer)
                    Spacer(Modifier.height(6.dp))
                    Hint(when {
                        horizontal -> "竖屏时可预览位置。"
                        native -> "查看效果请开启盯车，系统控制岛的位置与交互。"
                        !canOverlay -> "打开悬浮窗权限后即可在屏幕顶部预览。"
                        active != null -> "即使可能赶不上，仍会显示最近一班。展开可查看两班车。"
                        else -> "屏幕顶部为 814 路示例。离开此页即关闭预览。"
                    }, color = colors.onPrimaryContainer)
                    if (!native && !canOverlay) TextButton({ openPermission(context, PermissionKind.OVERLAY) }) {
                        Text("开启悬浮窗")
                    } else if (!native && !horizontal && active != null) {
                        TextButton({
                            vm.send(BusMonitorService.EXPAND, active.subscriptionId!!, active.sessionStartEpochMs)
                        }) { Text("展开胶囊") }
                    }
                }
            }
            SurfaceCard {
                PlacementOption("自动贴合", "围绕居中镜头展示，识别不到时移至状态栏下方。",
                    placement.mode == IslandMode.AUTO || (placement.mode == IslandMode.SYSTEM && !native)) {
                    vm.placeIsland(placement.copy(mode = IslandMode.AUTO))
                }
                HorizontalDivider(color = colors.outlineVariant)
                PlacementOption("固定在顶部中央", "适合镜头居中，但系统没有报告挖孔位置的手机。",
                    placement.mode == IslandMode.CAMERA) { vm.placeIsland(placement.copy(mode = IslandMode.CAMERA)) }
                HorizontalDivider(color = colors.outlineVariant)
                PlacementOption("自由悬浮", "显示在状态栏下方，盯车时可长按拖动。",
                    placement.mode == IslandMode.FLOATING) { vm.placeIsland(placement.copy(mode = IslandMode.FLOATING)) }
                if (support.available) {
                    HorizontalDivider(color = colors.outlineVariant)
                    PlacementOption("小米系统超级岛", "需小米平台批准应用场景。若没有上岛，请选自动贴合。",
                        native) { vm.placeIsland(placement.copy(mode = IslandMode.SYSTEM)) }
                }
            }
            if (!native && placement.mode != IslandMode.FLOATING && (recognized || placement.mode == IslandMode.CAMERA)) {
                SurfaceCard {
                    AdjustPosition("上下偏移", placement.verticalDp, -14, 18) {
                        vm.placeIsland(placement.copy(verticalDp = it))
                    }
                    HorizontalDivider(Modifier.padding(bottom = 12.dp), color = colors.outlineVariant)
                    AdjustPosition("镜头两侧留白", placement.gapDp, 0, 24) {
                        vm.placeIsland(placement.copy(gapDp = it))
                    }
                    Hint("按实际镜头位置微调。负值上移，正值下移。")
                }
            }
            if (!support.available && (support.protocol >= 3 || placement.mode == IslandMode.SYSTEM))
                Hint("小米系统超级岛暂不可用。可用悬浮窗自动贴合前摄。")
            if (!native) Hint("若状态栏无法点按，请从首页点「展开胶囊」。自由悬浮模式支持长按拖动和上滑暂隐 10 分钟。")
            Spacer(Modifier.height(10.dp))
        }
    }
}
