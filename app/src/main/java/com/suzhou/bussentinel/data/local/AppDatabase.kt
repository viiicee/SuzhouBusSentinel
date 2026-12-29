package com.suzhou.bussentinel.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [SubscriptionEntity::class, RuntimeSnapshotEntity::class, SnoozedDate::class],
    version = 3,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun dao(): SubscriptionDao

    companion object {
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Earlier rows have no record of how the name was chosen. Keep them manual.
                db.execSQL("ALTER TABLE bus_subscriptions ADD COLUMN nameFollowsTime INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE bus_subscriptions ADD COLUMN departureReminder INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE bus_subscriptions ADD COLUMN reminderMode TEXT NOT NULL DEFAULT 'BOTH'")
                // Keep existing opt-outs silent on upgrades, even if the user later changes the walking time.
                db.execSQL("UPDATE bus_subscriptions SET departureReminder = 0 WHERE alertType = 'OFF' OR walkMinutes = 0")
                db.execSQL("ALTER TABLE monitor_runtime_state ADD COLUMN departureNotifiedFirst INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE monitor_runtime_state ADD COLUMN departureNotifiedSecond INTEGER NOT NULL DEFAULT 0")
            }
        }
    }
}
