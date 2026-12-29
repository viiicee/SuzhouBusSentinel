package com.suzhou.bussentinel.ui.screens

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.domain.model.ReminderMode
import com.suzhou.bussentinel.domain.model.departureEnabled
import com.suzhou.bussentinel.graph
import com.suzhou.bussentinel.service.NotificationHelper
import kotlinx.coroutines.delay

private fun openReminderChannel(context: Context, id: String) {
    if (NotificationManagerCompat.from(context).areNotificationsEnabled()) {
        val settings = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, id)
        if (runCatching { context.startActivity(settings) }.isSuccess) return
    }
    openPermission(context, PermissionKind.NOTIFICATION)
}

private fun reminderWarning(context: Context, mode: ReminderMode, id: String): String? {
    val notifications = context.getSystemService(NotificationManager::class.java)
    val audio = context.getSystemService(AudioManager::class.java)
    val channel = notifications.getNotificationChannel(id)
    return when {
        !NotificationManagerCompat.from(context).areNotificationsEnabled() -> "请先允许应用发送通知。"
        channel == null || channel.importance == NotificationManager.IMPORTANCE_NONE -> "系统已关闭此类通知，请在设置中开启。"
        channel.importance < NotificationManager.IMPORTANCE_DEFAULT -> "此类通知已设为静默，请检查系统通知设置。"
        mode.vibrate && !channel.shouldVibrate() -> "系统已关闭此类通知的振动，请在设置中开启。"
        mode.sound && channel.sound == null -> "系统已关闭此类通知的提示音，请在设置中选择铃声。"
        !mode.sound && channel.sound != null -> "此类通知在系统中已设置铃声，可能仍会响铃。"
        !mode.vibrate && channel.shouldVibrate() -> "此类通知在系统中开启了振动，可能仍会振动。"
        notifications.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL ->
            "勿扰模式可能阻止提示音或振动。"
        audio.ringerMode == AudioManager.RINGER_MODE_SILENT -> "手机处于静音模式，可能不会响铃或振动。"
        mode.sound && (audio.ringerMode == AudioManager.RINGER_MODE_VIBRATE ||
            audio.getStreamVolume(AudioManager.STREAM_NOTIFICATION) == 0) -> "请检查手机的响铃模式和通知音量。"
        else -> null
    }
}

@Composable
internal fun ReminderControls(rule: SubscriptionEntity, select: (ReminderMode) -> Unit) {
    val context = LocalContext.current
    val mode = rule.reminderMode
    val departure = rule.departureEnabled
    val channel = NotificationHelper.channel(mode, departure)
    var warning by remember(channel) { mutableStateOf(reminderWarning(context, mode, channel)) }
    var message by remember(channel) { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { warning = reminderWarning(context, mode, channel) }

    fun test() {
        warning = reminderWarning(context, mode, channel)
        val sent = context.graph.notifications.testReminder(mode, departure)
        message = if (sent) "测试通知已发送，实际效果受手机设置影响。" else "无法发送测试通知，请检查系统通知设置。"
        testing = sent
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) test() else warning = "未获得通知权限，请在系统通知设置中开启。"
    }
    LaunchedEffect(testing) {
        if (testing) {
            delay(3_000)
            testing = false
        }
    }
    Text("提醒方式", style = MaterialTheme.typography.titleSmall)
    Spacer(Modifier.height(8.dp))
    Choices(ReminderMode.entries.map { it.label }, mode.ordinal) { select(ReminderMode.entries[it]) }
    Spacer(Modifier.height(8.dp))
    Hint(when {
        departure && rule.alertType != "OFF" -> "出门和到站提醒都用此方式。两项同时触发只提醒一次。"
        departure -> "出门时提醒一次，实时盯车卡片保持静音。"
        else -> "到站时提醒一次，实时盯车卡片保持静音。"
    })
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = { openReminderChannel(context, channel) },
            contentPadding = PaddingValues(horizontal = 2.dp)) { Text("系统通知设置") }
        OutlinedButton(onClick = {
            if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context,
                    Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                request.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else test()
        }, enabled = !testing) { Text(if (testing) "已发送" else "试一下") }
    }
    val feedback = warning ?: message
    if (feedback != null) Hint(feedback, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        if (warning == null) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error)
}
