package com.suzhou.bussentinel.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import com.suzhou.bussentinel.domain.model.hhmm
import com.suzhou.bussentinel.ui.theme.Numerals
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private const val CYCLES = 1000

/** The stored index is the selected value, independent of how many adjacent rows fit.
 * When the device rotates only the labels of the visible rows move, never the selection. */
@Composable
private fun rememberWheel(value: Int, period: Int): LazyListState =
    rememberLazyListState(period * CYCLES + value)

private fun LazyListState.position(pitch: Int) =
    firstVisibleItemIndex + firstVisibleItemScrollOffset.toFloat() / pitch

@Composable
private fun Wheel(
    label: String, period: Int, list: LazyListState, half: Int, pitch: Int, modifier: Modifier
) {
    val slot = with(LocalDensity.current) { pitch.toDp() }
    val scope = rememberCoroutineScope()
    val feedback = LocalHapticFeedback.current
    val colors = MaterialTheme.colorScheme
    val center by remember(list, half, pitch) {
        derivedStateOf { list.position(pitch).roundToInt() }
    }
    fun go(index: Int) {
        val target = index.coerceIn(0, period * CYCLES * 2 - 2 * half - 1)
        scope.launch { list.animateScrollToItem(target) }
    }
    LaunchedEffect(list, half, pitch) {
        snapshotFlow { center }.drop(1).collect {
            if (list.isScrollInProgress) feedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }
    LazyColumn(
        modifier = modifier.fillMaxHeight().testTag("wheel-$label")
            .clearAndSetSemantics {
                contentDescription = label
                stateDescription = "${center % period}" + if (period == 24) " 时" else " 分"
                progressBarRangeInfo = ProgressBarRangeInfo((center % period).toFloat(), 0f..(period - 1f), period - 2)
                setProgress { value ->
                    go(center - (center % period) + value.roundToInt().coerceIn(0, period - 1))
                    true
                }
                customActions = listOf(
                    CustomAccessibilityAction("增加$label") { go(center + 1); true },
                    CustomAccessibilityAction("减少$label") { go(center - 1); true }
                )
            },
        state = list, flingBehavior = rememberSnapFlingBehavior(list)
    ) {
        items(period * CYCLES * 2) { index ->
            val value = index - half
            val selected = center == value
            Box(Modifier.fillMaxWidth().height(slot).clickable(
                interactionSource = null, indication = null
            ) { go(value) }, contentAlignment = Alignment.Center) {
                Text(((value + period) % period).toString().padStart(2, '0'),
                    modifier = Modifier.graphicsLayer {
                        val distance = abs(value - list.position(pitch))
                        val scale = (1f - .20f * distance.coerceAtMost(1f) -
                            .15f * (distance - 1f).coerceIn(0f, 1f))
                        scaleX = scale
                        scaleY = scale
                        alpha = (1f - distance * .34f).coerceIn(.16f, 1f)
                    },
                    style = Numerals.copy(fontSize = if (slot >= 46.dp) 32.sp else 26.sp,
                        lineHeight = if (slot >= 46.dp) 38.sp else 30.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium),
                    color = if (selected) colors.primary else colors.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}

@Composable
private fun TimeTab(title: String, time: Int, active: Boolean, modifier: Modifier, select: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val narrow = LocalConfiguration.current.screenWidthDp < 355
    val scale = density.fontScale.coerceAtMost(if (narrow) 1.12f else 1.28f)
    Surface(selected = active, onClick = select, modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        shadowElevation = if (active) 2.dp else 0.dp,
        color = if (active) colors.surface else colors.surfaceVariant,
        contentColor = if (active) colors.primary else colors.onSurfaceVariant) {
        CompositionLocalProvider(LocalDensity provides Density(density.density, scale)) {
            Row(Modifier.heightIn(min = if (LocalConfiguration.current.screenHeightDp < 370) 48.dp else 54.dp)
                .padding(horizontal = 4.dp), horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Spacer(Modifier.width(if (narrow) 5.dp else 8.dp))
                Text(hhmm(time), style = Numerals.copy(fontSize = if (narrow) 18.sp else 20.sp), maxLines = 1)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MonitorTimeSheet(
    start: Int, end: Int, initiallyEnd: Boolean, dismiss: () -> Unit,
    apply: (Int, Int) -> Unit
) {
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val colors = MaterialTheme.colorScheme
    val small = configuration.screenHeightDp < 590
    val short = configuration.screenHeightDp < 370
    val half = if (small) 1 else 2
    val slot = if (short) 38.dp else 48.dp
    val px = with(density) { slot.roundToPx() }
    var editingEnd by rememberSaveable { mutableStateOf(initiallyEnd) }
    val startHour = rememberWheel(start / 60, 24)
    val startMinute = rememberWheel(start % 60, 60)
    val endHour = rememberWheel(end / 60, 24)
    val endMinute = rememberWheel(end % 60, 60)
    val lists = listOf(startHour, startMinute, endHour, endMinute)
    fun time(hour: LazyListState, minute: LazyListState): Int =
        hour.position(px).roundToInt() % 24 * 60 + minute.position(px).roundToInt() % 60
    val from by remember(px) { derivedStateOf { time(startHour, startMinute) } }
    val until by remember(px) { derivedStateOf { time(endHour, endMinute) } }
    val duration = until - from
    val valid = duration in 1..180
    val description = when {
        duration <= 0 -> "结束时间须晚于开始时间"
        duration > 180 -> "单次最长 3 小时"
        else -> "共 $duration 分钟"
    }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    fun finish(commit: Boolean) {
        val a = from
        val b = until
        scope.launch {
            sheet.hide()
            if (commit && (b - a) in 1..180) apply(a, b) else dismiss()
        }
    }
    ModalBottomSheet(
        onDismissRequest = dismiss, sheetState = sheet, containerColor = colors.surface,
        modifier = Modifier.privateInOverview(),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = null,
    ) {
        val inset = if (configuration.screenWidthDp < 355) 14.dp else 22.dp
        Column(Modifier.fillMaxWidth().padding(horizontal = inset)
            .padding(top = if (small) 6.dp else 12.dp, bottom = if (small) 6.dp else 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            if (!small) {
                Box(Modifier.size(36.dp, 4.dp).background(colors.outlineVariant, RoundedCornerShape(4.dp)))
                Spacer(Modifier.height(18.dp))
            }
            if (!short) {
                fun Modifier.summary() = semantics { if (!valid) error(description) }
                val color = if (valid) colors.onSurfaceVariant else colors.error
                val heading = Modifier.semantics { heading() }
                if (configuration.screenWidthDp / density.fontScale < 265) {
                    Column(Modifier.fillMaxWidth()) {
                        Text("盯车时段", style = MaterialTheme.typography.titleLarge, modifier = heading)
                        Text(description, color = color, style = MaterialTheme.typography.bodySmall, modifier = Modifier.summary())
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("盯车时段", style = MaterialTheme.typography.titleLarge, modifier = heading)
                        Text(description, color = color, style = MaterialTheme.typography.bodySmall, modifier = Modifier.summary())
                    }
                }
                Spacer(Modifier.height(if (small) 6.dp else 18.dp))
            }
            Row(Modifier.fillMaxWidth().background(colors.surfaceVariant, RoundedCornerShape(18.dp)).padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TimeTab("开始", from, !editingEnd, Modifier.weight(1f)) { editingEnd = false }
                TimeTab("结束", until, editingEnd, Modifier.weight(1f)) { editingEnd = true }
            }
            Spacer(Modifier.height(if (small) 2.dp else 14.dp))
            Box(Modifier.fillMaxWidth().height(with(density) { (px * (2 * half + 1)).toDp() }),
                contentAlignment = Alignment.Center) {
                Box(Modifier.fillMaxWidth().height(slot).background(colors.primaryContainer,
                    RoundedCornerShape(14.dp)))
                val wheelDensity = Density(density.density, density.fontScale.coerceAtMost(1.18f))
                CompositionLocalProvider(LocalDensity provides wheelDensity) {
                    key(editingEnd) {
                        Row(Modifier.fillMaxWidth(.84f), verticalAlignment = Alignment.CenterVertically) {
                            Wheel("小时", 24, if (editingEnd) endHour else startHour, half, px, Modifier.weight(1f))
                            Column(Modifier.width(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                repeat(2) {
                                    Box(Modifier.size(4.dp).background(colors.primary, RoundedCornerShape(4.dp)))
                                }
                            }
                            Wheel("分钟", 60, if (editingEnd) endMinute else startMinute, half, px, Modifier.weight(1f))
                        }
                    }
                }
            }
            if (short) {
                Text(description, color = if (valid) colors.onSurfaceVariant else colors.error,
                    style = MaterialTheme.typography.bodySmall, maxLines = 1,
                    modifier = Modifier.semantics { if (!valid) error(description) })
            }
            Spacer(Modifier.height(if (small) 2.dp else 16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilledTonalButton(onClick = { finish(false) }, modifier = Modifier.weight(1f).heightIn(min = 50.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(containerColor = colors.surfaceVariant,
                        contentColor = colors.onSurface), shape = RoundedCornerShape(16.dp)) {
                    Text("取消", fontSize = 16.sp)
                }
                Button(onClick = { finish(true) }, enabled = valid && lists.none { it.isScrollInProgress },
                    modifier = Modifier.weight(1f).heightIn(min = 50.dp), shape = RoundedCornerShape(16.dp)) {
                    Text("确定", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
