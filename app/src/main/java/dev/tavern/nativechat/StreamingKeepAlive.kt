package dev.tavern.nativechat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/** Keeps the process important while an API response is being streamed. */
class StreamingKeepAlive : Service() {
    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "生成中的回复", NotificationManager.IMPORTANCE_LOW))
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("正在生成回复")
            .setContentText("切换到后台后仍会继续接收完整响应")
            .setOngoing(true)
            .build()
        startForeground(NOTIFICATION_ID, notification)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY
    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL = "streaming_generation"
        private const val NOTIFICATION_ID = 1001
        fun start(context: Context) = ContextCompat.startForegroundService(context, Intent(context, StreamingKeepAlive::class.java))
        fun stop(context: Context) { context.stopService(Intent(context, StreamingKeepAlive::class.java)) }
    }
}
