package com.suzhou.bussentinel

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.glance.appwidget.updateAll
import androidx.room.Room
import androidx.work.Configuration
import com.suzhou.bussentinel.data.MonitorRepository
import com.suzhou.bussentinel.data.RouteDirectoryCache
import com.suzhou.bussentinel.data.api.*
import com.suzhou.bussentinel.data.local.*
import com.suzhou.bussentinel.domain.logic.NextAlarmCalculator
import com.suzhou.bussentinel.scheduler.MonitorScheduler
import com.suzhou.bussentinel.service.AlightingMonitor
import com.suzhou.bussentinel.service.MonitorLoop
import com.suzhou.bussentinel.service.NotificationHelper
import com.suzhou.bussentinel.widget.BusGlanceWidget
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

val Context.graph get() = (applicationContext as BusSentinelApp).container

class BusSentinelApp : Application(), Configuration.Provider {
    // Glance uses WorkManager. Keep its scheduler IDs below the monitor slots.
    override val workManagerConfiguration: Configuration by lazy {
        Configuration.Builder().setJobSchedulerJobIdRange(0, 0x4fff_ffff).build()
    }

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
    val scheduler by lazy { MonitorScheduler(app, calculator) }
    val notifications = NotificationHelper(app)
    val directory by lazy { RouteDirectoryCache({ api }, cacheDir = app.cacheDir) }
    val alighting by lazy { AlightingMonitor(app, scope, { api }, { notifications }) }
    val repository by lazy { MonitorRepository(this) }

    // A Room snapshot can outlive the process. This owner cannot.
    @Volatile internal var activeLoop: MonitorLoop? = null
    internal val runningMonitorToken get() = activeLoop?.session?.token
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
