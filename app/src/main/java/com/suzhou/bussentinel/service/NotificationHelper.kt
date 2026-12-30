package com.suzhou.bussentinel.service

import android.annotation.SuppressLint
import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.Color
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.suzhou.bussentinel.R
import com.suzhou.bussentinel.data.local.*
import com.suzhou.bussentinel.domain.logic.AlightingSession
import com.suzhou.bussentinel.domain.logic.BusStateEvaluator
import com.suzhou.bussentinel.domain.logic.DepartureTarget
import com.suzhou.bussentinel.domain.logic.Polling
import com.suzhou.bussentinel.domain.model.*
import com.suzhou.bussentinel.scheduler.MonitorActionReceiver
import com.suzhou.bussentinel.ui.MainActivity

class NotificationHelper(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

    private val player = DirectReminderPlayer(context)

    fun createChannels() {
        manager.createNotificationChannels(listOf(
            NotificationChannel(ONGOING, "实时盯车卡片", NotificationManager.IMPORTANCE_LOW).apply {
                description = "盯车期间在锁屏和通知栏静默更新两班车的预计到站时间"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
            reminderChannel(ALERT, "到站提醒卡片"),
            reminderChannel(DEPARTURE, "出门提醒卡片"),
        ))
    }

    // Android does not let an app silence a previously created audible channel.
    // Use separate silent cards so SystemUI does not duplicate the local signal.
    private fun reminderChannel(id: String, name: String) =
        NotificationChannel(id, name, NotificationManager.IMPORTANCE_HIGH).apply {
            description = "显示车况和操作按钮。响铃和振动由应用按订阅设置直接发出。"
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }

    internal fun reminderWarning(mode: ReminderMode) = player.warning(mode)

    internal fun testReminder(mode: ReminderMode, departure: Boolean = true): SignalReport {
        val signal = player.play(TEST_ID, mode)
        val label = if (departure) "出门" else "到站"
        val item = reminder(departure)
            .setContentTitle("${label}提醒测试 · ${mode.label}")
            .setContentText("这是一次测试，不会启动盯车。")
            .setTimeoutAfter(6_000)
            .build()
        post(TEST_ID, item)
        return signal
    }

    fun cancelTest() {
        player.cancel(TEST_ID)
        manager.cancel(TEST_ID)
    }

    private fun home() = PendingIntent.getActivity(context, 0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), flags)

    private fun command(action: String, id: Long, token: Long) =
        PendingIntent.getForegroundService(context, action.hashCode(),
            BusMonitorService.intent(context, action, id, token), flags)

    private fun dismiss(row: RuntimeSnapshotEntity) = PendingIntent.getBroadcast(context, 5,
        MonitorActionReceiver.dismissIntent(context, row.subscriptionId!!, row.sessionStartEpochMs)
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
            .addAction(0, if (row.isTemporaryMode) "结束临时" else "已上车(关)", dismiss(row)).build()
    }

    fun cardAllowed(departure: Boolean = false) =
        NotificationManagerCompat.from(context).areNotificationsEnabled() &&
            (manager.getNotificationChannel(if (departure) DEPARTURE else ALERT)?.importance ?: 0) >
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

    private fun reminder(departure: Boolean) = base(if (departure) DEPARTURE else ALERT)
        .setSilent(true).setOnlyAlertOnce(true)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setCategory(NotificationCompat.CATEGORY_REMINDER)
        .setAutoCancel(true).setColor(Color.rgb(239, 68, 68))

    /** A simultaneous threshold and departure become a single leave-now alert. */
    fun deliver(rule: SubscriptionEntity, result: Polling.Result): Boolean {
        val row = result.row
        val departure = result.departure
        if (!result.alert && departure == null) return false
        if (!row.isMonitoring || row.subscriptionId != rule.id || row.consecutiveFailures > 0) return false
        if (!row.activeAt(System.currentTimeMillis())) return false
        val id = if (departure != null) DEPARTURE_ID else ALERT_ID
        val signal = player.play(id, rule.reminderMode)
        val view = BusStateEvaluator.restore(row, rule.walkMinutes)
        val message: String
        val title: String
        if (departure != null) {
            val next = departure == DepartureTarget.SECOND
            val bus = if (next) view.second else view.first
            val origin = departure == DepartureTarget.ORIGIN
            val behind = !origin && (bus.minutes ?: 0) < rule.walkMinutes
            val timing = when {
                origin -> "${bus.leaveTime} 始发"
                next -> "下一班约 ${bus.minutes} 分钟到"
                else -> "约 ${bus.minutes} 分钟到"
            }
            title = if (behind) "出门时间已到 · ${rule.shortRoute}" else "现在出门 · ${rule.shortRoute}"
            message = listOf(rule.stationName, timing,
                "步行 ${rule.walkMinutes} 分钟", if (behind) "时间偏紧，请注意安全" else "")
                .filter(String::isNotBlank).joinToString(" · ")
        } else {
            title = "${rule.shortRoute}快到${rule.stationName}了"
            message = listOf(view.first.brief, if (view.firstMissed) "首班可能赶不上" else "",
                if (view.focusSecond) "下一班 ${view.second.timeText}" else "", view.advice)
                .filter(String::isNotBlank).joinToString("，")
        }
        val item = reminder(departure != null)
            .setContentTitle(title)
            .setContentText(message).setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .addAction(0, if (row.isTemporaryMode) "结束临时" else "已上车(停)", dismiss(row))
            .build()
        val posted = cardAllowed(departure != null) && post(id, item)
        if (departure != null) manager.cancel(ALERT_ID)
        return signal.started || posted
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

    fun clearOngoing() = manager.cancel(FOREGROUND_ID)
    fun cancelThreshold() {
        player.cancel(ALERT_ID)
        manager.cancel(ALERT_ID)
    }
    fun cancelDeparture() {
        player.cancel(DEPARTURE_ID)
        manager.cancel(DEPARTURE_ID)
    }
    fun cancelAlert() {
        cancelThreshold()
        cancelDeparture()
        clearBlocked()
    }
    fun clearBlocked() = manager.cancel(BLOCKED_ID)

    private fun stopAlightingAction() = PendingIntent.getBroadcast(
        context,
        76,
        MonitorActionReceiver.stopAlightingIntent(context).addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
        flags,
    )

    fun buildAlightingOngoing(session: AlightingSession): Notification {
        val status = when {
            session.arrived -> "已到「${session.targetStationName}」，准备下车！"
            session.remainingStations != null -> "距「${session.targetStationName}」还有 ${session.remainingStations} 站"
            else -> "正在追踪 ${session.busName} → ${session.targetStationName}"
        }
        val detail = listOfNotNull(
            status,
            session.lastStationName?.let { "最近经过 $it" },
            if (session.updateFailed) "位置重试中" else null,
        ).joinToString(" · ")
        return silent()
            .setContentTitle("下车守护 · ${session.routeName}（${session.busName}）")
            .setContentText(detail)
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .addAction(0, "已下车(关)", stopAlightingAction())
            .build()
    }

    fun updateAlighting(session: AlightingSession) {
        post(ALIGHTING_ONGOING_ID, buildAlightingOngoing(session))
    }

    fun deliverAlightingAlert(session: AlightingSession) {
        val text = if (session.arrived) {
            "${session.busName} 已到达「${session.targetStationName}」，请立即下车！"
        } else {
            "${session.busName} 距「${session.targetStationName}」仅剩 ${session.remainingStations ?: session.leadStations} 站，请准备下车！"
        }
        val item = base(ALERT)
            .setContentTitle("准备下车 · ${session.targetStationName}")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .addAction(0, "已下车", stopAlightingAction())
            .build()
        post(ALIGHTING_ALERT_ID, item)
    }

    fun cancelAlighting() {
        manager.cancel(ALIGHTING_ONGOING_ID)
        manager.cancel(ALIGHTING_ALERT_ID)
    }

    companion object {
        const val FOREGROUND_ID = 71
        const val ALERT_ID = 72
        const val BLOCKED_ID = 73
        const val DEPARTURE_ID = 74
        const val TEST_ID = 75
        const val ALIGHTING_ONGOING_ID = 76
        const val ALIGHTING_ALERT_ID = 77
        const val ONGOING = "channel_monitor_ongoing"
        const val ALERT = "channel_arrival_card_v2"
        const val DEPARTURE = "channel_departure_card_v2"
    }
}
