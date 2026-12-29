package com.suzhou.bussentinel.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import com.suzhou.bussentinel.domain.model.ReminderMode
import androidx.room.PrimaryKey

@Entity(tableName = "bus_subscriptions")
data class SubscriptionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String = "上班",
    val stationId: String = "",
    val stationName: String = "",
    val stationRoadHint: String = "",
    val stationLat: Double? = null,
    val stationLng: Double? = null,
    val routeId: String = "",
    val routeName: String = "",
    val segmentId: String = "",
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
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "1") val departureReminder: Boolean = alertType != "OFF",
    @ColumnInfo(defaultValue = "'BOTH'") val reminderMode: ReminderMode = ReminderMode.BOTH,
    @ColumnInfo(defaultValue = "0") val nameFollowsTime: Boolean = false,
)

@Entity(tableName = "monitor_runtime_state")
data class RuntimeSnapshotEntity(
    @PrimaryKey val id: Int = 1,
    val isMonitoring: Boolean = false,
    val isTemporaryMode: Boolean = false,
    val subscriptionId: Long? = null,
    val monitorEndEpochMs: Long = 0L,
    val bus1Status: String = "NO_DATA",
    val bus1Minutes: Int? = null,
    val bus1Stations: Int? = null,
    val bus1DistanceMeters: Int? = null,
    val bus2Status: String = "NO_DATA",
    val bus2Minutes: Int? = null,
    val bus2Stations: Int? = null,
    val bus2DistanceMeters: Int? = null,
    val leaveTimeText: String? = null,
    val routeStartTime: String? = null,
    val routeEndTime: String? = null,
    val isStale: Boolean = false,
    val lastSuccessEpochMs: Long = 0L,
    val alertedForCurrentBus: Boolean = false,
    val lastAlertedMinutes: Int? = null,
    val lastAlertedStations: Int? = null,
    val consecutiveFailures: Int = 0,
    val previewUntilEpochMs: Long = 0,
    val sessionStartEpochMs: Long = 0,
    @ColumnInfo(defaultValue = "0") val departureNotifiedFirst: Boolean = false,
    @ColumnInfo(defaultValue = "0") val departureNotifiedSecond: Boolean = false,
) {
    fun activeAt(now: Long) = isMonitoring && monitorEndEpochMs > now
}

/** Per-subscription dismissal survives reboot and never disables the next commute. */
@Entity(tableName = "snoozed_dates")
data class SnoozedDate(@PrimaryKey val subscriptionId: Long, val date: String)
