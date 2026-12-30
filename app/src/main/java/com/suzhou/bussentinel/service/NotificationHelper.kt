package com.suzhou.bussentinel.service

import android.annotation.SuppressLint
import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.media.AudioAttributes
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.suzhou.bussentinel.R
import com.suzhou.bussentinel.data.local.*
import com.suzhou.bussentinel.domain.logic.BusStateEvaluator
import com.suzhou.bussentinel.domain.logic.DepartureTarget
import com.suzhou.bussentinel.domain.logic.Polling
import com.suzhou.bussentinel.domain.model.*
import com.suzhou.bussentinel.scheduler.AlarmReceiver
import com.suzhou.bussentinel.ui.MainActivity

class NotificationHelper(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

    fun createChannels() {
        manager.createNotificationChannels(listOf(
            NotificationChannel(ONGOING, "实时盯车卡片", NotificationManager.IMPORTANCE_LOW).apply {
                description = "盯车期间在锁屏和通知栏静默更新两班车的预计到站时间"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
            reminderChannel(ALERT, "到站提醒 · 响铃加振动", ReminderMode.BOTH)
        ) + ReminderMode.entries.map { mode ->
            val name = if (mode == ReminderMode.BOTH) "出门提醒" else "公交提醒"
            reminderChannel(channel(mode), "$name · ${mode.label}", mode)
        })
    }

    // Channel settings are immutable after creation. Switching a mode must
    // select a channel, not attempt to rewrite the previous user's settings.
    private fun reminderChannel(id: String, title: String, mode: ReminderMode) =
        NotificationChannel(id, title, NotificationManager.IMPORTANCE_HIGH).apply {
            description = when (id) {
                ALERT -> "到达设定的分钟或站数时提醒"
                DEPARTURE -> "步行出发时间到了，提醒你现在出门"
                else -> "出门或到站时按订阅选择的方式提醒"
            }
            if (mode.vibrate) vibrationPattern = longArrayOf(0, 350, 160, 500, 160, 500)
            enableVibration(mode.vibrate)
            if (mode.sound) setSound(Settings.System.DEFAULT_NOTIFICATION_URI,
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            else setSound(null, null)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }

    fun testReminder(mode: ReminderMode, departure: Boolean = true): Boolean {
        if (!alertsAllowed(mode, departure)) return false
        val label = if (departure) "出门" else "到站"
        val item = reminder(mode, departure)
            .setContentTitle("${label}提醒测试 · ${mode.label}")
            .setContentText("这是一次测试，不会启动盯车。")
            .setTimeoutAfter(6_000)
            .build()
        return post(TEST_ID, item)
    }

    private fun home() = PendingIntent.getActivity(context, 0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), flags)

    private fun command(action: String, id: Long, token: Long) =
        PendingIntent.getForegroundService(context, action.hashCode(),
            BusMonitorService.intent(context, action, id, token), flags)

    private fun dismiss(row: RuntimeSnapshotEntity) = PendingIntent.getBroadcast(context, 5,
        AlarmReceiver.dismissIntent(context, row.subscriptionId!!, row.sessionStartEpochMs)
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND), flags)

    private fun base(channel: String) = NotificationCompat.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_bus_status)
        .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        .setColor(Color.rgb(37, 99, 235))
        .setContentIntent(home())

    private fun silent() = base(ONGOING).setOngoing(true).setOnlyAlertOnce(true)
        .setSilent(true).setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

    fun starting(): Notification = silent().setContentTitle("苏州盯车哨兵")
        .setContentText("正在获取实时车况…").build()

    fun ongoing(
        rule: SubscriptionEntity, row: RuntimeSnapshotEntity, islandEnabled: Boolean = true,
        title: String = "",
    ): Notification {
        val model = BusStateEvaluator.restore(row, rule.walkMinutes)
        val retry = row.consecutiveFailures > 0
        val line = when {
            row.lastSuccessEpochMs == 0L -> if (retry) "车况暂不可用，正在重试" else "正在查询两班车…"
            else -> listOfNotNull(
                if (retry) "重试中" else null,
                "第1班 ${model.first.brief}" + if (model.firstMissed) "（可能赶不上）" else "",
                model.advice.takeIf { it.isNotEmpty() && !retry && model.pendingDeparture == null }?.let {
                    if (model.focusSecond) "下一班 · $it" else it
                },
                "下班 ${model.secondLine}"
            ).joinToString("  |  ")
        }
        return silent().setContentTitle("${title.ifBlank { rule.name }} · ${rule.shortRoute}（${rule.stationName}）")
            .setWhen(row.lastSuccessEpochMs.takeIf { it > 0 } ?: row.sessionStartEpochMs)
            .setShowWhen(true).setContentText(line)
            .setStyle(NotificationCompat.BigTextStyle().bigText(line))
            .addAction(0, "立即刷新", command(BusMonitorService.REFRESH, rule.id, row.sessionStartEpochMs))
            .apply {
                if (islandEnabled) addAction(0, "显示胶囊",
                    command(BusMonitorService.RECALL, rule.id, row.sessionStartEpochMs))
            }
            .addAction(0, "已上车(关)", dismiss(row)).build()
    }

    fun alertsAllowed(mode: ReminderMode = ReminderMode.BOTH, departure: Boolean = false) =
        NotificationManagerCompat.from(context).areNotificationsEnabled() &&
            (manager.getNotificationChannel(channel(mode, departure))?.importance ?: 0) >
                NotificationManager.IMPORTANCE_NONE

    fun update(
        rule: SubscriptionEntity, row: RuntimeSnapshotEntity, islandEnabled: Boolean, useIsland: Boolean,
        title: String = "",
    ): Boolean {
        val notification = ongoing(rule, row, islandEnabled, title)
        if (islandEnabled && useIsland) {
            try {
                XiaomiIsland.attach(context, notification, rule, row)
                if (post(FOREGROUND_ID, notification)) return true
            } catch (_: RuntimeException) {
                // A vendor service may reject an otherwise valid extension.
            }
            post(FOREGROUND_ID, ongoing(rule, row, islandEnabled, title))
        } else post(FOREGROUND_ID, notification)
        return false
    }

    private fun reminder(mode: ReminderMode, departure: Boolean) = base(channel(mode, departure))
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setCategory(NotificationCompat.CATEGORY_REMINDER)
        .setAutoCancel(true).setColor(Color.rgb(239, 68, 68))

    /** A simultaneous threshold and departure become a single leave-now alert. */
    fun deliver(rule: SubscriptionEntity, result: Polling.Result): Boolean {
        val row = result.row
        val departure = result.departure
        if (!result.alert && departure == null) return false
        if (!row.isMonitoring || row.subscriptionId != rule.id || row.consecutiveFailures > 0) return false
        if (!alertsAllowed(rule.reminderMode, departure != null)) return false
        val view = BusStateEvaluator.restore(row, rule.walkMinutes)
        val message: String
        val title: String
        if (departure != null) {
            val next = departure == DepartureTarget.SECOND
            val bus = if (next) view.second else view.first
            val behind = (bus.minutes ?: 0) < rule.walkMinutes
            title = if (behind) "出门时间已到 · ${rule.shortRoute}" else "现在出门 · ${rule.shortRoute}"
            message = listOf(rule.stationName, if (next) "下一班约 ${bus.minutes} 分钟到" else "约 ${bus.minutes} 分钟到",
                "步行 ${rule.walkMinutes} 分钟", if (behind) "时间偏紧，请注意安全" else "")
                .filter(String::isNotBlank).joinToString(" · ")
        } else {
            title = "${rule.shortRoute}快到${rule.stationName}了"
            message = listOf(view.first.brief, if (view.firstMissed) "首班可能赶不上" else "",
                if (view.focusSecond) "下一班 ${view.second.timeText}" else "", view.advice)
                .filter(String::isNotBlank).joinToString("，")
        }
        val item = reminder(rule.reminderMode, departure != null)
            .setContentTitle(title)
            .setContentText(message).setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .addAction(0, "已上车(停)", dismiss(row))
            .build()
        val sent = post(if (departure != null) DEPARTURE_ID else ALERT_ID, item)
        if (sent && departure != null) manager.cancel(ALERT_ID)
        return sent
    }

    fun resumeBlocked() {
        post(BLOCKED_ID, base(ONGOING).setContentTitle("本次盯车已中断")
            .setContentText("点此重新打开应用，在原时段内继续盯车。")
            .setAutoCancel(true).build())
    }

    fun blocked(id: Long) {
        val action = command(BusMonitorService.TEMPORARY, id, 0)
        post(BLOCKED_ID, base(ONGOING).setContentTitle("系统限制了自动启动")
            .setContentText("点此开始 30 分钟临时盯车，稍后可在权限体检中检查设置")
            .setContentIntent(action).setAutoCancel(true).build())
    }

    @SuppressLint("MissingPermission")
    private fun post(id: Int, notification: Notification): Boolean {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        return try { manager.notify(id, notification); true } catch (_: SecurityException) { false }
    }

    fun cancelThreshold() = manager.cancel(ALERT_ID)
    fun cancelDeparture() = manager.cancel(DEPARTURE_ID)
    fun cancelAlert() {
        cancelThreshold()
        cancelDeparture()
        clearBlocked()
    }
    fun clearBlocked() = manager.cancel(BLOCKED_ID)

    companion object {
        const val FOREGROUND_ID = 71
        const val ALERT_ID = 72
        const val BLOCKED_ID = 73
        const val DEPARTURE_ID = 74
        const val TEST_ID = 75
        const val ONGOING = "channel_monitor_ongoing"
        const val ALERT = "channel_bus_alert"
        private const val DEPARTURE = "channel_departure_both"

        fun channel(mode: ReminderMode, departure: Boolean = true) = when (mode) {
            ReminderMode.VIBRATE -> "channel_reminder_vibrate"
            ReminderMode.RING -> "channel_reminder_ring"
            ReminderMode.BOTH -> if (departure) DEPARTURE else ALERT
        }
    }
}
