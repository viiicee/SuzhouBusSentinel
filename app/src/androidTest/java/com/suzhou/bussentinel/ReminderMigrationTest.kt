package com.suzhou.bussentinel

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.suzhou.bussentinel.data.local.AppDatabase
import com.suzhou.bussentinel.domain.model.ReminderMode
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ReminderMigrationTest {
    @Test fun upgradeKeepsRulesSilentOptOutRuntimeAndSnooze() = runBlocking<Unit> {
        check(Build.HARDWARE in setOf("ranchu", "goldfish"))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val file = "test-upgrade-${UUID.randomUUID()}.db"
        val data = instrumentation.context.assets
            .open("com.suzhou.bussentinel.data.local.AppDatabase/1.json").bufferedReader().use {
                JSONObject(it.readText()).getJSONObject("database")
            }
        try {
            target.openOrCreateDatabase(file, Context.MODE_PRIVATE, null).use { db ->
                val tables = data.getJSONArray("entities")
                for (n in 0 until tables.length()) {
                    val table = tables.getJSONObject(n)
                    db.execSQL(table.getString("createSql").replace("\${TABLE_NAME}", table.getString("tableName")))
                }
                val setup = data.getJSONArray("setupQueries")
                for (n in 0 until setup.length()) db.execSQL(setup.getString(n))
                for ((id, alert, walk) in listOf(Triple(1, "BY_MINUTES", 5), Triple(2, "OFF", 5),
                        Triple(3, "BY_STATIONS", 0))) {
                    db.execSQL("INSERT INTO bus_subscriptions VALUES " +
                        "(?, '通勤', 'station', '苏州中心北', '苏绣路', NULL, NULL, '28', '28路', '28-0', " +
                        "'终点站', 470, 510, 31, 1, ?, ?, 8, 0, 1, 100)", arrayOf<Any>(id, walk, alert))
                }
                db.execSQL("INSERT INTO monitor_runtime_state " +
                    "(id, isMonitoring, isTemporaryMode, subscriptionId, monitorEndEpochMs, bus1Status, bus2Status, " +
                    "isStale, lastSuccessEpochMs, alertedForCurrentBus, consecutiveFailures, previewUntilEpochMs, " +
                    "sessionStartEpochMs) VALUES (1,1,1,1,500,'APPROACHING','NO_DATA',0,42,1,0,0,40)")
                db.execSQL("INSERT INTO snoozed_dates VALUES (2,'2026-12-29')")
                db.version = 1
            }
            val database = Room.databaseBuilder(target, AppDatabase::class.java, file)
                .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3).build()
            try {
                val dao = database.dao()
                val rules = dao.all()
                assertEquals(3, rules.size)
                assertTrue(rules.all { it.name == "通勤" && !it.nameFollowsTime })
                assertEquals(listOf(true, false, false), rules.map { it.departureReminder })
                assertTrue(rules.all { !it.enableFloatingPill && it.reminderMode == ReminderMode.BOTH })
                assertEquals("苏州中心北", rules.first().stationName)
                assertEquals(470, rules.first().startTimeMinute)
                assertEquals(510, rules.first().endTimeMinute)
                val active = requireNotNull(dao.runtime())
                assertTrue(active.isMonitoring && active.alertedForCurrentBus)
                assertEquals(40L, active.sessionStartEpochMs)
                assertFalse(active.departureNotifiedFirst || active.departureNotifiedSecond)
                assertEquals(2L, dao.snoozes().single().subscriptionId)
                dao.upsert(rules.first().copy(reminderMode = ReminderMode.RING))
                assertEquals(ReminderMode.RING, dao.get(1L)?.reminderMode)
            } finally { database.close() }
        } finally { target.deleteDatabase(file) }
    }
}
