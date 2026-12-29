package com.suzhou.bussentinel.domain.logic

import com.suzhou.bussentinel.data.local.SubscriptionEntity

object SubscriptionRules {
    fun validate(rule: SubscriptionEntity, others: Collection<SubscriptionEntity>): String? = with(rule) {
        val title = name.trim()
        when {
            title.codePointCount(0, title.length) !in 1..16 -> "名称需为 1 至 16 个字符"
            stationId.isBlank() || stationName.isBlank() -> "请选择上车站点"
            routeId.isBlank() || routeName.isBlank() || segmentId.isBlank() -> "请选择线路和行驶方向"
            startTimeMinute !in 0..1439 || endTimeMinute !in 0..1439 -> "时间需在当天 00:00 至 23:59 之间"
            endTimeMinute <= startTimeMinute -> "结束时间须晚于开始时间，暂不支持跨午夜"
            endTimeMinute - startTimeMinute > 180 -> "单次盯车最长 3 小时"
            repeatDaysBitmask !in 1..127 -> "请至少选择一天"
            walkMinutes !in 0..30 -> "步行时间应为 0 至 30 分钟"
            alertType == "BY_MINUTES" && alertThreshold !in 1..30 -> "分钟提醒范围为 1 至 30 分钟"
            alertType == "BY_STATIONS" && alertThreshold !in 1..10 -> "站数提醒范围为 1 至 10 站"
            alertType !in setOf("BY_STATIONS", "BY_MINUTES", "OFF") -> "提醒类型无效"
            !isEnabled -> null
            else -> others.firstOrNull {
                it.id != id && it.isEnabled && it.repeatDaysBitmask and repeatDaysBitmask != 0 &&
                    it.startTimeMinute < endTimeMinute && it.endTimeMinute > startTimeMinute
            }?.let { "与「${it.name}」的时间段重叠，请调整时间或关闭其中一条" }
        }
    }
}
