package com.suzhou.bussentinel.domain.logic

import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.domain.model.ReminderMode
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class BackupRouteRef(
    val routeId: String,
    val routeName: String,
    val segmentId: String,
    val endStation: String = "",
)

@Serializable
data class DefaultAlightingTarget(
    val stationId: String,
    val stationName: String,
    val stationSort: Int,
    val leadStations: Int = 1,
)

@Serializable
data class SubscriptionBackupItem(
    val name: String,
    val stationId: String,
    val stationName: String,
    val stationRoadHint: String = "",
    val stationLat: Double? = null,
    val stationLng: Double? = null,
    val routeId: String,
    val routeName: String,
    val segmentId: String,
    val endStation: String = "",
    val startTimeMinute: Int = 470,
    val endTimeMinute: Int = 510,
    val repeatDaysBitmask: Int = 0b0011111,
    val skipCnHolidays: Boolean = true,
    val walkMinutes: Int = 5,
    val alertType: String = "BY_MINUTES",
    val alertThreshold: Int = 8,
    val enableFloatingPill: Boolean = true,
    val isEnabled: Boolean = true,
    val departureReminder: Boolean = true,
    val reminderMode: String = ReminderMode.BOTH.name,
    val nameFollowsTime: Boolean = false,
    val backupRoutes: List<BackupRouteRef> = emptyList(),
    val defaultAlighting: DefaultAlightingTarget? = null,
)

@Serializable
data class SubscriptionBackupBundle(
    val version: Int = 1,
    val exportedAtEpochMs: Long = 0L,
    val subscriptions: List<SubscriptionBackupItem> = emptyList(),
)

data class DecodedBackupEntry(
    val rule: SubscriptionEntity,
    val backupRoutes: List<BackupRouteRef>,
    val defaultAlighting: DefaultAlightingTarget? = null,
)

data class DecodedBackup(
    val items: List<DecodedBackupEntry>,
)

object SubscriptionBackupCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        prettyPrint = true
        encodeDefaults = true
    }

    fun encode(
        rules: List<SubscriptionEntity>,
        backupRoutesByRuleId: Map<Long, List<BackupRouteRef>> = emptyMap(),
        alightingByRuleId: Map<Long, DefaultAlightingTarget> = emptyMap(),
        exportedAtEpochMs: Long = System.currentTimeMillis(),
    ): String {
        val items = rules.map { r ->
            SubscriptionBackupItem(
                name = r.name,
                stationId = r.stationId,
                stationName = r.stationName,
                stationRoadHint = r.stationRoadHint,
                stationLat = r.stationLat,
                stationLng = r.stationLng,
                routeId = r.routeId,
                routeName = r.routeName,
                segmentId = r.segmentId,
                endStation = r.endStation,
                startTimeMinute = r.startTimeMinute,
                endTimeMinute = r.endTimeMinute,
                repeatDaysBitmask = r.repeatDaysBitmask,
                skipCnHolidays = r.skipCnHolidays,
                walkMinutes = r.walkMinutes,
                alertType = r.alertType,
                alertThreshold = r.alertThreshold,
                enableFloatingPill = r.enableFloatingPill,
                isEnabled = r.isEnabled,
                departureReminder = r.departureReminder,
                reminderMode = r.reminderMode.name,
                nameFollowsTime = r.nameFollowsTime,
                backupRoutes = backupRoutesByRuleId[r.id].orEmpty(),
                defaultAlighting = alightingByRuleId[r.id],
            )
        }
        return json.encodeToString(
            SubscriptionBackupBundle(
                version = 1,
                exportedAtEpochMs = exportedAtEpochMs,
                subscriptions = items,
            )
        )
    }

    fun decode(raw: String): DecodedBackup {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        val cleaned = if (start >= 0 && end > start) raw.substring(start, end + 1) else raw.trim()
        val bundle = json.decodeFromString<SubscriptionBackupBundle>(cleaned)
        val pairs = bundle.subscriptions.mapNotNull { item ->
            if (item.stationId.isBlank() || item.routeId.isBlank() || item.segmentId.isBlank()) return@mapNotNull null
            val mode = ReminderMode.entries.firstOrNull { it.name == item.reminderMode } ?: ReminderMode.BOTH
            val entity = SubscriptionEntity(
                id = 0L,
                name = item.name.trim().ifBlank { "通勤" },
                stationId = item.stationId.trim(),
                stationName = item.stationName.trim(),
                stationRoadHint = item.stationRoadHint.trim(),
                stationLat = item.stationLat,
                stationLng = item.stationLng,
                routeId = item.routeId.trim(),
                routeName = item.routeName.trim(),
                segmentId = item.segmentId.trim(),
                endStation = item.endStation.trim(),
                startTimeMinute = item.startTimeMinute.coerceIn(0, 1438),
                endTimeMinute = item.endTimeMinute.coerceIn(1, 1439),
                repeatDaysBitmask = item.repeatDaysBitmask and 0x7F,
                skipCnHolidays = item.skipCnHolidays,
                walkMinutes = item.walkMinutes.coerceIn(0, 30),
                alertType = item.alertType.takeIf { it in setOf("OFF", "BY_MINUTES", "BY_STATIONS") } ?: "BY_MINUTES",
                alertThreshold = item.alertThreshold.coerceIn(1, 30),
                enableFloatingPill = item.enableFloatingPill,
                isEnabled = item.isEnabled,
                departureReminder = item.departureReminder,
                reminderMode = mode,
                nameFollowsTime = item.nameFollowsTime,
            )
            val alighting = item.defaultAlighting?.takeIf {
                it.stationId.isNotBlank() && it.stationName.isNotBlank() && it.stationSort > 0
            }
            DecodedBackupEntry(
                rule = entity,
                backupRoutes = item.backupRoutes.filter { it.routeId.isNotBlank() && it.segmentId.isNotBlank() }.take(2),
                defaultAlighting = alighting,
            )
        }
        return DecodedBackup(pairs)
    }

    /** Signature used to skip exact duplicate subscriptions during import. */
    fun duplicateKey(rule: SubscriptionEntity): String =
        "${rule.stationId}|${rule.segmentId}|${rule.startTimeMinute}|${rule.endTimeMinute}|${rule.repeatDaysBitmask}"

    fun encodeBackupRoutesMap(map: Map<Long, List<BackupRouteRef>>): String =
        json.encodeToString(map.mapKeys { it.key.toString() })

    fun decodeBackupRoutesMap(raw: String): Map<Long, List<BackupRouteRef>> {
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, List<BackupRouteRef>>>(raw)
                .mapNotNull { (k, v) -> k.toLongOrNull()?.let { it to v } }
                .toMap()
        }.getOrDefault(emptyMap())
    }

    fun encodeAlightingMap(map: Map<Long, DefaultAlightingTarget>): String =
        json.encodeToString(map.mapKeys { it.key.toString() })

    fun decodeAlightingMap(raw: String): Map<Long, DefaultAlightingTarget> {
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, DefaultAlightingTarget>>(raw)
                .mapNotNull { (k, v) -> k.toLongOrNull()?.let { it to v } }
                .toMap()
        }.getOrDefault(emptyMap())
    }
}
