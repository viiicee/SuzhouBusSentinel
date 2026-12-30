package com.suzhou.bussentinel.service

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import com.suzhou.bussentinel.R
import com.suzhou.bussentinel.data.local.RuntimeSnapshotEntity
import com.suzhou.bussentinel.data.local.SubscriptionEntity
import com.suzhou.bussentinel.overlay.IslandContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

/** Official local notification protocol, with no push SDK. Requires HyperOS approval.
 * https://dev.mi.com/xiaomihyperos/documentation/detail?pId=2131 */
object XiaomiIsland {
    const val PARAM = "miui.focus.param"
    const val BUS = "miui.focus.pic_bus"
    const val STOP = "miui.focus.action_boarded"

    data class Support(val protocol: Int = 0, val granted: Boolean = false) {
        val available get() = protocol >= 3 && granted
    }

    suspend fun support(context: Context): Support = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val protocol = Settings.System.getInt(resolver, "notification_focus_protocol", 0)
            if (protocol < 3) return@runCatching Support(protocol)
            val result = resolver.call(Uri.parse("content://miui.statusbar.notification.public"),
                "canShowFocus", null, Bundle().apply { putString("package", context.packageName) })
            val channel = context.getSystemService(NotificationManager::class.java)
                .getNotificationChannel(NotificationHelper.ONGOING)
            Support(protocol, result?.getBoolean("canShowFocus", false) == true &&
                NotificationManagerCompat.from(context).areNotificationsEnabled() &&
                channel != null && channel.importance != NotificationManager.IMPORTANCE_NONE)
        }.getOrDefault(Support())
    }

    fun payload(rule: SubscriptionEntity, row: RuntimeSnapshotEntity, now: Long): String {
        val info = IslandContent.create(rule, row)
        val seconds = ((row.monitorEndEpochMs - now + 999L) / 1000L).coerceIn(1, 10800)
        val picture = buildJsonObject { put("type", 1); put("pic", BUS) }
        val ticker = "${info.route.take(12)} · ${info.eta.take(10)}"
        return buildJsonObject {
            putJsonObject("param_v2") {
                put("protocol", 1)
                put("business", "bus")
                put("enableFloat", false)
                put("islandFirstFloat", false)
                put("updatable", true)
                put("filterWhenNoPermission", false)
                put("reopen", "reopen")
                put("timeout", (seconds + 59L) / 60L)
                put("ticker", ticker)
                put("aodTitle", ticker)
                putJsonObject("param_island") {
                    put("islandProperty", 1)
                    put("islandTimeout", seconds)
                    put("highlightColor", info.accent)
                    putJsonObject("bigIslandArea") {
                        putJsonObject("imageTextInfoLeft") {
                            put("type", 1)
                            put("picInfo", picture)
                            putJsonObject("textInfo") {
                                put("title", info.route.take(6))
                                put("narrowFont", true)
                            }
                        }
                        putJsonObject("textInfo") {
                            put("title", info.eta.take(8))
                            put("showHighlightColor", true)
                        }
                    }
                    putJsonObject("smallIslandArea") { put("picInfo", picture) }
                }
                putJsonObject("baseInfo") {
                    put("type", 2)
                    put("title", info.title.take(28))
                    put("content", info.description.take(52))
                }
                putJsonObject("hintInfo") {
                    put("type", 1)
                    put("title", if (row.isTemporaryMode) "结束临时" else "已上车")
                    putJsonObject("actionInfo") { put("action", STOP); put("clickWithCollapse", true) }
                }
            }
        }.toString()
    }

    fun attach(context: Context, notification: Notification, rule: SubscriptionEntity, row: RuntimeSnapshotEntity) {
        val data = payload(rule, row, System.currentTimeMillis())
        require(data.toByteArray().size <= 3072)
        notification.extras.apply {
            putString(PARAM, data)
            putBundle("miui.focus.pics", Bundle().apply {
                putParcelable(BUS, Icon.createWithResource(context, R.drawable.ic_bus_status))
            })
            putBundle("miui.focus.actions", Bundle().apply {
                val stop = notification.actions.last()
                putParcelable(STOP, Notification.Action.Builder(
                    Icon.createWithResource(context, R.drawable.ic_close), if (row.isTemporaryMode) "结束临时" else "已上车", stop.actionIntent
                ).build())
            })
        }
    }
}
