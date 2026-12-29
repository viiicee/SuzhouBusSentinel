package com.suzhou.bussentinel.overlay

import com.suzhou.bussentinel.data.local.RuntimeSnapshotEntity
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.domain.logic.BusStateEvaluator
import com.suzhou.bussentinel.domain.model.BusArrivalStatus.*
import com.suzhou.bussentinel.domain.model.BusViewState
import com.suzhou.bussentinel.domain.model.shortRoute

/** One presentation for the camera, movable pill and HyperOS notification extension. */
data class IslandContent(
    val route: String, val eta: String, val accent: String, val urgent: Boolean,
    val title: String, val description: String, val compact: String, val live: Boolean
) {
    companion object {
        fun create(
            rule: SubscriptionEntity, row: RuntimeSnapshotEntity,
            model: BusViewState = BusStateEvaluator.restore(row, rule.walkMinutes)
        ): IslandContent {
            // The feed rotates slot one after the stop. Walking advice can suggest
            // slot two, but must never replace an approaching or stopped vehicle.
            val bus = model.first
            val unavailable = row.consecutiveFailures > 0
            val fresh = row.lastSuccessEpochMs > 0 && !unavailable
            val urgent = fresh && !model.firstMissed && model.urgent
            val time = when {
                unavailable -> "重试中"
                !fresh -> "查询中"
                bus.status == WAITING_DEPARTURE -> bus.leaveTime?.ifBlank { null } ?: "待发"
                bus.status == NOT_STARTED -> "未发车"
                bus.status == ENDED -> "已停运"
                bus.status == NO_DATA -> "暂无信息"
                bus.status == AT_STATION -> "已进站"
                bus.status == ARRIVING_SOON -> "快进站"
                else -> bus.timeText
            }
            val eta = when {
                urgent -> "${bus.timeText} 出门"
                fresh && bus.status == WAITING_DEPARTURE && time.length >= 5 && time[2] == ':' -> time.take(5)
                else -> time
            }
            val compact = when {
                !fresh -> time
                urgent -> "${bus.timeText} · 立即出门!"
                bus.status == WAITING_DEPARTURE && !bus.leaveTime.isNullOrBlank() -> "待发 $eta"
                else -> bus.brief
            }
            val color = when {
                !fresh -> "#B1BCCB"
                urgent -> "#FF7E70"
                bus.status == AT_STATION || bus.status == ARRIVING_SOON -> "#44E9BC"
                else -> "#77C2FF"
            }
            val route = rule.shortRoute
            val title = if (!fresh) "$route · $time" else "$route · ${bus.brief}"
            val note = if (model.firstMissed) "可能赶不上" else model.advice
            val details = if (!fresh) rule.stationName else
                listOf(rule.stationName, note, "下一班 ${model.secondLine}").filter(String::isNotBlank).joinToString(" · ")
            return IslandContent(route, eta, color, urgent, title, details, compact, fresh && bus.effectiveMinutes != null)
        }
    }
}
