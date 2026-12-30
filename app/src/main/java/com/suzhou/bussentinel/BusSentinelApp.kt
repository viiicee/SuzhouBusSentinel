package com.suzhou.bussentinel

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.glance.appwidget.updateAll
import androidx.room.Room
import com.suzhou.bussentinel.data.MonitorRepository
import com.suzhou.bussentinel.data.api.*
import com.suzhou.bussentinel.data.local.*
import com.suzhou.bussentinel.domain.logic.NextAlarmCalculator
import com.suzhou.bussentinel.scheduler.AlarmScheduler
import com.suzhou.bussentinel.service.NotificationHelper
import com.suzhou.bussentinel.widget.BusGlanceWidget
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

val Context.graph get() = (applicationContext as BusSentinelApp).container

class BusSentinelApp : Application() {
    val container by lazy { AppContainer(this) }
    override fun onCreate() {
        super.onCreate()
        container.notifications.createChannels()
    }
}

class AppContainer(private val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val db by lazy {
        Room.databaseBuilder(app, AppDatabase::class.java, "sentinel.db")
            .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3).build()
    }
    val dao get() = db.dao()
    val prefs = UserPrefsStore(app)
    val api: BusApi by lazy {
        val intermediate = app.resources.openRawResource(R.raw.geotrust_intermediate).use {
            CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate
        }
        SuzhouBusApiClient(BusTransport.build(intermediate))
    }
    val calculator by lazy {
        val calendar = app.assets.open(HolidayCalendar.ASSET).bufferedReader().use {
            HolidayCalendar.fromJson(it.readText())
        }
        NextAlarmCalculator(calendar)
    }
    val alarms by lazy { AlarmScheduler(app, calculator) }
    val notifications = NotificationHelper(app)
    val repository by lazy { MonitorRepository(this) }

    // A Room snapshot may survive a process exit. This marker only lives with the service.
    @Volatile internal var runningMonitorToken: Long? = null
    private val widgetLock = Mutex()

    suspend fun updateWidgets() {
        widgetLock.withLock {
            try {
                BusGlanceWidget().updateAll(app)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("BusWidget", "Widget host unavailable", e)
            }
        }
    }
    fun refreshWidgets() { scope.launch { updateWidgets() } }
}
