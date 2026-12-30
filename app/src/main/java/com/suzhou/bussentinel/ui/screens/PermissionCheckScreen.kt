package com.suzhou.bussentinel.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.data.local.UserPrefs
import com.suzhou.bussentinel.domain.model.departureEnabled
import com.suzhou.bussentinel.rear.RearPanel
import com.suzhou.bussentinel.service.NotificationHelper
import com.suzhou.bussentinel.ui.MainViewModel
import com.suzhou.bussentinel.ui.Page

enum class PermissionKind(val title: String, val usage: String) {
    NOTIFICATION("通知权限", "显示锁屏卡片和出门强提醒"),
    EXACT("精确闹钟", "让订阅在设定时间准时启动"),
    BATTERY("忽略电池优化", "减少息屏后系统中断盯车"),
    OVERLAY("悬浮窗", "在其他应用上方显示微胶囊")
}

fun permissionStatus(context: Context, rules: List<SubscriptionEntity>): Map<PermissionKind, Boolean> {
    val manager = context.getSystemService(NotificationManager::class.java)
    val channels = buildSet {
        add(NotificationHelper.ONGOING)
        for (rule in rules) {
            if (rule.departureEnabled) add(NotificationHelper.channel(rule.reminderMode))
            if (rule.alertType != "OFF") add(NotificationHelper.channel(rule.reminderMode, departure = false))
        }
    }
    val notifications = NotificationManagerCompat.from(context).areNotificationsEnabled() &&
        (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context,
            Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
        channels.none {
            manager.getNotificationChannel(it)?.importance == NotificationManager.IMPORTANCE_NONE
        }
    return mapOf(
        PermissionKind.NOTIFICATION to notifications,
        PermissionKind.EXACT to (Build.VERSION.SDK_INT < 31 ||
            context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()),
        PermissionKind.BATTERY to context.getSystemService(PowerManager::class.java)
            .isIgnoringBatteryOptimizations(context.packageName),
        PermissionKind.OVERLAY to Settings.canDrawOverlays(context)
    )
}

@SuppressLint("BatteryLife")
fun openPermission(context: Context, kind: PermissionKind? = null) {
    val app = Uri.fromParts("package", context.packageName, null)
    val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app)
    val target = when (kind) {
        PermissionKind.NOTIFICATION -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        PermissionKind.EXACT -> if (Build.VERSION.SDK_INT >= 31)
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, app) else details
        PermissionKind.BATTERY -> Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, app)
        PermissionKind.OVERLAY -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, app)
        null -> details
    }
    for (intent in listOf(target, details)) {
        if (runCatching { context.startActivity(intent) }.isSuccess) return
    }
    Toast.makeText(context, "请在系统设置中找到苏州盯车哨兵", Toast.LENGTH_LONG).show()
}

@Composable
fun PermissionCheckScreen(
    vm: MainViewModel, permissions: Map<PermissionKind, Boolean>, panel: RearPanel?,
    prefs: UserPrefs, request: (PermissionKind) -> Unit
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    Column {
        Header("防杀后台权限体检", vm::back)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            val count = permissions.values.count { it }
            val total = permissions.size
            val islandEnabled = PermissionKind.OVERLAY in permissions
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = colors.primaryContainer) {
                Column(Modifier.padding(18.dp)) {
                    Text(if (count == total) "$total 项权限已开启" else "已开启 $count / $total 项权限",
                        style = MaterialTheme.typography.titleMedium, color = colors.onPrimaryContainer)
                    Spacer(Modifier.height(6.dp))
                    Hint(if (!prefs.foregroundEnabled) "前台服务已关闭，定时盯车和提醒已暂停。"
                    else if (count == total) "定时盯车和到站提醒所需权限已开启。" else
                        "开启以下权限，让提醒在通勤时准点送达。", color = colors.onPrimaryContainer)
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(progress = { count.toFloat() / total }, modifier = Modifier.fillMaxWidth())
                }
            }
            BackgroundControls(vm, prefs)
            SurfaceCard {
                permissions.keys.forEachIndexed { index, kind ->
                    if (index != 0) HorizontalDivider(color = colors.outlineVariant)
                    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(kind.title, style = MaterialTheme.typography.titleSmall)
                            Spacer(Modifier.height(3.dp))
                            Hint(kind.usage)
                        }
                        if (permissions[kind] == true) {
                            Icon(Icons.Default.Check, null, Modifier.size(20.dp), tint = colors.secondary)
                            Text(" 已开启", style = MaterialTheme.typography.bodyMedium, color = colors.secondary)
                        } else {
                            TextButton({ request(kind) }) { Text("去开启") }
                        }
                    }
                }
            }
            SurfaceCard(onClick = { vm.navigate(Page.ISLAND) }) {
                Heading("前摄灵动岛")
                Hint(if (islandEnabled) "可关闭灵动岛，或调整位置和镜头留白。"
                    else "灵动岛已关闭，无需悬浮窗权限。通知和背屏仍可使用。")
                Text("设置前摄灵动岛", modifier = Modifier.padding(top = 12.dp, bottom = 2.dp),
                    style = MaterialTheme.typography.labelLarge, color = colors.primary)
            }
            SurfaceCard {
                Heading("国产手机额外设置")
                Hint("小米、华为、OPPO、vivo、荣耀等机型，请在应用管理中打开「允许自启动」和「后台弹出界面」，把后台耗电管理设为「无限制」。")
                Spacer(Modifier.height(10.dp))
                Hint("小米 17 / 18 系列如配备背屏，请在系统设置中开启妙享背屏。")
                TextButton({ vm.navigate(Page.REAR) }) {
                    Text(if (panel == null) "查看背屏设置" else "设置已识别的背屏")
                }
                OutlinedButton({ openPermission(context) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("打开本应用系统详情页", fontWeight = FontWeight.Medium)
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}
