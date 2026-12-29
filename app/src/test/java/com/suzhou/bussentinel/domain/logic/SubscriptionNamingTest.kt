package com.suzhou.bussentinel.domain.logic

import com.suzhou.bussentinel.data.local.SubscriptionEntity
import org.junit.Assert.*
import org.junit.Test

class SubscriptionNamingTest {
    private val morning = SubscriptionEntity().withAutomaticName(true)

    @Test fun coversEveryMinuteAndUsesStartInsteadOfEndOrCurrentTime() {
        val expected = listOf(0..299 to "夜间出行", 300..659 to "上班", 660..839 to "午间出行",
            840..959 to "下午出行", 960..1379 to "下班", 1380..1439 to "夜间出行")
        for ((range, title) in expected) {
            for (minute in range) assertEquals("minute $minute", title, suggestedName(minute))
        }
        assertEquals("上班", morning.withMonitoringWindow(655, 700).name)
        assertEquals("下午出行", morning.withMonitoringWindow(955, 1010).name)
    }

    @Test fun defaultMorningAndEveningAreDerivedFromSelectedWindow() {
        assertEquals("上班", morning.name)
        val pm = morning.withMonitoringWindow(17 * 60 + 50, 18 * 60 + 30)
        assertEquals("下班", pm.name)
        assertTrue(pm.nameFollowsTime)
        assertEquals("上班", pm.withMonitoringWindow(420, 460).name)
    }

    @Test fun typedTitleSurvivesStationAndTimeChangesUntilExplicitlyReenabled() {
        val typed = morning.withTypedName("接孩子").copy(stationName = "星海广场")
        assertFalse(typed.nameFollowsTime)
        val pm = typed.copy(id = 17).withMonitoringWindow(1000, 1050)
        assertEquals("接孩子", pm.name)
        assertEquals("下班", pm.withAutomaticName(true).name)
        assertEquals(pm.copy(nameFollowsTime = true, name = "下班"), pm.withAutomaticName(true))
    }

    @Test fun handTypedSuggestionIsStillManualEvenAfterReload() {
        val manuallyTyped = morning.withTypedName("").withTypedName("上班")
        assertFalse(manuallyTyped.nameFollowsTime)
        assertEquals("上班", manuallyTyped.copy(id = 1).withMonitoringWindow(1050, 1100).name)
        assertEquals("上班", morning.withAutomaticName(false).withMonitoringWindow(1050, 1100).name)
        assertEquals("早高峰上班", SubscriptionEntity(id = 3, name = "早高峰上班")
            .withMonitoringWindow(1050, 1100).name)
    }

    @Test fun respectsNameLengthAllowsDeletingAndDoesNotChangeModeOnNoOp() {
        assertSame(morning, morning.withTypedName("上班"))
        assertSame(morning, morning.withTypedName("车".repeat(17)))
        val icon = "🚍".repeat(16)
        val named = morning.withTypedName(icon)
        assertEquals(icon, named.name)
        assertSame(named, named.withTypedName(icon + "1"))
        val blank = morning.withTypedName("")
        assertEquals("", blank.name)
        assertEquals("名称需为 1 至 16 个字符", SubscriptionRules.validate(blank, emptyList()))
        assertEquals("上班", blank.withAutomaticName(true).name)
    }
}
