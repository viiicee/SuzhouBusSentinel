package com.suzhou.bussentinel.data.local

import android.content.Context
import com.suzhou.bussentinel.domain.logic.BackupRouteRef
import com.suzhou.bussentinel.domain.logic.DefaultAlightingTarget
import com.suzhou.bussentinel.domain.logic.SubscriptionBackupCodec
import com.suzhou.bussentinel.overlay.IslandMode
import com.suzhou.bussentinel.overlay.IslandPlacement
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

private val Context.preferences by preferencesDataStore("sentinel_preferences")

data class UserPrefs(
    val xRatio: Float = 0.5f,
    val yOffsetDp: Float = 0f,
    val hiddenUntil: Long = 0,
    val rearEnabled: Boolean = true,
    val cameraPercent: Int = 34,
    val cameraOnRight: Boolean = false,
    val island: IslandPlacement = IslandPlacement(),
    val rearPersistent: Boolean = true,
    val islandEnabled: Boolean = true,
    val hideFromRecents: Boolean = true,
    val foregroundEnabled: Boolean = true,
    val notificationTitle: String = "",
    val backupRoutes: Map<Long, List<BackupRouteRef>> = emptyMap(),
    val alightingTargets: Map<Long, DefaultAlightingTarget> = emptyMap(),
    val ignoredUpdateVersion: String = "",
)

class UserPrefsStore(context: Context) {
    private val store = context.applicationContext.preferences
    private val x = floatPreferencesKey("pill_x_ratio")
    private val y = floatPreferencesKey("pill_y_dp")
    private val islandEnabledKey = booleanPreferencesKey("island_enabled")
    private val mode = stringPreferencesKey("front_mode")
    private val vertical = intPreferencesKey("front_vertical_dp")
    private val gap = intPreferencesKey("front_gap_dp")
    private val hidden = longPreferencesKey("hidden_until")
    private val hideTask = booleanPreferencesKey("hide_from_recents")
    private val foreground = booleanPreferencesKey("monitor_foreground")
    private val title = stringPreferencesKey("monitor_notification_title")
    private val rear = booleanPreferencesKey("rear_enabled")
    private val persistent = booleanPreferencesKey("rear_persistent")
    private val camera = intPreferencesKey("camera_percent")
    private val right = booleanPreferencesKey("camera_on_right")
    private val backupRoutesKey = stringPreferencesKey("backup_routes_json")
    private val alightingTargetsKey = stringPreferencesKey("alighting_targets_json")
    private val ignoredUpdateKey = stringPreferencesKey("ignored_update_version")

    val data = store.data.catch {
        if (it is IOException) emit(emptyPreferences()) else throw it
    }.map {
        UserPrefs(it[x] ?: .5f, it[y] ?: 0f, it[hidden] ?: 0L, it[rear] ?: true,
            it[camera] ?: 34, it[right] ?: false,
            IslandPlacement(IslandMode.entries.firstOrNull { m -> m.name == it[mode] } ?: IslandMode.AUTO,
                it[vertical] ?: 0, it[gap] ?: 0), rearPersistent = it[persistent] ?: true,
            islandEnabled = it[islandEnabledKey] ?: true,
            hideFromRecents = it[hideTask] ?: true, foregroundEnabled = it[foreground] ?: true,
            notificationTitle = it[title].orEmpty(),
            backupRoutes = SubscriptionBackupCodec.decodeBackupRoutesMap(it[backupRoutesKey].orEmpty()),
            alightingTargets = SubscriptionBackupCodec.decodeAlightingMap(it[alightingTargetsKey].orEmpty()),
            ignoredUpdateVersion = it[ignoredUpdateKey].orEmpty())
    }

    suspend fun hideFromRecents(hide: Boolean) { store.edit { it[hideTask] = hide } }
    internal suspend fun foregroundEnabled(enable: Boolean) { store.edit { it[foreground] = enable } }

    suspend fun notificationTitle(value: String) {
        val clean = value.replace('\n', ' ').replace('\r', ' ').trim()
        require(clean.codePointCount(0, clean.length) <= 24)
        store.edit { if (clean.isEmpty()) it.remove(title) else it[title] = clean }
    }

    suspend fun position(ratio: Float, offset: Float) {
        store.edit {
            it[mode] = IslandMode.FLOATING.name
            it[x] = ratio.coerceIn(0f, 1f)
            it[y] = offset.coerceAtLeast(0f)
        }
    }

    // A permanent opt-out is independent of positioning and the ten-minute snooze.
    suspend fun setIslandEnabled(enabled: Boolean) {
        store.edit {
            it[islandEnabledKey] = enabled
            it.remove(hidden)
        }
    }

    suspend fun island(placement: IslandPlacement) {
        store.edit {
            it[mode] = placement.mode.name
            it[vertical] = placement.verticalDp.coerceIn(-14, 18)
            it[gap] = placement.gapDp.coerceIn(0, 24)
            if (placement.mode != IslandMode.FLOATING) {
                it[x] = .5f
                it[y] = 0f
            }
        }
    }

    suspend fun hideUntil(until: Long) {
        store.edit {
            if (until <= 0 || it[islandEnabledKey] == false) it.remove(hidden)
            else it[hidden] = until
        }
    }
    suspend fun rearPersistent(enabled: Boolean) { store.edit { it[persistent] = enabled } }
    suspend fun setBackupRoutes(subscriptionId: Long, routes: List<BackupRouteRef>) {
        store.edit { prefs ->
            val current = SubscriptionBackupCodec.decodeBackupRoutesMap(prefs[backupRoutesKey].orEmpty()).toMutableMap()
            val cleaned = routes.filter { it.routeId.isNotBlank() && it.segmentId.isNotBlank() }
                .distinctBy { it.segmentId }.take(2)
            if (cleaned.isEmpty()) current.remove(subscriptionId) else current[subscriptionId] = cleaned
            if (current.isEmpty()) prefs.remove(backupRoutesKey)
            else prefs[backupRoutesKey] = SubscriptionBackupCodec.encodeBackupRoutesMap(current)
        }
    }

    suspend fun setAlightingTarget(subscriptionId: Long, target: DefaultAlightingTarget?) {
        store.edit { prefs ->
            val current = SubscriptionBackupCodec.decodeAlightingMap(prefs[alightingTargetsKey].orEmpty()).toMutableMap()
            if (target == null || target.stationId.isBlank() || target.stationSort <= 0) {
                current.remove(subscriptionId)
            } else {
                current[subscriptionId] = target
            }
            if (current.isEmpty()) prefs.remove(alightingTargetsKey)
            else prefs[alightingTargetsKey] = SubscriptionBackupCodec.encodeAlightingMap(current)
        }
    }

    suspend fun ignoreUpdateVersion(version: String) {
        val clean = version.trim()
        store.edit { prefs ->
            if (clean.isEmpty()) prefs.remove(ignoredUpdateKey) else prefs[ignoredUpdateKey] = clean
        }
    }

    suspend fun rear(enabled: Boolean, percent: Int, onRight: Boolean) {
        store.edit {
            it[rear] = enabled
            it[camera] = percent.coerceIn(0, 50)
            it[right] = onRight
        }
    }
}
