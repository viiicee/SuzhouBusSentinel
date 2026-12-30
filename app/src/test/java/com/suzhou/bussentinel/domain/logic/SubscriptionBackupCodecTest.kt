package com.suzhou.bussentinel.domain.logic

import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.domain.model.ReminderMode
import org.junit.Assert.*
import org.junit.Test

class SubscriptionBackupCodecTest {
    @Test
    fun roundTripsSubscriptionsAndBackupRoutes() {
        val rule = SubscriptionEntity(
            id = 7L,
            name = "89路 · 上班",
            stationId = "st-1",
            stationName = "星海广场",
            routeId = "000089",
            routeName = "89路",
            segmentId = "seg-89",
            endStation = "龙道浜②",
            startTimeMinute = 470,
            endTimeMinute = 510,
            walkMinutes = 6,
            reminderMode = ReminderMode.VIBRATE,
            nameFollowsTime = true,
        )
        val backups = mapOf(7L to listOf(BackupRouteRef("000142", "142路", "seg-142", "龙道浜")))

        val json = SubscriptionBackupCodec.encode(listOf(rule), backups, exportedAtEpochMs = 123456L)
        val decoded = SubscriptionBackupCodec.decode(json)

        assertEquals(1, decoded.items.size)
        val (restoredRule, restoredBackups) = decoded.items.single()
        assertEquals(0L, restoredRule.id)
        assertEquals("89路 · 上班", restoredRule.name)
        assertEquals("st-1", restoredRule.stationId)
        assertEquals(ReminderMode.VIBRATE, restoredRule.reminderMode)
        assertEquals(1, restoredBackups.size)
        assertEquals("seg-142", restoredBackups.single().segmentId)
        assertEquals(SubscriptionBackupCodec.duplicateKey(rule), SubscriptionBackupCodec.duplicateKey(restoredRule))
    }

    @Test
    fun backupRoutesMapRoundTripHandlesBlankAndValidJson() {
        assertTrue(SubscriptionBackupCodec.decodeBackupRoutesMap("").isEmpty())
        val map = mapOf(42L to listOf(BackupRouteRef("r1", "1路", "s1", "火车站")))
        val encoded = SubscriptionBackupCodec.encodeBackupRoutesMap(map)
        assertEquals(map, SubscriptionBackupCodec.decodeBackupRoutesMap(encoded))
    }
}
