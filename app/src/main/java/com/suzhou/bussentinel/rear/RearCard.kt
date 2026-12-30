package com.suzhou.bussentinel.rear

import android.graphics.Typeface
import android.util.TypedValue
import android.widget.TextClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import com.suzhou.bussentinel.R
import com.suzhou.bussentinel.domain.logic.BusStateEvaluator
import com.suzhou.bussentinel.domain.model.*
import kotlinx.coroutines.delay

private val ice = Color(0xFF9DC4FF)
private val mint = Color(0xFF46E6B6)
private val coral = Color(0xFFFF8080)

@Composable
private fun PanelLabel(
    text: String, size: TextUnit, color: Color = Color.White,
    bold: FontWeight = FontWeight.Medium, modifier: Modifier = Modifier
) {
    Text(text, modifier, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis,
        style = TextStyle(fontSize = size, fontWeight = bold, fontFeatureSettings = "tnum"))
}

/** TextClock follows the device clock and time zone even if the bus feed is idle.
 * Both 12 h and 24 h system settings use the same unambiguous format as departure times.
 * The platform starts and stops updates with the visibility of this view. */
@Composable
private fun CurrentTime(unit: Dp) {
    val px = with(LocalDensity.current) { (unit * 24f).toPx() }
    Icon(painterResource(R.drawable.ic_rear_time), "当前时间", Modifier.size(unit * 18f), tint = ice)
    Spacer(Modifier.width(unit * 5f))
    AndroidView(
        factory = { context ->
            TextClock(context).apply {
                id = R.id.rearClock
                format12Hour = "HH:mm"
                format24Hour = "HH:mm"
                setTextColor(android.graphics.Color.WHITE)
                includeFontPadding = false
                typeface = Typeface.DEFAULT_BOLD
                fontFeatureSettings = "tnum"
                setSingleLine()
            }
        },
        update = { clock ->
            if (clock.textSize != px) clock.setTextSize(TypedValue.COMPLEX_UNIT_PX, px)
        }
    )
}

/** Physical proportions are shared by the preview and the real internal panel. */
@Composable
fun RearCard(
    data: RearContents, modifier: Modifier = Modifier,
    onRefresh: (() -> Unit)? = null, onStop: (() -> Unit)? = null
) {
    val (rule, row, prefs, preview) = data
    val model = BusStateEvaluator.restore(row, rule.walkMinutes)
    val bus = model.focused
    val retry = row.consecutiveFailures > 0
    val loading = row.lastSuccessEpochMs == 0L
    var actions by remember { mutableStateOf(false) }
    LaunchedEffect(actions) { if (actions) { delay(8_000L); actions = false } }
    val controls = if (onStop == null) Modifier else Modifier.clickable(
        onClickLabel = if (actions) "显示到站时间" else "显示盯车操作"
    ) { actions = !actions }
    BoxWithConstraints(modifier.fillMaxSize().background(Color.Black).then(controls)) {
        val reserved = maxWidth * (prefs.cameraPercent / 100f)
        val inset = maxWidth * .036f
        val available = maxWidth - reserved - inset * 2
        val unit = minOf(available / 206f, maxHeight / 184f)
        val density = LocalDensity.current
        fun font(n: Float): TextUnit = with(density) { (unit * n).toSp() }
        val side = if (prefs.cameraOnRight) Alignment.CenterStart else Alignment.CenterEnd
        Column(
            Modifier.align(side).padding(horizontal = inset).width(available).fillMaxHeight(.91f)
                .semantics(mergeDescendants = !actions) { },
            verticalArrangement = Arrangement.SpaceEvenly
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                CurrentTime(unit)
                Spacer(Modifier.weight(1f))
                val status = when {
                    preview -> "预览"
                    retry -> "重试中"
                    loading -> "查询中"
                    else -> "盯车中"
                }
                val statusColor = when {
                    preview || (loading && !retry) -> ice
                    retry -> coral
                    else -> mint
                }
                Box(Modifier.size(unit * 6f).background(statusColor, CircleShape))
                Spacer(Modifier.width(unit * 5f))
                PanelLabel(status, font(13f), statusColor, FontWeight.SemiBold)
            }
            PanelLabel("${rule.shortRoute} · ${rule.stationName}", font(16f), ice, FontWeight.SemiBold)
            if (actions) {
                PanelLabel("最近  ${model.first.brief}", font(17f), if (model.firstMissed) Color.Gray else Color.White)
                PanelLabel("下一班  ${model.secondLine}", font(16f), ice)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(unit * 8f)) {
                    if (!preview && onRefresh != null) {
                        Box(Modifier.weight(1f).height(unit * 44f)
                            .background(Color(0xFF1D355C), RoundedCornerShape(50))
                            .clickable { onRefresh(); actions = false }, Alignment.Center) {
                            PanelLabel("刷新", font(16f))
                        }
                    }
                    Box(Modifier.weight(1f).height(unit * 44f)
                        .background(Color(0xFF0C503E), RoundedCornerShape(50))
                        .clickable { onStop?.invoke() }, Alignment.Center) {
                        PanelLabel(if (preview) "退出预览" else if (row.isTemporaryMode) "结束临时" else "已上车", font(16f), mint)
                    }
                }
            } else {
                val departure = if (loading) null else model.pendingDeparture
                    ?: bus.leaveTime?.takeIf { bus.status == BusArrivalStatus.WAITING_DEPARTURE && it.isNotBlank() }
                val arrival = when {
                    loading && retry -> "重试中"
                    loading -> "查询中"
                    departure != null -> departure
                    else -> bus.timeText
                }
                val heroSize = when {
                    arrival.length > 9 -> 16f
                    arrival.length > 6 -> 23f
                    departure != null && arrival.length == 5 -> 40f
                    arrival.length > 4 -> 32f
                    else -> 44f
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PanelLabel(arrival, font(heroSize), if (retry) Color.LightGray else Color.White,
                        FontWeight.Bold, Modifier.weight(1f, fill = false))
                    if (departure != null || bus.status == BusArrivalStatus.APPROACHING) {
                        Spacer(Modifier.width(unit * 8f))
                        PanelLabel(if (departure != null) "待发" else "${bus.stations}站", font(18f), ice)
                    }
                }
                val advice = when {
                    retry && loading -> "网络异常，正在重试"
                    retry -> "上次更新 ${clockText(row.lastSuccessEpochMs)}"
                    model.pendingDeparture != null -> "下一班从起点发车"
                    model.advice.isNotBlank() -> (if (model.focusSecond) "下一班 · " else "") + model.advice
                    rule.endStation.isNotBlank() -> "往 ${rule.endStation}"
                    else -> "盯车中"
                }
                PanelLabel(advice, font(17f), if (model.urgent || retry) coral else mint, FontWeight.Bold)
                val detail = if (model.focusSecond || model.pendingDeparture != null) "最近 ${model.first.timeText} · 可能赶不上"
                    else "下一班 ${model.secondLine}"
                PanelLabel(if (loading) "正在获取车况" else detail, font(14f), Color(0xFFB4C4DB))
            }
        }
    }
}
