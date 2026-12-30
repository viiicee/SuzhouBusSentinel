package com.suzhou.bussentinel.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.suzhou.bussentinel.data.api.RouteDto
import com.suzhou.bussentinel.domain.logic.BusStateEvaluator
import com.suzhou.bussentinel.domain.model.*
import com.suzhou.bussentinel.ui.theme.Numerals
import java.time.LocalTime

@Composable
internal fun LiveRouteCard(
    route: RouteDto,
    time: LocalTime,
    stale: Boolean,
    openMap: () -> Unit,
    subscribe: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val bus = remember(route, time) { BusStateEvaluator.evaluate(route, 0, time) }
    SurfaceCard(Modifier.testTag("board-route")) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val label = if (route.endStation.isBlank()) route.label else compactRouteName(route.label)
            Text(label, Modifier.widthIn(max = 130.dp), style = MaterialTheme.typography.titleLarge,
                color = colors.primary)
            Spacer(Modifier.width(12.dp))
            Text(if (route.endStation.isBlank()) "终点待确认" else "往 ${route.endStation}",
                Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        }
        HorizontalDivider(Modifier.padding(vertical = 12.dp), color = colors.outlineVariant)
        ArrivalRow("最近", bus.first, bus.first.full, highlight = !stale)
        Spacer(Modifier.height(8.dp))
        // A single departure supplied for both slots must never appear as two vehicles.
        if (bus.second.status != bus.first.status || bus.first.effectiveMinutes != null ||
            bus.secondFull != bus.first.full) {
            ArrivalRow("下一班", bus.second, bus.secondFull, highlight = false)
        }
        val hours = listOfNotNull(route.startTime?.takeIf { it.isNotBlank() }?.let { "首班 $it" },
            route.endTime?.takeIf { it.isNotBlank() }?.let { "末班 $it" }).joinToString("  ")
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Hint(hours, Modifier.weight(1f))
            if (route.segmentId.isNotBlank() && route.routeId.isNotBlank()) {
                TextButton(openMap, contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Icon(Icons.Default.Place, null, Modifier.size(17.dp))
                    Text("地图", fontSize = 14.sp)
                }
                TextButton(subscribe, contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Icon(Icons.Default.Add, null, Modifier.size(17.dp))
                    Text("添加订阅", fontSize = 14.sp)
                }
            }
        }
    }
}

@Composable
private fun ArrivalRow(label: String, bus: BusArrival, fallback: String, highlight: Boolean) {
    val colors = MaterialTheme.colorScheme
    val live = bus.effectiveMinutes != null
    val status = when {
        !live -> fallback
        bus.status == BusArrivalStatus.APPROACHING && (bus.minutes == null || bus.minutes < 0) -> "时间待定"
        else -> bus.timeText
    }
    val details = if (!live) "" else listOfNotNull(
        bus.stations?.takeIf { it > 0 }?.let { "${it}站" },
        bus.distanceMeters?.takeIf { it > 0 }?.let { if (it < 1000) "${it}米" else bus.distanceText }
    ).joinToString(" · ")
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Hint(label, Modifier.widthIn(min = 53.dp).padding(end = 6.dp))
        Text(status, Modifier.weight(1f),
            color = when {
                !highlight || !live -> colors.onSurfaceVariant
                bus.effectiveMinutes == 0 -> colors.secondary
                else -> colors.onSurface
            },
            style = if (live && highlight) Numerals.copy(fontSize = 20.sp) else MaterialTheme.typography.titleSmall)
        if (details.isNotBlank()) Hint(details, Modifier.padding(start = 8.dp))
    }
}
