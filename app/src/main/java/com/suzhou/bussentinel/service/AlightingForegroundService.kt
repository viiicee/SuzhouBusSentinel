package com.suzhou.bussentinel.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.suzhou.bussentinel.graph

/**
 * Lightweight foreground keep-alive service for zero-GPS alighting reminders,
 * ensuring 12-second polling continues reliably while the screen is locked.
 */
class AlightingForegroundService : Service() {
    private var foreground = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }
        val session = graph.alighting.session.value
        if (session == null) {
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            val notification = graph.notifications.buildAlightingOngoing(session)
            ServiceCompat.startForeground(
                this,
                NotificationHelper.ALIGHTING_ONGOING_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
            foreground = true
        } catch (error: RuntimeException) {
            Log.w("AlightingService", "Foreground service unavailable", error)
            stopSelf()
        }
        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        graph.alighting.stop()
        stopForegroundCompat()
        stopSelf()
    }

    override fun onDestroy() {
        stopForegroundCompat()
        super.onDestroy()
    }

    private fun stopForegroundCompat() {
        if (foreground) {
            foreground = false
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val ACTION_START = "com.suzhou.bussentinel.ALIGHTING_START"
        private const val ACTION_STOP = "com.suzhou.bussentinel.ALIGHTING_STOP"

        fun start(context: Context) {
            val intent = Intent(context, AlightingForegroundService::class.java).setAction(ACTION_START)
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stop(context: Context) {
            val intent = Intent(context, AlightingForegroundService::class.java).setAction(ACTION_STOP)
            runCatching { context.stopService(intent) }
        }
    }
}
