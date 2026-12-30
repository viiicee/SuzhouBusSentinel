package com.suzhou.bussentinel.domain.logic

import com.suzhou.bussentinel.data.api.RouteSummaryDto

/**
 * Ranks Suzhou bus routes by query relevance (exact route number > prefix > contains > endpoint),
 * normalizing optional "路" suffix and whitespace.
 */
object RouteSearchMatcher {
    fun filter(routes: List<RouteSummaryDto>, query: String, limit: Int = 40): List<RouteSummaryDto> {
        val raw = query.trim()
        if (raw.isEmpty()) return emptyList()
        val normalized = raw.removeSuffix("路").trim().lowercase()
        if (normalized.isEmpty()) return emptyList()

        return routes.mapNotNull { route ->
            val rNorm = route.normalizedName
            val rLabel = route.label.lowercase()
            val score = when {
                rNorm == normalized || rLabel == raw.lowercase() -> 0
                rNorm.startsWith(normalized) -> 1
                rNorm.contains(normalized) || rLabel.contains(normalized) -> 2
                route.startStation.contains(raw, ignoreCase = true) ||
                    route.endStation.contains(raw, ignoreCase = true) -> 3
                else -> return@mapNotNull null
            }
            score to route
        }.sortedWith(
            compareBy<Pair<Int, RouteSummaryDto>> { it.first }
                .thenBy { it.second.normalizedName.length }
                .thenBy { it.second.normalizedName }
                .thenBy { it.second.endStation }
        ).take(limit).map { it.second }
    }
}
