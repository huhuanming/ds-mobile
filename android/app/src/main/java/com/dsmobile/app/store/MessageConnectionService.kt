package com.dsmobile.app.store

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.dsmobile.app.DSMobileApplication
import com.dsmobile.app.MainActivity

class MessageConnectionService : Service() {
    private var session: AppViewModel? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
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
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, serviceType)

        val model = (application as DSMobileApplication).viewModel
        val host = model.state.value.pairedHost
        if (host == null || host.pendingPairingCode != null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        session = model
        model.onMessageServiceStarted()
        return START_STICKY
    }

    override fun onDestroy() {
        session?.onMessageServiceStopped()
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
            } catch (e: IllegalStateException) {
                // An activity that just lost visibility cannot start the service until it resumes.
                Log.w("DSMobile", "Could not start the message connection service", e)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, MessageConnectionService::class.java))
        }
    }
}
