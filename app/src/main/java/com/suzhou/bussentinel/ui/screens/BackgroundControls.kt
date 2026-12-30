package com.suzhou.bussentinel.ui.screens

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import com.suzhou.bussentinel.data.local.UserPrefs
import com.suzhou.bussentinel.ui.MainViewModel

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun BackgroundControls(vm: MainViewModel, prefs: UserPrefs) {
    var confirmingOff by rememberSaveable { mutableStateOf(false) }
    var editingTitle by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val enabled = prefs.foregroundEnabled
    SurfaceCard {
        Heading("后台运行")
        Row(
            Modifier.fillMaxWidth().heightIn(min = 70.dp)
                .combinedClickable(
                    role = Role.Switch, onLongClickLabel = "修改盯车通知标题",
                    onLongClick = { editingTitle = true },
                    onClick = { if (enabled) confirmingOff = true else vm.setForegroundEnabled(true) },
                ).semantics { toggleableState = ToggleableState(enabled) }
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                Text("前台服务", style = MaterialTheme.typography.bodyMedium)
                Hint(if (enabled) "盯车时保留通知。定时启动和恢复可能延迟，长按可改通知标题。"
                    else "自动盯车已暂停。开启后恢复订阅计划，长按可改通知标题。")
            }
            Switch(checked = enabled, onCheckedChange = null)
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp), color = colors.outlineVariant)
        SwitchLine("隐藏后台", prefs.hideFromRecents, vm::hideFromRecents,
            "在最近任务列表中隐藏。点桌面图标或盯车通知可返回。")
        Spacer(Modifier.height(10.dp))
        Answer("小米清理后台后仍会退出？",
            "打开「手机管家 → 设置 → 优化加速（或加速设置）→ 锁定任务」，选中苏州盯车哨兵。若只能在最近任务中上锁，先关闭「隐藏后台」，长按任务卡片点锁，再开启隐藏。请确认系统仍保留锁定。\n\n在应用管理中允许后台自启动，把省电策略设为「无限制」。使用背屏时也请允许后台弹出界面。不同系统版本的菜单名称可能不同。强行停止后要重新打开应用。")
        if (android.os.Build.MANUFACTURER.lowercase() in setOf("xiaomi", "redmi", "poco")) {
            TextButton(onClick = { openSecurityCenter(context) }) { Text("打开小米手机管家") }
        }
    }
    if (confirmingOff) {
        AlertDialog(
            modifier = Modifier.privateInOverview(), onDismissRequest = { confirmingOff = false },
            title = { Text("关闭前台服务？") },
            text = { Text("会结束本次盯车，暂停定时盯车、出门和到站提醒。保留所有订阅，重新开启后恢复计划。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmingOff = false
                    vm.setForegroundEnabled(false)
                }) { Text("关闭并暂停", color = colors.error) }
            },
            dismissButton = { TextButton(onClick = { confirmingOff = false }) { Text("取消") } },
        )
    }
    if (editingTitle) NotificationTitleDialog(prefs.notificationTitle, { editingTitle = false }) {
        vm.setNotificationTitle(it)
        editingTitle = false
    }
}

@Composable
private fun NotificationTitleDialog(initial: String, close: () -> Unit, save: (String) -> Unit) {
    var value by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        modifier = Modifier.privateInOverview(), onDismissRequest = close,
        title = { Text("盯车通知标题") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Hint("只修改实时通知的标题。留空时跟随订阅名称，线路和站名始终显示。")
                OutlinedTextField(
                    value = value, modifier = Modifier.fillMaxWidth(), singleLine = true,
                    onValueChange = { if (it.codePointCount(0, it.length) <= 24) value = it },
                    label = { Text("自定义标题") },
                    placeholder = { Text("使用订阅名称") },
                    suffix = { Hint("${value.codePointCount(0, value.length)}/24") },
                )
                TextButton(onClick = { value = "" }) { Text("恢复默认") }
            }
        },
        confirmButton = { TextButton(onClick = { save(value) }) { Text("保存") } },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}

private fun openSecurityCenter(context: Context) {
    val opened = runCatching {
        val launch = context.packageManager.getLaunchIntentForPackage("com.miui.securitycenter")
            ?: return@runCatching false
        context.startActivity(launch)
        true
    }.getOrDefault(false)
    if (!opened) {
        Toast.makeText(context, "请从桌面打开手机管家，搜索锁定任务", Toast.LENGTH_LONG).show()
        openPermission(context)
    }
}
