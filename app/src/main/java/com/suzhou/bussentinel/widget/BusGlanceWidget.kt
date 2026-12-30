package com.suzhou.bussentinel.widget

import android.content.Context
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.*
import androidx.glance.action.*
import androidx.glance.appwidget.*
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.layout.*
import androidx.glance.text.*
import androidx.glance.unit.ColorProvider
import com.suzhou.bussentinel.R
import com.suzhou.bussentinel.data.local.*
import com.suzhou.bussentinel.domain.logic.BusStateEvaluator
import com.suzhou.bussentinel.domain.logic.NextAlarmCalculator
import com.suzhou.bussentinel.domain.model.*
import com.suzhou.bussentinel.graph
import com.suzhou.bussentinel.ui.MainActivity
import java.time.ZonedDateTime
import kotlinx.coroutines.flow.*

private data class PanelState(
    val rule: SubscriptionEntity?, val row: RuntimeSnapshotEntity?, val next: ZonedDateTime?,
    val active: Boolean, val preview: Boolean, val foregroundEnabled: Boolean
)

private fun panel(
    calc: NextAlarmCalculator, rules: List<SubscriptionEntity>,
    row: RuntimeSnapshotEntity?, snoozes: List<SnoozedDate>, enabled: Boolean
): PanelState {
    val now = ZonedDateTime.now()
    val epoch = now.toInstant().toEpochMilli()
    val dates = snoozes.associate { it.subscriptionId to it.date }
    val active = row?.activeAt(epoch) == true
    val preview = !active && row != null && row.previewUntilEpochMs > epoch
    val nearest = rules.mapNotNull { rule -> calc.next(rule, now, dates[rule.id])?.let { rule to it } }
        .minByOrNull { it.second }
    val chosen = rules.firstOrNull { (active || preview) && it.id == row?.subscriptionId }
        ?: nearest?.first ?: rules.firstOrNull()
    val relevant = row?.takeIf { it.subscriptionId == chosen?.id }
    return PanelState(chosen, relevant, chosen?.let { calc.next(it, now, dates[it.id]) },
        active && relevant != null, preview && relevant != null, enabled)
}

class BusGlanceWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val app = context.graph
        val dao = app.dao
        val enabled = app.prefs.data.map { it.foregroundEnabled }.distinctUntilChanged()
        val source = combine(dao.observeRules(), dao.observeRuntime(), dao.observeSnoozes(), enabled) { rules, row, days, on ->
            panel(app.calculator, rules, row, days, on)
        }
        val initial = source.first()
        provideContent {
            val view by source.collectAsState(initial)
            WidgetBody(view)
        }
    }
}

private val white = Color(0xFFFFFFFF)
private val muted = Color(0xFFB4C3D9)
private val mint = Color(0xFF53E3B3)
private val blue = Color(0xFFB9D4FF)
private val urgent = Color(0xFFFFADA7)

@Composable
private fun Label(
    text: String, size: Int = 13, color: Color = white, bold: Boolean = false,
    modifier: GlanceModifier = GlanceModifier, lines: Int = 1
) {
    Text(text, modifier, maxLines = lines, style = TextStyle(color = ColorProvider(color),
        fontSize = size.sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal))
}

