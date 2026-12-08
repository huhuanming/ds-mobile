package com.dsmobile.app.store

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.dsmobile.app.DSMobileApplication
import com.dsmobile.app.MainActivity

class MessageConnectionService : Service() {
    private var session: AppViewModel? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (session != null) return START_STICKY
        val diagnostics = DiagnosticLog.get(this)
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "DS Mobile 后台连接", NotificationManager.IMPORTANCE_LOW),
        )
        val openApp = Intent(this, MainActivity::class.java).apply {
            this.flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("DS Mobile 后台连接")
            .setContentText("接收 DS Bot 回复与审批提醒")
            .setContentIntent(PendingIntent.getActivity(this, 0, openApp, PendingIntent.FLAG_IMMUTABLE))
            .setOngoing(true)
            .build()
        val serviceType = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING else 0
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, serviceType)
        } catch (failure: RuntimeException) {
            diagnostics.record("service.foreground_failed", failure)
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val model = (application as DSMobileApplication).viewModel
        val host = model.state.value.pairedHost
        if (host == null || host.pendingPairingCode != null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        session = model
        model.onMessageServiceStarted()
        diagnostics.record("service.foreground_started")
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                model.onServiceNetworkAvailable()
            }
        }
        try {
            getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(callback)
            networkCallback = callback
        } catch (failure: RuntimeException) {
            diagnostics.record("service.network_observer_failed", failure)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        networkCallback?.let { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) }
        session?.let {
            DiagnosticLog.get(this).record("service.foreground_stopped")
            it.onMessageServiceStopped()
        }
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        session?.closeConversation()
        super.onTaskRemoved(rootIntent)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "ds_mobile_connection"
        private const val NOTIFICATION_ID = 1003

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, MessageConnectionService::class.java))
            } catch (failure: RuntimeException) {
                // A start denied at the foreground boundary can be retried on Activity resume.
                DiagnosticLog.get(context).record("service.start_failed", failure)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, MessageConnectionService::class.java))
        }
    }
}
