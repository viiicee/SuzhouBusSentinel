package com.suzhou.bussentinel.ui.screens

import android.content.Intent
import android.provider.Settings
import android.widget.Toast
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.domain.logic.CommuteChime
import com.suzhou.bussentinel.domain.model.ReminderMode
import com.suzhou.bussentinel.domain.model.departureEnabled
import com.suzhou.bussentinel.graph
import com.suzhou.bussentinel.service.SignalReport
import kotlinx.coroutines.delay

@Composable
internal fun ReminderControls(rule: SubscriptionEntity, select: (ReminderMode) -> Unit) {
    val context = LocalContext.current
    val reminders = context.graph.notifications
    val mode = rule.reminderMode
    val departure = rule.departureEnabled
    var warning by remember(mode) { mutableStateOf(reminders.reminderWarning(mode)) }
    var cardAllowed by remember(departure) { mutableStateOf(reminders.cardAllowed(departure)) }
    var result by remember(mode, departure) { mutableStateOf<SignalReport?>(null) }
    var testing by remember(mode, departure) { mutableStateOf(false) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (!testing) result = null
        warning = reminders.reminderWarning(mode)
        cardAllowed = reminders.cardAllowed(departure)
    }
    DisposableEffect(mode, departure) { onDispose { reminders.cancelTest() } }
    LaunchedEffect(testing) {
        if (testing) {
            delay(CommuteChime.DURATION_MS.toLong())
            testing = false
        }
    }
    Text("提醒方式", style = MaterialTheme.typography.titleSmall)
    Spacer(Modifier.height(8.dp))
    Choices(ReminderMode.entries.map { it.label }, mode.ordinal) { select(ReminderMode.entries[it]) }
    Spacer(Modifier.height(8.dp))
    Hint(when {
        departure && rule.alertType != "OFF" -> "出门和到站共用此设置，同时触发只提醒一次。"
        departure -> "到出门时间时提醒一次。"
        else -> "达到到站条件时提醒一次。"
    })
    Hint(if (mode.sound) "提示音跟随铃声和通知音量。静音、振动或勿扰模式下不响铃。"
        else "由手机直接振动四次，请保持系统振动开启。", Modifier.padding(top = 5.dp))
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(onClick = {
            runCatching { context.startActivity(Intent(Settings.ACTION_SOUND_SETTINGS)) }.onFailure {
                Toast.makeText(context, "请打开系统设置中的声音与振动", Toast.LENGTH_SHORT).show()
            }
        }, contentPadding = PaddingValues(horizontal = 2.dp)) { Text("声音与振动设置") }
        OutlinedButton(onClick = {
            if (testing) {
                reminders.cancelTest()
                result = null
                testing = false
            } else {
                warning = reminders.reminderWarning(mode)
                val attempt = reminders.testReminder(mode, departure)
                result = attempt
                testing = attempt.started
            }
        }) { Text(if (testing) "停止测试" else "试一下") }
    }
    val issue = result?.issue ?: warning
    val feedback = when {
        issue != null -> issue
        testing -> "正在测试${mode.label}，不会启动盯车。"
        result != null -> "测试结束。点右上角「保存」应用此设置。"
        else -> null
    }
    if (feedback != null) Hint(feedback, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        if (issue == null) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error)
    if (!cardAllowed) {
        Hint("通知卡片未开启，仍可按上面的选择测试和提醒。")
        TextButton({ openPermission(context, PermissionKind.NOTIFICATION) }) { Text("系统通知设置") }
    }
}
