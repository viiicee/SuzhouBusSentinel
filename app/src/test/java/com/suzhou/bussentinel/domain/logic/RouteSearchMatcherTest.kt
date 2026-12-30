package com.suzhou.bussentinel.domain.logic

import com.suzhou.bussentinel.data.api.RouteSummaryDto
import org.junit.Assert.*
import org.junit.Test

class RouteSearchMatcherTest {
    private val sample = listOf(
        RouteSummaryDto("seg-89-a", "000089", "89", "星海广场首末站", "龙道浜②"),
        RouteSummaryDto("seg-890-a", "000890", "890", "东环", "西环"),
        RouteSummaryDto("seg-189-a", "000189", "189", "园区", "姑苏"),
        RouteSummaryDto("seg-k2-a", "000902", "快线2号", "火车站", "独墅湖高教区"),
    )

    @Test
    fun ranksExactMatchAheadOfPrefixAndContains() {
        val results = RouteSearchMatcher.filter(sample, "89路")
        assertEquals(listOf("89", "890", "189"), results.map { it.routeName })
    }

    @Test
    fun matchesChinesePrefixAndDestination() {
        val byPrefix = RouteSearchMatcher.filter(sample, "快线2")
        assertEquals(listOf("快线2号"), byPrefix.map { it.routeName })

        val byEnd = RouteSearchMatcher.filter(sample, "独墅湖")
        assertEquals(listOf("快线2号"), byEnd.map { it.routeName })
    }

    @Test
    fun blankQueryReturnsEmpty() {
        assertTrue(RouteSearchMatcher.filter(sample, "   ").isEmpty())
    }
}
