package com.suzhou.bussentinel.widget

import android.content.Context
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.appwidget.action.ActionCallback
import androidx.work.*
import com.suzhou.bussentinel.graph
import com.suzhou.bussentinel.service.BusMonitorService
import com.suzhou.bussentinel.ui.MainActivity
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first

internal val ruleKey = ActionParameters.Key<Long>("subscription")
internal val tokenKey = ActionParameters.Key<Long>("token")

class StartFromWidget : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val id = parameters[ruleKey] ?: return
        if (context.graph.prefs.data.first().foregroundEnabled) {
            BusMonitorService.send(context, BusMonitorService.TEMPORARY, id)
        }
    }
}

class OpenMapFromWidget : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val id = parameters[ruleKey] ?: return
        if (id > 0L) {
            runCatching { context.startActivity(MainActivity.openMapIntent(context, id)) }
        }
    }
}

class CloseFromWidget : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val id = parameters[ruleKey] ?: return
        val token = parameters[tokenKey] ?: return
        context.graph.repository.stopByUser(id, token)
    }
}

class RefreshFromWidget : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val id = parameters[ruleKey] ?: return
        val row = context.graph.dao.runtime()
        if (row?.activeAt(System.currentTimeMillis()) == true) {
            BusMonitorService.send(context, BusMonitorService.REFRESH, row.subscriptionId!!, row.sessionStartEpochMs)
        } else {
            // A one-shot worker can outlive the click broadcast's short execution window.
            val query = OneTimeWorkRequestBuilder<WidgetPreviewWorker>()
                .setInputData(workDataOf("id" to id)).build()
            WorkManager.getInstance(context).enqueueUniqueWork("widget_query", ExistingWorkPolicy.KEEP, query)
        }
    }
}

class WidgetPreviewWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext.graph
        val id = inputData.getLong("id", 0)
        if (id > 0 && app.repository.preview(id)) {
            val expire = OneTimeWorkRequestBuilder<WidgetPreviewWorker>()
                .setInitialDelay(61, TimeUnit.SECONDS).build()
            WorkManager.getInstance(applicationContext)
                .enqueueUniqueWork("widget_expire", ExistingWorkPolicy.REPLACE, expire)
        }
        app.updateWidgets()
        return Result.success()
    }
}