@Composable
private fun WidgetBody(view: PanelState) {
    val rule = view.rule
    val small = LocalSize.current.height < 148.dp
    val narrow = LocalSize.current.width < 295.dp
    val root = GlanceModifier.fillMaxSize().background(ImageProvider(R.drawable.widget_background))
        .cornerRadius(22.dp).clickable(actionStartActivity<MainActivity>())
        .padding(horizontal = if (narrow) 11.dp else 15.dp, vertical = if (small) 5.dp else 10.dp)
    if (rule == null) {
        Column(root, verticalAlignment = Alignment.CenterVertically) {
            Image(ImageProvider(R.drawable.ic_bus_status), null, GlanceModifier.size(26.dp))
            Spacer(GlanceModifier.height(5.dp))
            Label("苏州盯车哨兵", 17, bold = true)
            Label("点击配置你的第一条通勤公交订阅", 13, blue, lines = 2)
        }
        return
    }
    val row = view.row
    val params = actionParametersOf(ruleKey to rule.id, tokenKey to (row?.sessionStartEpochMs ?: 0L))
    val live = view.active || view.preview
    Column(root, verticalAlignment = Alignment.CenterVertically) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val label = if (view.active && row?.isTemporaryMode == true) "● 临时盯车中"
                else if (view.active) "● 盯车中" else if (view.preview) "○ 即时查询" else "○ 休眠中"
            Label("$label · ${rule.name}", if (small) 12 else 13, if (view.active) mint else muted, true,
                GlanceModifier.defaultWeight())
            val button = GlanceModifier.size(if (small) 30.dp else 36.dp)
            Label("地图", 12, blue, true, GlanceModifier
                .background(Color(0xFF1E3971)).cornerRadius(10.dp)
                .clickable(actionRunCallback<OpenMapFromWidget>(params))
                .padding(horizontal = 7.dp, vertical = 4.dp))
            Spacer(GlanceModifier.width(4.dp))
            Image(ImageProvider(R.drawable.ic_refresh), "刷新",
                button.clickable(actionRunCallback<RefreshFromWidget>(params)).padding(6.dp))
            if (view.active) Image(ImageProvider(R.drawable.ic_close), if (row?.isTemporaryMode == true) "结束临时盯车" else "关闭今日监控",
                button.clickable(actionRunCallback<CloseFromWidget>(params)).padding(6.dp))
        }
        Label(rule.routeTitle, if (small) 14 else 16, bold = true)
        Spacer(GlanceModifier.defaultWeight())
        if (live && row != null) {
            val model = BusStateEvaluator.restore(row, rule.walkMinutes)
            val failed = row.consecutiveFailures > 0
            val loading = row.lastSuccessEpochMs == 0L
            val first = if (loading) {
                if (failed) "查询失败" else "正在查询…"
            } else model.first.timeText
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Label(first, if (small || first.length > 6) 17 else 23,
                    if (model.firstMissed || failed) muted else white, true)
                if (!loading) Label("  ${model.first.details}" +
                    if (model.firstMissed) "（可能赶不上）" else "", 12, muted, modifier = GlanceModifier.defaultWeight())
            }
            Spacer(GlanceModifier.defaultWeight())
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val advice = when {
                    failed -> if (view.active) "重试中" else "请重试"
                    model.pendingDeparture != null -> "等下一班"
                    model.advice.isNotBlank() -> model.advice
                    else -> ""
                }
                if (advice.isNotEmpty()) Label(advice, 12, if (model.urgent || failed) urgent else blue,
                    true, GlanceModifier.background(if (model.urgent || failed) Color(0xFF562831) else Color(0xFF1E3971))
                        .cornerRadius(12.dp).padding(horizontal = 6.dp, vertical = 3.dp))
                if (!loading) Label("  下班 ${if (narrow && model.second.status == BusArrivalStatus.APPROACHING) model.second.timeText else model.secondLine}",
                    12, if (model.focusSecond) mint else white, modifier = GlanceModifier.defaultWeight())
                if (!loading && small) Label(clockText(row.lastSuccessEpochMs), 11, muted)
            }
            if (!small && !loading) Label("${clockText(row.lastSuccessEpochMs)} 更新", 11, muted)
        } else {
            Label(if (!view.foregroundEnabled) "前台服务已关闭" else if (view.next == null) "暂无自动盯车安排" else "下次盯车 · ${nextText(view.next)}",
                if (small) 13 else 16, blue, true)
            Spacer(GlanceModifier.defaultWeight())
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Label(if (!view.foregroundEnabled) "自动盯车已暂停" else if (rule.isEnabled) "至 ${hhmm(rule.endTimeMinute)} · ${rule.dayLabel}" else "自动盯车已关闭",
                    12, muted, modifier = GlanceModifier.defaultWeight())
                Label(if (view.foregroundEnabled) "立即临时盯车" else "打开应用", 13, white, true, GlanceModifier.background(Color(0xFF2563EB))
                    .cornerRadius(18.dp).clickable(if (view.foregroundEnabled) actionRunCallback<StartFromWidget>(params)
                        else actionStartActivity<MainActivity>())
                    .padding(horizontal = 12.dp, vertical = if (small) 5.dp else 9.dp))
            }
        }
    }
}
