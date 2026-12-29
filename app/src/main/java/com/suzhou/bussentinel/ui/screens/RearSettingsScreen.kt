package com.suzhou.bussentinel.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.suzhou.bussentinel.data.local.UserPrefs
import com.suzhou.bussentinel.rear.*
import com.suzhou.bussentinel.ui.HomeData
import com.suzhou.bussentinel.ui.MainViewModel
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@Composable
fun RearSettingsScreen(
    vm: MainViewModel, prefs: UserPrefs, home: HomeData?, panel: RearPanel?, rescan: () -> Unit
) {
    val context = LocalContext.current
    var percent by remember(prefs.cameraPercent) { mutableFloatStateOf(prefs.cameraPercent.toFloat()) }
    val visible by RearDisplays.visible.collectAsState()
    val active = home?.snapshot
    val rule = home?.rules?.firstOrNull { it.id == active?.subscriptionId }
    val displayPrefs = prefs.copy(cameraPercent = percent.roundToInt())
    val data = if (rule != null && active != null) RearContents(rule, active, displayPrefs)
        else RearContents.sample(displayPrefs)
    val showing = panel != null && visible?.displayId == panel.id && visible?.preview == data.preview
    var status by remember(panel?.id, data.preview) { mutableStateOf<String?>(null) }
    var attempt by remember(panel?.id, data.preview) { mutableIntStateOf(0) }
    val opening = "正在打开背屏…"
    LaunchedEffect(attempt, showing, panel?.id, data.preview) {
        if (showing) status = null
        else if (status == opening) {
            delay(2_500L)
            if (status == opening)
                status = "系统没有确认背屏已打开，请点亮背屏后重试，并检查后台弹出界面权限。"
        }
    }
    Column {
        Header("小米背屏", vm::back)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SurfaceCard {
                SwitchLine("盯车时自动显示", prefs.rearEnabled,
                    { vm.setRear(it, percent.roundToInt(), prefs.cameraOnRight) },
                    "适用于带妙享背屏的小米 17 / 18 系列")
                if (prefs.rearEnabled) {
                    HorizontalDivider(Modifier.padding(vertical = 9.dp))
                    SwitchLine("背屏常驻", prefs.rearPersistent, vm::setRearPersistent,
                        if (prefs.rearPersistent) "划走后自动恢复，盯车结束即收起。"
                        else "划走后隐藏，可在首页点「背屏」召回。")
                }
                HorizontalDivider(Modifier.padding(vertical = 9.dp))
                Hint(if (panel == null) "当前未识别到可用的内置背屏" else
                    "${panel.name} · ${panel.width} × ${panel.height}",
                    color = if (panel == null) MaterialTheme.colorScheme.onSurfaceVariant
                        else MaterialTheme.colorScheme.secondary)
            }
            Heading(if (data.preview) "布局预览 · 示例车况" else "布局预览 · 实时车况")
            val ratio = panel?.let { maxOf(it.width, it.height).toFloat() / minOf(it.width, it.height) } ?: (976f / 596f)
            Box(Modifier.fillMaxWidth().aspectRatio(ratio).clip(RoundedCornerShape(26.dp))) {
                RearCard(data)
            }
            SurfaceCard {
                Text("相机避让宽度  ${percent.roundToInt()}%", style = MaterialTheme.typography.titleSmall)
                Slider(value = percent, onValueChange = { percent = it }, valueRange = 0f..50f,
                    onValueChangeFinished = {
                        vm.setRear(prefs.rearEnabled, percent.roundToInt(), prefs.cameraOnRight)
                    })
                SwitchLine("镜头位于右侧", prefs.cameraOnRight,
                    { vm.setRear(prefs.rearEnabled, percent.roundToInt(), it) })
                Hint("顶部时钟显示手机当前时间。轻触背屏车况可刷新或结束盯车。空闲时可预览 15 秒，不会发送提醒。")
            }
            PrimaryButton(when {
                panel == null -> "重新检测背屏"
                data.preview -> "在背屏预览 15 秒"
                else -> "在背屏显示实时车况"
            }, onClick = {
                rescan()
                val current = RearDisplays.find(context)
                status = when {
                    current == null -> "请确认手机配备背屏，并在系统设置中开启妙享背屏。"
                    !prefs.rearEnabled && !data.preview -> "请先开启上方的自动显示开关。"
                    RearDisplays.launch(context, current, data.preview) -> {
                        attempt += 1
                        opening
                    }
                    else -> "系统未允许应用在此背屏上显示。"
                }
            })
            if (showing) Hint(if (data.preview) "背屏正在预览示例车况" else "背屏正在显示实时车况")
            else status?.let { Hint(it) }
            Hint("背屏休眠时不会强制点亮。若亮屏后车况没有恢复，请检查澎湃 OS 的后台弹出界面权限和省电设置，或在首页点「背屏」。")
            Spacer(Modifier.height(10.dp))
        }
    }
}
