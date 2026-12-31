package com.suzhou.bussentinel.domain.logic

import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.domain.model.ReminderMode
import org.junit.Assert.*
import org.junit.Test

class SubscriptionBackupCodecTest {
    @Test
    fun roundTripsSubscriptionsBackupRoutesAndDefaultAlighting() {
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
        val alighting = mapOf(7L to DefaultAlightingTarget("st-12", "苏州中心北", 12, 2))

        val json = SubscriptionBackupCodec.encode(listOf(rule), backups, alighting, exportedAtEpochMs = 123456L)
        val decoded = SubscriptionBackupCodec.decode(json)

        assertEquals(1, decoded.items.size)
        val entry = decoded.items.single()
        assertEquals(0L, entry.rule.id)
        assertEquals("89路 · 上班", entry.rule.name)
        assertEquals("st-1", entry.rule.stationId)
        assertEquals(ReminderMode.VIBRATE, entry.rule.reminderMode)
        assertEquals(1, entry.backupRoutes.size)
        assertEquals("seg-142", entry.backupRoutes.single().segmentId)
        assertEquals(DefaultAlightingTarget("st-12", "苏州中心北", 12, 2), entry.defaultAlighting)
        assertEquals(SubscriptionBackupCodec.duplicateKey(rule), SubscriptionBackupCodec.duplicateKey(entry.rule))
    }

    @Test
    fun backupAndAlightingMapsRoundTripCleanly() {
        assertTrue(SubscriptionBackupCodec.decodeBackupRoutesMap("").isEmpty())
        assertTrue(SubscriptionBackupCodec.decodeAlightingMap("").isEmpty())
        val map = mapOf(42L to listOf(BackupRouteRef("r1", "1路", "s1", "火车站")))
        assertEquals(map, SubscriptionBackupCodec.decodeBackupRoutesMap(SubscriptionBackupCodec.encodeBackupRoutesMap(map)))
        val alightMap = mapOf(42L to DefaultAlightingTarget("st-9", "东门", 9, 1))
        assertEquals(alightMap, SubscriptionBackupCodec.decodeAlightingMap(SubscriptionBackupCodec.encodeAlightingMap(alightMap)))
    }

    @Test
    fun decodesBackupJsonWrappedInChatMessageText() {
        val rule = SubscriptionEntity(
            name = "89路 · 上班",
            stationId = "st-1",
            stationName = "星海广场",
            routeId = "000089",
            routeName = "89路",
            segmentId = "seg-89",
        )
        val rawJson = SubscriptionBackupCodec.encode(listOf(rule))
        val pastedFromChat = "这是我导出的公交订阅备份：\n$rawJson\n（换机后复制粘贴即可）"
        val decoded = SubscriptionBackupCodec.decode(pastedFromChat)
        assertEquals(1, decoded.items.size)
        assertEquals("89路 · 上班", decoded.items.single().rule.name)
    }
}
