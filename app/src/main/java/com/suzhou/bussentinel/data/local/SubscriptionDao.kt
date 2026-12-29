package com.suzhou.bussentinel.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface SubscriptionDao {
    @Query("SELECT * FROM bus_subscriptions ORDER BY startTimeMinute, id")
    fun observeRules(): Flow<List<SubscriptionEntity>>

    @Query("SELECT * FROM bus_subscriptions ORDER BY startTimeMinute, id")
    suspend fun all(): List<SubscriptionEntity>

    @Query("SELECT * FROM bus_subscriptions WHERE id=:id")
    suspend fun get(id: Long): SubscriptionEntity?

    @Upsert
    suspend fun upsert(rule: SubscriptionEntity): Long

    @Query("DELETE FROM bus_subscriptions WHERE id=:id")
    suspend fun delete(id: Long)

    @Query("SELECT * FROM monitor_runtime_state WHERE id=1")
    fun observeRuntime(): Flow<RuntimeSnapshotEntity?>

    @Query("SELECT * FROM monitor_runtime_state WHERE id=1")
    suspend fun runtime(): RuntimeSnapshotEntity?

    @Upsert
    suspend fun write(snapshot: RuntimeSnapshotEntity)

    @Upsert
    suspend fun snooze(day: SnoozedDate)

    @Query("SELECT * FROM snoozed_dates")
    suspend fun snoozes(): List<SnoozedDate>

    @Query("SELECT * FROM snoozed_dates")
    fun observeSnoozes(): Flow<List<SnoozedDate>>

    @Query("DELETE FROM snoozed_dates WHERE subscriptionId=:id")
    suspend fun removeSnooze(id: Long)
}
